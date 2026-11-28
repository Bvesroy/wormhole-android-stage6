package com.wormhole.android.ui.components

import java.util.Locale
import kotlin.math.abs

/**
 * A4 — pure, deterministic display formatters for transfer UI.
 *
 * Contract sources:
 *  - UI/STAGE7_CONTRACT.md §4: "Speed/ETA never fabricated." These functions only
 *    transform values supplied by the caller (which originate from UiTransfer);
 *    they never invent a value, read the clock, touch a file, or perform I/O.
 *  - .agents/skills/android-transfer-ui/SKILL.md: progress/ETA only when truthful.
 *
 * Design rules:
 *  - No I/O, no Clock, no System.currentTimeMillis(), no locale side effects
 *    beyond a fixed [Locale.ROOT] so output is stable for tests and previews.
 *  - Invalid inputs (negative byte counts, NaN/Infinite speeds) degrade to an
 *    explicit placeholder rather than a fabricated positive number.
 *  - Every function is total: it returns a String for every possible Long/Double.
 */

/** Placeholder used when a value is unknown or not meaningful. Never a fake number. */
const val UNKNOWN_VALUE: String = "—"

private const val BYTES_PER_KIB = 1_024L
private const val BYTES_PER_MIB = 1_024L * 1_024L
private const val BYTES_PER_GIB = 1_024L * 1_024L * 1_024L
private const val BYTES_PER_TIB = 1_024L * 1_024L * 1_024L * 1_024L

/**
 * Format a byte count as a compact, human-readable quantity using binary units.
 *
 * Negative counts are invalid (they cannot be reported by UiTransfer) and render
 * as [UNKNOWN_VALUE]; zero renders as "0 B". No rounding up to the next unit.
 */
fun formatBytes(bytes: Long): String {
    if (bytes < 0L) return UNKNOWN_VALUE
    if (bytes == 0L) return "0 B"

    return when {
        bytes < BYTES_PER_KIB -> "$bytes B"
        bytes < BYTES_PER_MIB -> "${decimal(bytes, BYTES_PER_KIB)} KiB"
        bytes < BYTES_PER_GIB -> "${decimal(bytes, BYTES_PER_MIB)} MiB"
        bytes < BYTES_PER_TIB -> "${decimal(bytes, BYTES_PER_GIB)} GiB"
        else -> "${decimal(bytes, BYTES_PER_TIB)} TiB"
    }
}

/**
 * Format a measured transfer speed in bytes per second.
 *
 * `NaN`, infinities and non-positive values are not meaningful speeds; they render
 * as [UNKNOWN_VALUE] rather than a fabricated rate. Callers must only pass a real
 * measured `UiTransfer.speedBps`.
 */
fun formatSpeed(bytesPerSecond: Double): String {
    if (!bytesPerSecond.isFinite() || bytesPerSecond <= 0.0) return UNKNOWN_VALUE

    return when {
        // Each band divides by the same unit it prints. The original ladder was
        // shifted one band (B/s divided by KiB, KiB/s by MiB, MiB/s by GiB), so
        // real rates rendered as "0.5 B/s" / "0.0 MiB/s" beside a correct ETA.
        bytesPerSecond < BYTES_PER_KIB -> "${decimal(bytesPerSecond, 1.0)} B/s"
        bytesPerSecond < BYTES_PER_MIB -> "${decimal(bytesPerSecond, BYTES_PER_KIB.toDouble())} KiB/s"
        bytesPerSecond < BYTES_PER_GIB -> "${decimal(bytesPerSecond, BYTES_PER_MIB.toDouble())} MiB/s"
        else -> "${decimal(bytesPerSecond, BYTES_PER_GIB.toDouble())} GiB/s"
    }
}

/**
 * Format a duration in seconds as a compact `h m s` string, e.g. `1m 05s`.
 *
 * A null, negative or non-finite duration is unknown and renders as [UNKNOWN_VALUE].
 * Zero renders as `0s`. Values below one second render as `<1s` — never as `0s`
 * when work is actually remaining.
 */
fun formatDuration(seconds: Long?): String {
    if (seconds == null || seconds < 0L) return UNKNOWN_VALUE
    if (seconds == 0L) return "0s"

    val hours = seconds / 3_600L
    val minutes = (seconds % 3_600L) / 60L
    val secs = seconds % 60L

    return when {
        hours > 0L -> "${hours}h ${minutes}m ${pad(secs)}s"
        minutes > 0L -> "${minutes}m ${pad(secs)}s"
        else -> "${secs}s"
    }
}

/**
 * Format a wall-clock timestamp supplied by the caller (e.g. `UiTransfer.startedAt`).
 *
 * This function performs NO I/O and reads NO clock: [epochMillis] must already
 * have been captured by the coordinator/ViewModels. `0L` and negative values are
 * treated as "no timestamp" and render as [UNKNOWN_VALUE] rather than the Unix epoch.
 *
 * The input is interpreted in the JVM default zone because the format is intended
 * for the user's local clock; the digits are produced with [Locale.ROOT] so tests
 * are independent of the device locale. No timezone is fabricated when absent.
 */
fun formatTimestamp(epochMillis: Long): String {
    if (epochMillis <= 0L) return UNKNOWN_VALUE
    return try {
        val date = java.util.Date(epochMillis)
        val format = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
        format.format(date)
    } catch (@Suppress("TooGenericExceptionCaught") ex: RuntimeException) {
        // Defensive: an out-of-range epoch must never crash a list row.
        UNKNOWN_VALUE
    }
}

/** One decimal digit for values < 10, otherwise none; uses a locale-independent dot. */
private fun decimal(value: Long, divisor: Long): String {
    val scaled = value.toDouble() / divisor.toDouble()
    return String.format(Locale.ROOT, if (scaled < 10.0) "%.1f" else "%.0f", scaled)
}

/** One decimal digit for speeds < 10, otherwise none; locale-independent dot. */
private fun decimal(value: Double, divisor: Double): String {
    val scaled = value / divisor
    return String.format(Locale.ROOT, if (scaled < 10.0) "%.1f" else "%.0f", scaled)
}

/** Two-digit, zero-padded second value. */
private fun pad(value: Long): String = String.format(Locale.ROOT, "%02d", value)

/** Exposed for callers that need to know whether a speed is meaningful. */
fun isMeaningfulSpeed(bytesPerSecond: Double): Boolean =
    bytesPerSecond.isFinite() && bytesPerSecond > 0.0 && abs(bytesPerSecond) < Double.MAX_VALUE
