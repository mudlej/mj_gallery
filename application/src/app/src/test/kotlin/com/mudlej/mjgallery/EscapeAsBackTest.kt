package com.mudlej.mjgallery

import android.view.KeyEvent
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EscapeAsBackTest {
    private fun escape(action: Int = KeyEvent.ACTION_UP, repeat: Int = 0, canceled: Boolean = false,
        hasCallbacks: Boolean = true, dispatchWithoutCallbacks: Boolean = true) =
        escapeActsAsBack(KeyEvent.KEYCODE_ESCAPE, action, repeat, canceled, hasCallbacks, dispatchWithoutCallbacks)

    @Test fun `escape up acts as back in secondary screens even without back callbacks`() {
        assertTrue(escape(hasCallbacks = false))
        assertTrue(escape())
    }

    @Test fun `a MainActivity root keeps escape unconsumed when no back callback is enabled`() {
        assertFalse(escape(hasCallbacks = false, dispatchWithoutCallbacks = false))
        assertTrue(escape(hasCallbacks = true, dispatchWithoutCallbacks = false))
    }

    @Test fun `only a fresh uncancelled escape key up acts as back`() {
        assertFalse(escape(action = KeyEvent.ACTION_DOWN))
        assertFalse(escape(repeat = 1))
        assertFalse(escape(canceled = true))
        assertFalse(escapeActsAsBack(KeyEvent.KEYCODE_BACK, KeyEvent.ACTION_UP, 0, false, true, true))
    }
}
