package com.wormhole.android.ui.send

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import com.wormhole.android.ui.model.UiWormholeCode
import com.wormhole.android.ui.theme.WormholeIcons
import com.wormhole.android.ui.theme.WormholeTheme

/**
 * Secure display of a REAL Wormhole code plus an optional QR representation of that same code.
 *
 * SECURITY CONTRACT (UI/STAGE7_CONTRACT.md §0.3, §0.7, §5):
 *  - This composable performs NO I/O. Clipboard write, analytics, logging, and share-sheet
 *    dispatch are performed by the ViewModel (Team C4) via the callbacks below.
 *  - The raw code is never logged, never sent to analytics, and never stored by this file.
 *    It is rendered only in the user-visible [Text] and encoded into the QR matrix in memory.
 *  - QR is an ALTERNATE REPRESENTATION of the identical [UiWormholeCode.raw] string: not a
 *    new protocol, not a new code. A null code means "not generated yet" here, not
 *    an engine diagnosis; real engine-unavailable states are rendered by BlockedState.
 *
 * EXPECTED VIEWMODEL CALLBACK CONTRACT (for Team C4 — SendViewModel.kt):
 *  ```
 *  onCopyCode(code: UiWormholeCode)   // VM writes clipboard; emits UiEffect.Copied (snackbar)
 *  onShareCode(code: UiWormholeCode)  // VM builds ACTION_SEND with the raw code as text only
 *  onQrUnavailable()                  // VM emits snackbar "QR unavailable — copy the code instead"
 *  ```
 *  Copy confirmation snackbar is owned by C4 through [com.wormhole.android.ui.model.UiEffect.Copied].
 *  There is deliberately no logging/analytics hook on this surface.
 *
 * MOTION: colour transitions use WormholeTheme.motion durations/easing and collapse to zero
 * when [reduceMotion] is true. The caller (Team H owns the reduced-motion CompositionLocal)
 * supplies the flag, so this file performs no system-settings I/O.
 *
 * DESIGN TOKENS: extended colours come from `WormholeTheme.extendedColors` (Team A's
 * `ExtendedColors`); motion durations/easing are flat fields on `WormholeTheme.motion`
 * (`medium`, `decelerate`) and already honour reduced motion via `effectiveDuration`.
 * All other values come from standard Material3 roles + WormholeTheme spacing/shapes/elevation.
 */
@Composable
fun WormholeCodeDisplay(
    code: UiWormholeCode?,
    modifier: Modifier = Modifier,
    showQr: Boolean = true,
    reduceMotion: Boolean = false,
    onCopyCode: (UiWormholeCode) -> Unit = {},
    onShareCode: (UiWormholeCode) -> Unit = {},
    onQrUnavailable: () -> Unit = {},
) {
    val spacing = WormholeTheme.spacing
    val shapes = WormholeTheme.shapes

    if (code == null) {
        // Honest unavailable state: the engine supplied no code. Never fabricate a placeholder.
        Surface(
            modifier = modifier,
            shape = shapes.medium,
            color = MaterialTheme.colorScheme.surfaceVariant,
            tonalElevation = WormholeTheme.elevation.low,
        ) {
            Column(
                modifier = Modifier.padding(spacing.md),
                verticalArrangement = Arrangement.spacedBy(spacing.sm),
            ) {
                Text(
                    text = "No code available",
                    style = WormholeTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = "A secure code has not been generated yet. No placeholder code is shown.",
                    style = WormholeTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        return
    }

    val containerColor by animateColorAsState(
        targetValue = WormholeTheme.extendedColors.surfaceRaised,
        animationSpec = tween<androidx.compose.ui.graphics.Color>(
            durationMillis = if (reduceMotion) 0 else WormholeTheme.motion.effectiveDuration(WormholeTheme.motion.medium),
            easing = WormholeTheme.motion.decelerate,
        ),
        label = "codeContainerColor",
    )

    Surface(
        modifier = modifier,
        shape = shapes.large,
        color = containerColor,
        tonalElevation = WormholeTheme.elevation.medium,
    ) {
        Column(
            modifier = Modifier.padding(spacing.lg),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.md),
        ) {
            Text(
                text = "Your wormhole code",
                style = WormholeTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )

            // The canonical raw string is shown verbatim; nameplate/rest are only display grouping.
            // No maxLines/ellipsis: at high font scale the full code must remain visible.
            // Legibility comes only from theme typography/spacing tokens — no literal sp/dp.
            Text(
                text = code.raw,
                style = WormholeTheme.codeStyle.copy(
                    fontSize = WormholeTheme.typography.displaySmall.fontSize,
                    lineHeight = WormholeTheme.typography.displaySmall.lineHeight,
                    letterSpacing = WormholeTheme.typography.bodyMedium.letterSpacing,
                ),
                color = WormholeTheme.extendedColors.accent,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier
                    .padding(vertical = spacing.sm)
                    .semantics { contentDescription = "Wormhole code: ${code.raw}" },
            )

            Row(horizontalArrangement = Arrangement.spacedBy(spacing.sm)) {
                // Text buttons instead of icon buttons: no material-icons-extended dependency needed.
                // Minimum target derived from theme spacing (xxl + md = 64dp), no literal dp.
                val touchTarget = spacing.xxl + spacing.md
                OutlinedButton(
                    onClick = { onCopyCode(code) },
                    modifier = Modifier.heightIn(min = touchTarget),
                ) {
                    Icon(
                        imageVector = WormholeIcons.Copy,
                        contentDescription = null, // decorative: the "Copy code" label names the action
                        modifier = Modifier.size(spacing.md),
                    )
                    Spacer(Modifier.width(spacing.sm))
                    Text("Copy code", style = WormholeTheme.typography.labelLarge)
                }
                OutlinedButton(
                    onClick = { onShareCode(code) },
                    modifier = Modifier.heightIn(min = touchTarget),
                ) {
                    Icon(
                        imageVector = WormholeIcons.Share,
                        contentDescription = null, // decorative: the "Share" label names the action
                        modifier = Modifier.size(spacing.md),
                    )
                    Spacer(Modifier.width(spacing.sm))
                    Text("Share", style = WormholeTheme.typography.labelLarge)
                }
            }

            if (showQr) {
                val matrix = remember(code.raw) { QrEncoder.encode(code.raw) }
                if (matrix != null) {
                    // Alternate representation of the SAME code; the icon marks the QR affordance.
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                    ) {
                        Icon(
                            imageVector = WormholeIcons.Qr,
                            contentDescription = null, // decorative: the caption names the affordance
                            tint = WormholeTheme.extendedColors.accentMuted,
                            modifier = Modifier.size(spacing.md),
                        )
                        Text(
                            text = "Or scan this QR",
                            style = WormholeTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    QrMatrix(
                        matrix = matrix,
                        modifier = Modifier
                            .size(qrDisplaySize())
                            .semantics {
                                contentDescription = "QR code of the wormhole code. It encodes exactly " +
                                    "the same code shown above; scan it or share the text instead."
                            },
                    )
                } else {
                    // Defensive: code exceeds embedded QR capacity. Copy/share still works.
                    onQrUnavailable()
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(spacing.sm),
                    ) {
                        Icon(
                            imageVector = WormholeIcons.Error,
                            contentDescription = null, // decorative: the message carries the meaning
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(spacing.md),
                        )
                        Text(
                            text = "QR unavailable for this code length — copy or share the code above instead.",
                            style = WormholeTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

/** QR side length derived from theme spacing (no literal dp in feature code). */
@Composable
private fun qrDisplaySize(): Dp = WormholeTheme.spacing.xxl * 4

/**
 * Renders a QR matrix with Compose Canvas only — no image I/O, no file writes.
 * A 4-module quiet zone (ISO/IEC 18004) is drawn so scanners can lock on.
 */
@Composable
private fun QrMatrix(matrix: QrEncoder.QrMatrix, modifier: Modifier = Modifier) {
    val dark = MaterialTheme.colorScheme.onSurface
    val light = MaterialTheme.colorScheme.surface
    Canvas(modifier = modifier) {
        val quiet = 4
        val modules = matrix.size + quiet * 2
        val cell = minOf(size.width, size.height) / modules
        drawRect(color = light)
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (matrix[x, y]) {
                    drawRect(
                        color = dark,
                        topLeft = Offset((x + quiet) * cell, (y + quiet) * cell),
                        size = Size(cell, cell),
                    )
                }
            }
        }
    }
}

/**
 * Self-contained QR encoder (byte mode, ECC level L, versions 1–10).
 *
 * WHY EMBEDDED: no QR library is on the Stage 7 classpath (ui/build.gradle.kts is owned by the
 * integration lead and has no ZXing / qrcode dependency). Per the C2 task rules, dependencies
 * are NOT added here. This covers real Wormhole codes (typically 10–40 chars; v1-L holds
 * 17 bytes, v4-L 60, v10-L 271). Longer inputs return null so the UI degrades to copy/share
 * instead of fabricating data.
 *
 * RECOMMENDATION TO LEAD (optional, NOT applied by this agent): if codes can exceed ~270 bytes,
 * add `com.google.zxing:core` (or `io.github.g0dkar:qrcode-kotlin`) to ui/build.gradle.kts and
 * replace [QrEncoder.encode]; the composable API stays unchanged. No protocol change.
 *
 * Algorithm: ISO/IEC 18004 byte mode with Reed–Solomon over GF(256), mask patterns 0–7 with
 * penalty-rule selection, BCH format/version information. Written from the specification;
 * no third-party source code copied.
 */
internal object QrEncoder {

    data class QrMatrix(val size: Int, private val modules: BooleanArray) {
        operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
    }

    /** ECC level L (format bits 0b01); total codewords per version 1..10. */
    private val totalCodewords = intArrayOf(0, 26, 44, 70, 100, 134, 172, 196, 242, 292, 346)
    private val ecPerBlock = intArrayOf(0, 7, 10, 15, 20, 26, 18, 20, 24, 30, 18)
    private val numBlocks = intArrayOf(0, 1, 1, 1, 2, 2, 4, 4, 4, 5, 5)
    private val alignmentCenters = arrayOf(
        intArrayOf(), intArrayOf(), intArrayOf(6, 18), intArrayOf(6, 22), intArrayOf(6, 26),
        intArrayOf(6, 30), intArrayOf(6, 34), intArrayOf(6, 22, 38), intArrayOf(6, 24, 42),
        intArrayOf(6, 26, 46), intArrayOf(6, 28, 50),
    )

    fun encode(text: String): QrMatrix? {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val version = (1..10).firstOrNull { v ->
            val dataCodewords = totalCodewords[v] - ecPerBlock[v] * numBlocks[v]
            val countBits = if (v < 10) 8 else 16
            4 + countBits + bytes.size * 8 <= dataCodewords * 8
        } ?: return null

        val size = version * 4 + 17
        val dataCodewords = totalCodewords[version] - ecPerBlock[version] * numBlocks[version]
        val bits = buildDataBits(bytes, version, dataCodewords)
        val allCodewords = interleave(bits, numBlocks[version], dataCodewords, ecPerBlock[version])

        val function = Array(size) { BooleanArray(size) }
        val modules = Array(size) { BooleanArray(size) }
        drawFunctionPatterns(modules, function, version, size)

        var bestPenalty = Int.MAX_VALUE
        var bestModules: Array<BooleanArray>? = null
        for (mask in 0..7) {
            val candidate = modules.map { it.copyOf() }.toTypedArray()
            placeCodewords(candidate, function, size, allCodewords)
            applyMask(candidate, function, size, mask)
            drawFormatBits(candidate, function, size, mask)
            val p = penalty(candidate, size)
            if (p < bestPenalty) {
                bestPenalty = p
                bestModules = candidate
            }
        }
        val finalModules = bestModules ?: return null
        val flat = BooleanArray(size * size) { i -> finalModules[i / size][i % size] }
        return QrMatrix(size, flat)
    }

    /** Mode 0100 (byte), char count, payload, terminator, alternating pad bytes 0xEC/0x11. */
    private fun buildDataBits(bytes: ByteArray, version: Int, dataCodewords: Int): BooleanArray {
        val bits = ArrayList<Boolean>(dataCodewords * 8)
        fun append(value: Int, length: Int) {
            for (i in length - 1 downTo 0) bits.add((value shr i) and 1 == 1)
        }
        append(0b0100, 4)
        append(bytes.size, if (version < 10) 8 else 16)
        for (b in bytes) append(b.toInt() and 0xFF, 8)
        val capacity = dataCodewords * 8
        repeat(minOf(4, capacity - bits.size)) { bits.add(false) }
        while (bits.size % 8 != 0) bits.add(false)
        var pad = 0xEC
        while (bits.size < capacity) {
            append(pad, 8)
            pad = if (pad == 0xEC) 0x11 else 0xEC
        }
        return BooleanArray(capacity) { bits[it] }
    }

    /** Split into blocks, compute Reed–Solomon ECC, then interleave data and ECC bytes. */
    private fun interleave(
        dataBits: BooleanArray,
        blocks: Int,
        dataCodewords: Int,
        ecPerBlock: Int,
    ): BooleanArray {
        val shortLen = dataCodewords / blocks
        val longBlocks = dataCodewords % blocks
        val dataBlocks = Array(blocks) { i ->
            ByteArray(shortLen + if (i >= blocks - longBlocks) 1 else 0)
        }
        var bitPos = 0
        for (i in 0 until blocks) {
            for (j in dataBlocks[i].indices) {
                var value = 0
                repeat(8) { value = (value shl 1) or (if (dataBits[bitPos++]) 1 else 0) }
                dataBlocks[i][j] = value.toByte()
            }
        }
        val eccBlocks = Array(blocks) { i -> reedSolomon(dataBlocks[i], ecPerBlock) }
        val result = ArrayList<Byte>(dataCodewords + ecPerBlock * blocks)
        for (j in 0 until dataBlocks.maxOf { it.size }) {
            for (i in 0 until blocks) if (j < dataBlocks[i].size) result.add(dataBlocks[i][j])
        }
        for (j in 0 until ecPerBlock) {
            for (i in 0 until blocks) result.add(eccBlocks[i][j])
        }
        return BooleanArray(result.size * 8) { i -> (result[i / 8].toInt() shr (7 - i % 8)) and 1 == 1 }
    }

    private val gfExp = IntArray(512)
    private val gfLog = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            gfExp[i] = x
            gfLog[x] = i
            x = x shl 1
            if (x and 0x100 != 0) x = x xor 0x11D
        }
        for (i in 255 until 512) gfExp[i] = gfExp[i - 255]
    }

    private fun gfMul(a: Int, b: Int): Int =
        if (a == 0 || b == 0) 0 else gfExp[gfLog[a] + gfLog[b]]

    private fun reedSolomon(data: ByteArray, degree: Int): ByteArray {
        val generator = IntArray(degree)
        generator[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in degree - 1 downTo 1) {
                generator[j] = generator[j - 1] xor gfMul(generator[j], root)
            }
            generator[0] = gfMul(generator[0], root)
            root = gfMul(root, 2)
        }
        val result = ByteArray(degree)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor (result[0].toInt() and 0xFF)
            for (j in 0 until degree - 1) result[j] = result[j + 1]
            result[degree - 1] = 0
            for (j in 0 until degree) {
                result[j] = (result[j].toInt() xor gfMul(generator[j], factor)).toByte()
            }
        }
        return result
    }

    private fun drawFunctionPatterns(m: Array<BooleanArray>, f: Array<BooleanArray>, version: Int, size: Int) {
        fun setFunction(x: Int, y: Int, dark: Boolean) {
            if (x in 0 until size && y in 0 until size) {
                m[y][x] = dark
                f[y][x] = true
            }
        }
        // Finder patterns + separators (dist 2 and 4 are light rings/separator).
        for (i in -4..4) for (j in -4..4) {
            val d = maxOf(kotlin.math.abs(i), kotlin.math.abs(j))
            val dark = d != 2 && d != 4
            setFunction(3 + j, 3 + i, dark)
            setFunction(size - 4 + j, 3 + i, dark)
            setFunction(3 + j, size - 4 + i, dark)
        }
        // Timing patterns.
        for (i in 0 until size) {
            setFunction(6, i, i % 2 == 0)
            setFunction(i, 6, i % 2 == 0)
        }
        // Alignment patterns (skip the three that overlap finder patterns).
        val centers = alignmentCenters[version]
        for (i in centers.indices) for (j in centers.indices) {
            if ((i == 0 && j == 0) ||
                (i == 0 && j == centers.lastIndex) ||
                (i == centers.lastIndex && j == 0)
            ) continue
            val cx = centers[j]; val cy = centers[i]
            for (dy in -2..2) for (dx in -2..2) {
                setFunction(cx + dx, cy + dy, maxOf(kotlin.math.abs(dx), kotlin.math.abs(dy)) != 1)
            }
        }
        // Version information (v >= 7): 6-bit version + 12-bit BCH remainder.
        if (version >= 7) {
            var rem = version
            for (i in 0..11) rem = (rem shl 1) xor (if (rem shr 11 and 1 != 0) 0x1F25 else 0)
            val bits = (version shl 12) or rem
            for (i in 0..17) {
                val bit = bits shr i and 1 != 0
                setFunction(size - 11 + i % 3, i / 3, bit)
                setFunction(i / 3, size - 11 + i % 3, bit)
            }
        }
        // Fixed dark module.
        setFunction(8, size - 8, true)
        // Reserve format-info areas as function modules (values drawn later per mask).
        for (i in 0..8) {
            if (i < 6) {
                setFunction(i, 8, false)
                setFunction(8, i, false)
            }
            setFunction(8, size - 1 - i, false)
            setFunction(size - 1 - i, 8, false)
        }
    }

    private fun placeCodewords(m: Array<BooleanArray>, f: Array<BooleanArray>, size: Int, bits: BooleanArray) {
        var bit = 0
        var right = size - 1
        while (right >= 1) {
            if (right == 6) right = 5 // skip vertical timing column
            for (vert in 0 until size) {
                val y = if ((right + 1) and 2 == 0) size - 1 - vert else vert
                for (j in 0..1) {
                    val x = right - j
                    if (!f[y][x] && bit < bits.size) m[y][x] = bits[bit++]
                }
            }
            right -= 2
        }
    }

    private fun applyMask(m: Array<BooleanArray>, f: Array<BooleanArray>, size: Int, mask: Int) {
        for (y in 0 until size) for (x in 0 until size) {
            if (f[y][x]) continue
            val invert = when (mask) {
                0 -> (x + y) % 2 == 0
                1 -> y % 2 == 0
                2 -> x % 3 == 0
                3 -> (x + y) % 3 == 0
                4 -> (y / 2 + x / 3) % 2 == 0
                5 -> x * y % 2 + x * y % 3 == 0
                6 -> (x * y % 2 + x * y % 3) % 2 == 0
                else -> ((x + y) % 2 + x * y % 3) % 2 == 0
            }
            if (invert) m[y][x] = !m[y][x]
        }
    }

    /** ECC level L = 0b01; BCH(15,5) generator 0x537, XOR mask 0x5412. */
    private fun drawFormatBits(m: Array<BooleanArray>, f: Array<BooleanArray>, size: Int, mask: Int) {
        val data = (0b01 shl 3) or mask
        var rem = data
        for (i in 0..9) rem = (rem shl 1) xor (if (rem shr 10 and 1 != 0) 0x537 else 0)
        val bits = ((data shl 10) or rem) xor 0x5412
        fun bit(i: Int) = bits shr i and 1 != 0
        // Copy 1 around the top-left finder.
        for (i in 0..5) m[8][i] = bit(i)
        m[8][7] = bit(6); m[8][8] = bit(7); m[7][8] = bit(8)
        for (i in 9..14) m[14 - i][8] = bit(i)
        // Copy 2: left edge downward + bottom-right strip.
        for (i in 0..7) m[size - 1 - i][8] = bit(i)
        for (i in 8..14) m[8][size - 15 + i] = bit(i)
        m[size - 8][8] = true
        // Mark format modules as function modules so later mask passes never flip them.
        for (i in 0..8) {
            if (i < 6) { f[8][i] = true; f[i][8] = true }
            f[size - 1 - i][8] = true
            f[8][size - 1 - i] = true
        }
        f[8][7] = true; f[7][8] = true
    }

    /** ISO/IEC 18004 penalty rules 1–4 (lower is better). */
    private fun penalty(m: Array<BooleanArray>, size: Int): Int {
        var score = 0
        // Rule 1: five-or-more same-colour runs, rows and columns.
        for (i in 0 until size) {
            var color = false; var run = 0
            for (j in 0 until size) {
                val dark = m[i][j]
                if (dark == color) {
                    run++
                    if (run == 5) score += 3 else if (run > 5) score++
                } else { color = dark; run = 1 }
            }
            color = false; run = 0
            for (j in 0 until size) {
                val dark = m[j][i]
                if (dark == color) {
                    run++
                    if (run == 5) score += 3 else if (run > 5) score++
                } else { color = dark; run = 1 }
            }
        }
        // Rule 2: uniform 2x2 blocks.
        for (y in 0 until size - 1) for (x in 0 until size - 1) {
            val c = m[y][x]
            if (c == m[y][x + 1] && c == m[y + 1][x] && c == m[y + 1][x + 1]) score += 3
        }
        // Rule 3: finder-like 1:1:3:1:1 ratio with light border.
        val pattern = intArrayOf(1, 0, 1, 1, 1, 0, 1)
        for (y in 0 until size) for (x in 0 until size - 6) {
            if ((0..6).all { (if (m[y][x + it]) 1 else 0) == pattern[it] }) score += 40
            if ((0..6).all { (if (m[x + it][y]) 1 else 0) == pattern[it] }) score += 40
        }
        // Rule 4: dark-module ratio deviation from 50%.
        var dark = 0
        for (y in 0 until size) for (x in 0 until size) if (m[y][x]) dark++
        score += (kotlin.math.abs(dark * 100 / (size * size) - 50) / 5) * 10
        return score
    }
}
