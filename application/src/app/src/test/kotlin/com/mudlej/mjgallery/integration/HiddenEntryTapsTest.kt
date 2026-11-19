package com.mudlej.mjgallery.integration

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HiddenEntryTapsTest {
    @Test fun tenQuickTrashTapsOpenTheHiddenPage() {
        val taps = HiddenEntryTaps()
        assertFalse((0 until 9).any { taps.tap(true, it * 500L) })
        assertTrue(taps.tap(true, 4_500L))
        assertFalse(taps.tap(true, 4_600L))
    }

    @Test fun aSlowTapOrAnotherDestinationRestartsTheCount() {
        val taps = HiddenEntryTaps()
        repeat(9) { taps.tap(true, it * 100L) }
        assertFalse(taps.tap(true, 2_000L))
        repeat(8) { taps.tap(true, 2_100L + it * 100L) }
        taps.tap(false, 3_000L)
        assertFalse(taps.tap(true, 3_100L))
    }
}
