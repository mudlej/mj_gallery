package com.mudlej.mjgallery.media

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ViewerZoomActionsTest {
    @Test fun `zoom in is offered below the maximum and zoom out above fit`() {
        assertTrue(zoomCanZoomIn(1f))
        assertTrue(zoomCanZoomIn(4f))
        assertFalse(zoomCanZoomIn(MAXIMUM_ZOOM))
        assertFalse(zoomCanZoomOut(1f))
        assertTrue(zoomCanZoomOut(1.01f))
        assertTrue(zoomCanZoomOut(MAXIMUM_ZOOM))
    }

    @Test fun `content bounds include scale offset and origin`() {
        val plain = zoomContentBounds(200f, 100f, 2f, 2f, 100f, 50f)
        assertEquals(100f, plain!!.left, 0.001f)
        assertEquals(50f, plain.top, 0.001f)
        assertEquals(500f, plain.right, 0.001f)
        assertEquals(250f, plain.bottom, 0.001f)

        val centered = zoomContentBounds(200f, 100f, 2f, 2f, 100f, 50f, 0.5f, 0.5f)!!
        assertEquals(0f, centered.left, 0.001f)
        assertEquals(0f, centered.top, 0.001f)
        assertEquals(400f, centered.right, 0.001f)
        assertEquals(200f, centered.bottom, 0.001f)
        assertNull(zoomContentBounds(0f, 100f, 2f, 2f, 0f, 0f))
    }

    @Test fun `pan directions exist only where the content extends past the viewport`() {
        val viewport = IntSize(1000, 2000)
        assertEquals(emptyList<ZoomPanDirection>(), zoomPanDirections(Rect(0f, 0f, 1000f, 2000f), viewport))
        assertEquals(listOf(ZoomPanDirection.LEFT), zoomPanDirections(Rect(-10f, 0f, 900f, 2000f), viewport))
        assertEquals(listOf(ZoomPanDirection.RIGHT), zoomPanDirections(Rect(100f, 0f, 1100f, 2000f), viewport))
        assertEquals(listOf(ZoomPanDirection.UP), zoomPanDirections(Rect(0f, -10f, 1000f, 1900f), viewport))
        assertEquals(listOf(ZoomPanDirection.DOWN), zoomPanDirections(Rect(0f, 100f, 1000f, 2100f), viewport))
        assertEquals(
            listOf(ZoomPanDirection.LEFT, ZoomPanDirection.RIGHT, ZoomPanDirection.UP, ZoomPanDirection.DOWN),
            zoomPanDirections(Rect(-10f, -10f, 1100f, 2100f), viewport),
        )
        assertEquals(emptyList<ZoomPanDirection>(), zoomPanDirections(Rect(-10f, -10f, 1100f, 2100f), IntSize.Zero))
    }

    @Test fun `zoom control routes commands only to its current owner`() {
        val control = ViewerZoomControl()
        val owner = Any()
        val received = mutableListOf<ViewerZoomCommand>()
        control.attach(owner) { received += it }
        control.dispatch(ViewerZoomCommand.ZOOM_IN)
        control.detach(Any())
        control.dispatch(ViewerZoomCommand.ZOOM_OUT)
        assertEquals(listOf(ViewerZoomCommand.ZOOM_IN, ViewerZoomCommand.ZOOM_OUT), received)
        control.detach(owner)
        control.dispatch(ViewerZoomCommand.RESET)
        assertEquals(listOf(ViewerZoomCommand.ZOOM_IN, ViewerZoomCommand.ZOOM_OUT), received)
    }

    @Test fun `a pan moves half the viewport toward the requested edge`() {
        val viewport = IntSize(400, 800)
        assertEquals(Offset(200f, 0f), zoomPanOffset(ZoomPanDirection.LEFT, viewport))
        assertEquals(Offset(-200f, 0f), zoomPanOffset(ZoomPanDirection.RIGHT, viewport))
        assertEquals(Offset(0f, 400f), zoomPanOffset(ZoomPanDirection.UP, viewport))
        assertEquals(Offset(0f, -400f), zoomPanOffset(ZoomPanDirection.DOWN, viewport))
    }
}
