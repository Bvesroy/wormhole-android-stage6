package com.wormhole.android.ui

import com.wormhole.android.ui.components.formatBytes
import com.wormhole.android.ui.components.formatSpeed
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Unit verdicts for the truthful formatters used by the progress surfaces.
 *
 * `formatSpeed` regressed once: the MiB/s band divided by GiB while printing
 * "MiB/s", so a real 6.6 MiB/s transfer rendered "0.0 MiB/s" next to a correct
 * ETA. These tests pin each band's divisor/label pair.
 */
class FormattingTests {

    @Test
    fun speedUsesTheUnitItPrints() {
        assertEquals("512 B/s", formatSpeed(512.0))
        assertEquals("1.5 KiB/s", formatSpeed(1_536.0))
        assertEquals("6.5 MiB/s", formatSpeed(6.5 * 1024 * 1024))
        assertEquals("2.0 GiB/s", formatSpeed(2.0 * 1024 * 1024 * 1024))
    }

    @Test
    fun unknownSpeedIsNotFabricated() {
        assertEquals("—", formatSpeed(0.0))
        assertEquals("—", formatSpeed(-1.0))
        assertEquals("—", formatSpeed(Double.NaN))
        assertEquals("—", formatSpeed(Double.POSITIVE_INFINITY))
    }

    @Test
    fun bytesUseBinaryUnits() {
        assertEquals("0 B", formatBytes(0L))
        assertEquals("36 B", formatBytes(36L))
        assertEquals("1.0 KiB", formatBytes(1_024L))
        assertEquals("14 MiB", formatBytes(14L * 1024 * 1024))
        assertEquals("1.0 GiB", formatBytes(1024L * 1024 * 1024))
        assertEquals("—", formatBytes(-1L))
    }
}
