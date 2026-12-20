package com.mudlej.mjgallery.feature.viewer

import com.mudlej.mjgallery.domain.media.MediaKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ViewerSwipeCloseTest {
    @Test fun onlyAMostlyDownwardDragStartsASwipe() {
        assertTrue(swipeStarts(dx = 5f, dy = 20f, held = false))
        assertFalse(swipeStarts(dx = 0f, dy = -20f, held = false))
        assertFalse(swipeStarts(dx = 20f, dy = 20f, held = false))
        assertFalse(swipeStarts(dx = -30f, dy = 10f, held = false))
    }

    @Test fun aPhotoCaughtWhileSpringingBackCanAlsoBePushedUp() {
        assertTrue(swipeStarts(dx = 5f, dy = -20f, held = true))
        assertFalse(swipeStarts(dx = 30f, dy = -10f, held = true))
    }

    @Test fun grabbingAPhotoKeepsWhereItIs() {
        val state = ViewerSwipeState().apply { extent = 1000f }
        assertFalse(state.active)
        state.dragTo(200f)
        assertTrue(state.active)
        assertEquals(200f, state.grab())
        assertEquals(200f, state.offset)
    }

    @Test fun aHeldPhotoStaysActiveEvenBackAtItsStart() {
        val state = ViewerSwipeState().apply { extent = 1000f }
        state.grab()
        state.dragTo(0f)
        assertTrue(state.active)
        state.letGo()
        assertFalse(state.active)
    }

    @Test fun aLongDragOrADownwardFlingCloses() {
        assertTrue(swipeCloses(offset = 130f, velocity = 0f, distance = 120f, minimumVelocity = 900f))
        assertTrue(swipeCloses(offset = 30f, velocity = 1200f, distance = 120f, minimumVelocity = 900f))
        assertFalse(swipeCloses(offset = 60f, velocity = 300f, distance = 120f, minimumVelocity = 900f))
        assertFalse(swipeCloses(offset = 0f, velocity = 1200f, distance = 120f, minimumVelocity = 900f))
    }

    @Test fun swipeCloseEligibilityComesFromThePage() {
        assertTrue(swipeCloseEligible(MediaKind.VIDEO, ready = false, fitted = false))
        assertTrue(swipeCloseEligible(MediaKind.VIDEO, ready = true, fitted = false))
        assertFalse(swipeCloseEligible(MediaKind.IMAGE, ready = false, fitted = true))
        assertFalse(swipeCloseEligible(MediaKind.IMAGE, ready = true, fitted = false))
        assertTrue(swipeCloseEligible(MediaKind.IMAGE, ready = true, fitted = true))
    }

    @Test fun thePhotoShrinksUntilHalfTheScreenAndNeverMovesUp() {
        val state = ViewerSwipeState().apply { extent = 1000f }
        state.dragTo(-50f)
        assertEquals(0f, state.offset)
        assertEquals(1f, state.scale)
        state.dragTo(250f)
        assertEquals(0.5f, state.fraction)
        state.dragTo(900f)
        assertEquals(1f, state.fraction)
        assertEquals(0.85f, state.scale, 0.0001f)
    }
}
