package wormhole.core.crypto.spake2

import java.math.BigInteger

/**
 * Field arithmetic modulo Q = 2^255 - 19, implemented with pure Kotlin Long
 * arithmetic (no external crypto libraries).
 *
 * Representation: 16 little-endian 16-bit limbs held in a [LongArray]. Each
 * limb is normalized to [0, 0xffff]. This radix keeps every intermediate
 * product inside the signed-Long range:
 *   - limb product: (2^16-1)^2 < 2^32
 *   - accumulation per output limb: at most 16 such products < 2^36
 *   - reduction folding: 38 * limb < 2^22
 *
 * Reference: python-spake2 0.9 `ed25519_basic.py` (Q, inv, xrecover, d, I).
 * Only the initial BigInteger -> FieldElement conversion uses [BigInteger]
 * (Java stdlib); all field operations below are Long-based.
 */
internal class FieldElement internal constructor(internal val l: LongArray) {

    internal fun isZero(): Boolean {
        for (v in l) if (v != 0L) return false
        return true
    }

    internal fun isOdd(): Boolean = (l[0] and 1L) == 1L

    override fun equals(other: Any?): Boolean = other is FieldElement && l.contentEquals(other.l)
    override fun hashCode(): Int = l.contentHashCode()

    internal fun toBytesLE(): ByteArray {
        val out = ByteArray(32)
        for (i in 0 until LIMBS) {
            out[2 * i] = (l[i] and 0xffL).toByte()
            out[2 * i + 1] = ((l[i] ushr 8) and 0xffL).toByte()
        }
        return out
    }

    internal fun toBigInteger(): BigInteger {
        var v = BigInteger.ZERO
        for (i in LIMBS - 1 downTo 0) v = v.shiftLeft(16).or(BigInteger.valueOf(l[i]))
        return v
    }

    /** a + b mod Q. Inputs normalized; result normalized. */
    internal fun add(b: FieldElement): FieldElement {
        val r = LongArray(LIMBS)
        var carry = 0L
        for (i in 0 until LIMBS) {
            val s = l[i] + b.l[i] + carry
            r[i] = s and MASK16
            carry = s ushr 16
        }
        // a+b < 2Q, so a single conditional subtraction suffices (carry cannot
        // occur because top limbs are 0x7fff and 0x7fff+0x7fff < 0xffff).
        if (carry != 0L || geQ(r)) subQ(r)
        return FieldElement(r)
    }

    /** a - b mod Q. */
    internal fun sub(b: FieldElement): FieldElement {
        val r = LongArray(LIMBS)
        var borrow = 0L
        for (i in 0 until LIMBS) {
            var s = l[i] - b.l[i] - borrow
            if (s < 0) { s += BASE16; borrow = 1L } else borrow = 0L
            r[i] = s
        }
        if (borrow != 0L) {
            var carry = 0L
            for (i in 0 until LIMBS) {
                val s = r[i] + Q_LIMBS[i] + carry
                r[i] = s and MASK16
                carry = s ushr 16
            }
        }
        return FieldElement(r)
    }

    /** a * b mod Q via schoolbook multiplication and folding of 2^256 == 38. */
    internal fun mul(b: FieldElement): FieldElement {
        val t = LongArray(2 * LIMBS)
        for (i in 0 until LIMBS) {
            val ai = l[i]
            if (ai == 0L) continue
            for (j in 0 until LIMBS) {
                val bj = b.l[j]
                if (bj == 0L) continue
                t[i + j] += ai * bj
            }
        }
        var carry = 0L
        for (k in 0 until (2 * LIMBS)) {
            val s = t[k] + carry
            t[k] = s and MASK16
            carry = s ushr 16
        }
        // The product of two 256-bit values is < 2^512, so carry out of the
        // final limb must be zero. Fold it defensively anyway via 2^512 == 1444.
        val highCarry = carry

        // Fold high half: 2^256 == 38 (mod Q), 2^512 == 1444 (mod Q).
        val r = LongArray(LIMBS)
        carry = 0L
        for (k in 0 until LIMBS) {
            val s = t[k] + 38L * t[k + LIMBS] + carry
            r[k] = s and MASK16
            carry = s ushr 16
        }
        if (carry != 0L || highCarry != 0L) {
            var s = r[0] + 38L * carry + 1444L * highCarry
            r[0] = s and MASK16
            carry = s ushr 16
            var k = 1
            while (carry != 0L && k < LIMBS) {
                s = r[k] + carry
                r[k] = s and MASK16
                carry = s ushr 16
                k++
            }
        }
        while (geQ(r)) subQ(r)
        return FieldElement(r)
    }

    internal fun square(): FieldElement = mul(this)
    internal fun negate(): FieldElement = ZERO.sub(this)

    /** Square-and-multiply exponentiation; exponent is a 256-bit LE limb array. */
    internal fun pow(exp: LongArray): FieldElement {
        var result = ONE
        var base = this
        for (bit in 255 downTo 0) {
            result = result.square()
            if (((exp[bit / 64] ushr (bit % 64)) and 1L) != 0L) result = result.mul(base)
        }
        return result
    }

    internal fun invert(): FieldElement = pow(Q_MINUS_2)

    /** true iff r (limb array) >= Q. */
    private fun geQ(r: LongArray): Boolean {
        for (i in LIMBS - 1 downTo 0) {
            if (r[i] != Q_LIMBS[i]) return r[i] > Q_LIMBS[i]
        }
        return false
    }

    /** r -= Q (r must be >= Q). */
    private fun subQ(r: LongArray) {
        var borrow = 0L
        for (i in 0 until LIMBS) {
            var s = r[i] - Q_LIMBS[i] - borrow
            if (s < 0) { s += BASE16; borrow = 1L } else borrow = 0L
            r[i] = s
        }
    }

    companion object {
        internal const val LIMBS = 16
        private const val MASK16 = 0xffffL
        private const val BASE16 = 0x10000L

        /** Q = 2^255 - 19 in 16 little-endian 16-bit limbs. */
        internal val Q_LIMBS = longArrayOf(
            0xffed, 0xffff, 0xffff, 0xffff, 0xffff, 0xffff, 0xffff, 0xffff,
            0xffff, 0xffff, 0xffff, 0xffff, 0xffff, 0xffff, 0xffff, 0x7fff
        )

        internal val Q_BIG = BigInteger("7FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFED", 16)

        internal val ZERO = FieldElement(LongArray(LIMBS))
        internal val ONE = FieldElement(LongArray(LIMBS).also { it[0] = 1L })

        internal fun fromBytesLE(bytes: ByteArray): FieldElement {
            require(bytes.size >= 32) { "field element needs 32 bytes" }
            val limbs = LongArray(LIMBS)
            for (i in 0 until LIMBS) {
                val b0 = bytes[2 * i].toInt() and 0xff
                val b1 = bytes[2 * i + 1].toInt() and 0xff
                limbs[i] = (b0 or (b1 shl 8)).toLong()
            }
            return FieldElement(limbs)
        }

        /** Convert a (possibly negative or oversized) BigInteger into a field element mod Q. */
        internal fun fromBigInteger(v: BigInteger): FieldElement {
            var x = v.mod(Q_BIG)
            val limbs = LongArray(LIMBS)
            var i = 0
            while (x.signum() != 0 && i < LIMBS) {
                limbs[i] = x.toLong() and MASK16
                x = x.shiftRight(16)
                i++
            }
            return FieldElement(limbs)
        }

        // Exponents as 256-bit little-endian 64-bit limb arrays (raw bit patterns).
        internal val Q_MINUS_2 = longArrayOf(
            java.lang.Long.parseUnsignedLong("FFFFFFFFFFFFFFEB", 16),
            -1L, -1L, 0x7fffffffffffffffL
        )
        // (Q+3)/8 = 2^252 - 2 = 0x0FFFF...FFFE  (top limb is 0x0fff...fff, NOT all ones)
        internal val QPLUS3_DIV8 = longArrayOf(
            java.lang.Long.parseUnsignedLong("FFFFFFFFFFFFFFFE", 16),
            -1L, -1L, 0x0fffffffffffffffL
        )
        internal val QUARTER = longArrayOf(
            java.lang.Long.parseUnsignedLong("FFFFFFFFFFFFFFFB", 16),
            -1L, -1L, 0x1fffffffffffffffL
        )
    }
}
