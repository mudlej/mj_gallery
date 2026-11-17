package com.mudlej.mjgallery.preferences

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class HideTipTest {
    @Test
    fun `the first two showings have no opt out and later ones do`() {
        assertEquals(HideTip(offersOptOut = false), AppPreferences(hideTipShown = 0).nextHideTip())
        assertEquals(HideTip(offersOptOut = false), AppPreferences(hideTipShown = 1).nextHideTip())
        assertEquals(HideTip(offersOptOut = true), AppPreferences(hideTipShown = 2).nextHideTip())
        assertEquals(HideTip(offersOptOut = true), AppPreferences(hideTipShown = 40).nextHideTip())
    }

    @Test
    fun `a disabled tip is never offered`() {
        assertNull(AppPreferences(hideTipEnabled = false).nextHideTip())
        assertNull(AppPreferences(hideTipShown = 5, hideTipEnabled = false).nextHideTip())
    }
}
