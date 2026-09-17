package com.mudlej.mjgallery

import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.library.RefreshTrigger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ForegroundRefreshGateTest {
    private val full = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
    private val selected = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)

    @Test fun `process startup owns initial reconciliation and internal round trip adds none`() {
        for (scope in listOf(full, selected)) {
            val gate = ForegroundRefreshGate(scope)
            gate.started()
            assertNull(gate.resumed(scope, sameActivity = false))
            gate.started()
            assertNull(gate.resumed(scope, sameActivity = false))
            gate.stopped(changingConfigurations = false)
            gate.started()
            assertNull(gate.resumed(scope, sameActivity = false))
            gate.stopped(changingConfigurations = false)
        }
    }

    @Test fun `background return always reconciles full and unchanged selected access`() {
        for (scope in listOf(full, selected)) {
            val gate = ForegroundRefreshGate(scope)
            gate.started()
            gate.resumed(scope, sameActivity = false)
            gate.stopped(changingConfigurations = false)
            gate.started()
            assertEquals(RefreshTrigger.RESUME, gate.resumed(scope, sameActivity = true))
        }
    }

    @Test fun `selected access resume after external dialog reconciles without a stop`() {
        val gate = ForegroundRefreshGate(selected)
        gate.started()
        gate.resumed(selected, sameActivity = false)
        repeat(2) {
            assertEquals(RefreshTrigger.RESUME, gate.resumed(selected, sameActivity = true))
        }
    }

    @Test fun `configuration recreation is not a background return`() {
        for (scope in listOf(full, selected)) {
            val gate = ForegroundRefreshGate(scope)
            gate.started()
            gate.resumed(scope, sameActivity = false)
            gate.stopped(changingConfigurations = true)
            gate.started()
            assertNull(gate.resumed(scope, sameActivity = false))
        }
    }

    @Test fun `changed grants preempt even an internal or configuration resume`() {
        val gate = ForegroundRefreshGate(full)
        gate.started()
        gate.resumed(full, sameActivity = false)
        assertEquals(RefreshTrigger.PERMISSION_RESULT, gate.resumed(selected, sameActivity = false))
        val denied = MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED)
        assertEquals(RefreshTrigger.PERMISSION_RESULT, gate.resumed(denied, sameActivity = true))
        assertEquals(RefreshTrigger.PERMISSION_RESULT, gate.resumed(full, sameActivity = true))
    }
}
