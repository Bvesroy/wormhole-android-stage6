package wormhole.core.crypto.spake2

import java.math.BigInteger
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/*
 * ============================================================================
 * KAT / golden constants (python-spake2 0.9, Ed25519 group)
 * ----------------------------------------------------------------------------
 * Q  = 2^255 - 19
 *    = 0x7FFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFFED
 * L  = 2^252 + 27742317777372353535851937790883648493
 *    = 0x1000000000000000000000000000000014DEF9DEA2F79CD65812631A5CF5D3ED
 *
 * Compressed base point (32-byte little-endian):
 *    B = 5866666666666666666666666666666666666666666666666666666666666666
 *
 * Blinding element S = arbitrary_element(b"symmetric"), compressed:
 *    S = 6f00dae87c1be1a73b5922ef431cd8f57879569c222d22b1cd71e8546ab8e6f1
 *
 * HKDF-SHA256 params (groups.py:81-87):
 *    salt = b"", info = b"SPAKE2 arbitrary element", length = 48
 *
 * Scalar convention: password_to_scalar / random_scalar interpret the digest
 * or CSPRNG bytes as a BIG-ENDIAN integer and reduce mod L (util.py:23-26,
 * ed25519_basic.py:162-165). A1 explicitly REJECTED the "little-endian"
 * interpretation claim for digest -> scalar conversion. Wire scalar
 * serialization (scalar_to_bytes, bytes_to_scalar in ed25519_basic.py:145-147,
 * 172-175) is LITTLE-ENDIAN; that is a separate operation and is provided
 * here as [bytesToScalarLE]/[Scalar.toBytesLE].
 * ============================================================================
 */

/**
 * A 256-bit unsigned integer used as a scalar, held as 4 little-endian 64-bit
 * limbs. All limb values are interpreted as unsigned via [java.lang.Long]
 * unsigned helpers where needed.
 */
internal class Scalar internal constructor(internal val w: LongArray) {

    internal fun isZero(): Boolean = w.all { it == 0L }

    internal fun testBit(bit: Int): Boolean {
        require(bit in 0..255)
        return ((w[bit / 64] ushr (bit % 64)) and 1L) != 0L
    }

    internal fun toBytesLE(): ByteArray {
        val out = ByteArray(32)
        for (i in 0..3) {
            for (j in 0..7) out[8 * i + j] = ((w[i] ushr (8 * j)) and 0xffL).toByte()
        }
        return out
    }

    internal fun toBigInteger(): BigInteger {
        var v = BigInteger.ZERO
        for (i in 3 downTo 0) {
            v = v.shiftLeft(64).or(
                BigInteger(java.lang.Long.toUnsignedString(w[i], 16), 16)
            )
        }
        return v
    }

    /** Unsigned big-endian comparison. */
    private fun cmp(other: Scalar): Int {
        for (i in 3 downTo 0) {
            val c = java.lang.Long.compareUnsigned(w[i], other.w[i])
            if (c != 0) return c
        }
        return 0
    }

    /** 256-bit wrapping subtraction with unsigned borrow. */
    internal fun sub(other: Scalar): Scalar {
        val r = LongArray(4)
        var borrow = 0L
        for (i in 0..3) {
            val ai = w[i]
            val bi = other.w[i]
            val borrowOut =
                if (java.lang.Long.compareUnsigned(ai, bi) < 0) 1L
                else if (borrow == 1L && ai == bi) 1L
                else 0L
            r[i] = ai - bi - borrow
            borrow = borrowOut
        }
        return Scalar(r)
    }

    /** Reduce this scalar modulo L (value assumed < 2^256, so <= 16 subtractions). */
    internal fun modL(): Scalar {
        var r = Scalar(w.copyOf())
        while (r.cmp(L_SCALAR) >= 0) r = r.sub(L_SCALAR)
        return r
    }

    /** Additive inverse modulo L: L - (this mod L). */
    internal fun negateModL(): Scalar {
        val r = modL()
        return if (r.isZero()) ZERO else L_SCALAR.sub(r)
    }

    companion object {
        internal val ZERO = Scalar(LongArray(4))
        internal val ONE = Scalar(longArrayOf(1L, 0L, 0L, 0L))
        internal val EIGHT = Scalar(longArrayOf(8L, 0L, 0L, 0L))

        internal val L_BIG = BigInteger(
            "1000000000000000000000000000000014DEF9DEA2F79CD65812631A5CF5D3ED", 16
        )

        /** L as 4 little-endian 64-bit limbs (all below 2^63). */
        internal val L_SCALAR = Scalar(longArrayOf(
            java.lang.Long.parseLong("5812631A5CF5D3ED", 16),
            java.lang.Long.parseLong("14DEF9DEA2F79CD6", 16),
            0L,
            java.lang.Long.parseLong("1000000000000000", 16)
        ))

        internal fun fromBigInteger(v: BigInteger): Scalar {
            var x = v
            val w = LongArray(4)
            for (i in 0..3) {
                w[i] = x.toLong()
                x = x.shiftRight(64)
            }
            return Scalar(w)
        }

        internal fun fromBytesLE(bytes: ByteArray): Scalar {
            require(bytes.size == 32) { "scalar must be 32 bytes" }
            val w = LongArray(4)
            for (i in 0..3) {
                var v = 0L
                for (j in 7 downTo 0) v = (v shl 8) or (bytes[8 * i + j].toLong() and 0xffL)
                w[i] = v
            }
            return Scalar(w)
        }
    }
}

/** Extended Edwards coordinates (X:Y:Z:T) with x=X/Z, y=Y/Z, xy=T/Z. */
internal data class Point(
    internal val X: FieldElement,
    internal val Y: FieldElement,
    internal val Z: FieldElement,
    internal val T: FieldElement
) {
    companion object {
        internal val IDENTITY = Point(FieldElement.ZERO, FieldElement.ONE, FieldElement.ONE, FieldElement.ZERO)
    }
}

/**
 * Pure-Kotlin Ed25519 group layer matching python-spake2 0.9
 * `ed25519_basic.py` / `ed25519_group.py` byte-for-byte.
 *
 * All declarations are `internal`: callers live in the same Gradle module.
 * No external crypto libraries are used; HMAC-SHA256 comes from javax.crypto
 * (Java stdlib) and BigInteger is used only for big-endian digest conversion
 * and constant setup.
 */
internal object Ed25519 {

    internal val Q: BigInteger = FieldElement.Q_BIG
    internal val L: BigInteger = Scalar.L_BIG

    private val TWO = FieldElement.fromBigInteger(BigInteger.valueOf(2))

    // d = -121665 * inv(121666), I = 2^((Q-1)/4)  (ed25519_basic.py:10-11)
    private val D: FieldElement = FieldElement.fromBigInteger(BigInteger.valueOf(-121665))
        .mul(FieldElement.fromBigInteger(BigInteger.valueOf(121666)).invert())
    private val I: FieldElement = FieldElement.fromBigInteger(BigInteger.valueOf(2))
        .pow(FieldElement.QUARTER)

    // Base = affine(xrecover(By), By), By = 4*inv(5)  (ed25519_basic.py:20-22,265)
    private val BY: FieldElement = FieldElement.fromBigInteger(BigInteger.valueOf(4))
        .mul(FieldElement.fromBigInteger(BigInteger.valueOf(5)).invert())
    private val BX: FieldElement = xrecover(BY)
    internal val BASE: Point = fromAffine(BX, BY)

    /** Compressed base point: 5866...6666 (32-byte little-endian). */
    internal val BASE_BYTES: ByteArray by lazy { compress(BASE) }

    /** S = arbitrary_element(b"symmetric"): 6f00dae8...e6f1. */
    internal val S_BYTES: ByteArray by lazy {
        "6f00dae87c1be1a73b5922ef431cd8f57879569c222d22b1cd71e8546ab8e6f1"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    }

    // ---- Field helpers -----------------------------------------------------

    /** xrecover(y) per ed25519_basic.py:13-18. */
    internal fun xrecover(y: FieldElement): FieldElement {
        val yy = y.mul(y)
        val xx = yy.sub(FieldElement.ONE).mul(D.mul(yy).add(FieldElement.ONE).invert())
        var x = xx.pow(FieldElement.QPLUS3_DIV8)
        if (!x.mul(x).sub(xx).isZero()) x = x.mul(I)
        if (x.isOdd()) x = x.negate()
        return x
    }

    internal fun isOnCurve(x: FieldElement, y: FieldElement): Boolean {
        val xx = x.mul(x)
        val yy = y.mul(y)
        val lhs = xx.negate().add(yy).sub(FieldElement.ONE)
        val rhs = D.mul(xx).mul(yy)
        return lhs.sub(rhs).isZero()
    }

    // ---- Point operations --------------------------------------------------

    internal fun fromAffine(x: FieldElement, y: FieldElement): Point =
        Point(x, y, FieldElement.ONE, x.mul(y))

    internal fun toAffine(p: Point): Pair<FieldElement, FieldElement> {
        val zi = p.Z.invert()
        return Pair(p.X.mul(zi), p.Y.mul(zi))
    }

    internal fun isIdentity(p: Point): Boolean =
        p.X.isZero() && p.Y == p.Z && !p.Y.isZero()

    /** dbl-2008-hwcd (ed25519_basic.py:35-51). */
    internal fun double(p: Point): Point {
        val a = p.X.mul(p.X)
        val b = p.Y.mul(p.Y)
        val c = TWO.mul(p.Z).mul(p.Z)
        val d = a.negate()
        val j = p.X.add(p.Y)
        val e = j.mul(j).sub(a).sub(b)
        val g = d.add(b)
        val f = g.sub(c)
        val h = d.sub(b)
        return Point(e.mul(f), g.mul(h), f.mul(g), e.mul(h))
    }

    /** Unified add-2008-hwcd-3 (ed25519_basic.py:53-70); safe for all points. */
    internal fun add(p: Point, q: Point): Point {
        val a = p.Y.sub(p.X).mul(q.Y.sub(q.X))
        val b = p.Y.add(p.X).mul(q.Y.add(q.X))
        val c = p.T.mul(D).mul(TWO).mul(q.T)
        val d = p.Z.mul(TWO).mul(q.Z)
        val e = b.sub(a)
        val f = d.sub(c)
        val g = d.add(c)
        val h = b.add(a)
        return Point(e.mul(f), g.mul(h), f.mul(g), e.mul(h))
    }

    /** Negation in extended coordinates: (-X, Y, Z, -T). */
    internal fun negate(p: Point): Point = Point(p.X.negate(), p.Y, p.Z, p.T.negate())

    /** Double-and-add scalar multiplication using the unified add (safe for all points). */
    internal fun scalarMultiply(p: Point, s: Scalar): Point {
        var result = Point.IDENTITY
        for (bit in 255 downTo 0) {
            result = double(result)
            if (s.testBit(bit)) result = add(result, p)
        }
        return result
    }

    internal fun scalarMultiply(p: Point, n: Int): Point = scalarMultiply(p, Scalar.fromBigInteger(BigInteger.valueOf(n.toLong())))

    // ---- Encoding ----------------------------------------------------------

    /** 32-byte little-endian Y with the sign bit (MSB) from X parity. */
    internal fun compress(p: Point): ByteArray {
        val (x, y) = toAffine(p)
        val out = y.toBytesLE()
        if (x.isOdd()) out[31] = (out[31].toInt() or 0x80).toByte()
        return out
    }

    /** Decode a compressed point; throws on non-canonical / off-curve inputs. */
    internal fun decompress(bytes: ByteArray): Point {
        require(bytes.size >= 32) { "compressed point must be 32 bytes" }
        val copy = bytes.copyOf(32)
        val sign = (copy[31].toInt() ushr 7) and 1
        copy[31] = (copy[31].toInt() and 0x7f).toByte()
        val y = FieldElement.fromBytesLE(copy)
        var x = xrecover(y)
        if ((x.isOdd() && sign == 0) || (!x.isOdd() && sign == 1)) x = x.negate()
        require(isOnCurve(x, y)) { "decoding point that is not on curve" }
        return fromAffine(x, y)
    }

    /** Strict subgroup validation (ed25519_basic.py:342-351). */
    internal fun bytesToElement(bytes: ByteArray): Point {
        val p = decompress(bytes)
        require(!isIdentity(p)) { "element was Zero" }
        require(isIdentity(scalarMultiply(p, Scalar.L_SCALAR))) { "element is not in the right group" }
        return p
    }

    // ---- Scalars -----------------------------------------------------------

    /**
     * Big-endian bytes -> scalar mod L (util.py:23-26). This is the conversion
     * used for HKDF digests and CSPRNG bytes. For Python-compatible wire
     * scalar deserialization use [bytesToScalarLE].
     */
    internal fun bytesToScalar(bytes: ByteArray): Scalar =
        Scalar.fromBigInteger(BigInteger(1, bytes).mod(Scalar.L_BIG))

    /** Little-endian 32-byte wire scalar (ed25519_basic.py:145-147). */
    internal fun bytesToScalarLE(bytes: ByteArray): Scalar =
        Scalar.fromBytesLE(bytes).modL()

    /** 64 CSPRNG bytes, big-endian, mod L (ed25519_basic.py:162-165). */
    internal fun randomScalar(random: SecureRandom = SecureRandom()): Scalar {
        val entropy = ByteArray(64)
        random.nextBytes(entropy)
        return bytesToScalar(entropy)
    }

    // ---- HKDF / arbitrary element ------------------------------------------

    private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        // HMAC with an empty key equals HMAC with a block-sized (64) zero key.
        val effectiveKey = if (key.isEmpty()) ByteArray(64) else key
        mac.init(SecretKeySpec(effectiveKey, "HmacSHA256"))
        return mac.doFinal(data)
    }

    /** HKDF-SHA256 with the given info and empty salt (groups.py:81-87). */
    private fun hkdfSha256(ikm: ByteArray, info: ByteArray, length: Int): ByteArray {
        val prk = hmacSha256(ByteArray(0), ikm)
        val out = ByteArray(length)
        var filled = 0
        var counter = 1
        var t = ByteArray(0)
        while (filled < length) {
            val block = ByteArray(t.size + info.size + 1)
            System.arraycopy(t, 0, block, 0, t.size)
            System.arraycopy(info, 0, block, t.size, info.size)
            block[block.size - 1] = counter.toByte()
            t = hmacSha256(prk, block)
            val take = minOf(t.size, length - filled)
            System.arraycopy(t, 0, out, filled, take)
            filled += take
            counter++
        }
        return out
    }

    /**
     * Hash an arbitrary seed to a subgroup element (ed25519_basic.py:271-333).
     * HKDF-SHA256(salt=b"", info="SPAKE2 arbitrary element", 48B), reduce
     * big-endian mod Q, then try successive Y values until one maps to a
     * curve point; multiply by 8 to land in the prime-order subgroup.
     */
    internal fun arbitraryElement(seed: ByteArray): Point {
        val hseed = hkdfSha256(seed, "SPAKE2 arbitrary element".toByteArray(Charsets.US_ASCII), 48)
        val yBase = BigInteger(1, hseed).mod(FieldElement.Q_BIG)
        var plus = 0
        while (true) {
            val y = FieldElement.fromBigInteger(yBase.add(BigInteger.valueOf(plus.toLong())).mod(FieldElement.Q_BIG))
            val x = xrecover(y)
            if (isOnCurve(x, y)) {
                val p = fromAffine(x, y)
                val p8 = scalarMultiply(p, Scalar.EIGHT)
                if (!isIdentity(p8)) {
                    require(isIdentity(scalarMultiply(p8, Scalar.L_SCALAR))) {
                        "arbitrary element failed subgroup check"
                    }
                    return p8
                }
            }
            plus++
        }
    }
}
