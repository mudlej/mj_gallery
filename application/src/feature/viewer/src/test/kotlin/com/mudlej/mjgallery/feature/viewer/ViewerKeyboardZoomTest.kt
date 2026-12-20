package com.mudlej.mjgallery.feature.viewer

import androidx.compose.ui.input.key.Key
import com.mudlej.mjgallery.media.ViewerZoomCommand
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class ViewerKeyboardZoomTest {
    @Test fun `plus equals minus and zero map to the accessibility zoom actions`() {
        assertEquals(ViewerZoomCommand.ZOOM_IN, viewerZoomCommand(Key.Plus))
        assertEquals(ViewerZoomCommand.ZOOM_IN, viewerZoomCommand(Key.Equals))
        assertEquals(ViewerZoomCommand.ZOOM_OUT, viewerZoomCommand(Key.Minus))
        assertEquals(ViewerZoomCommand.RESET, viewerZoomCommand(Key.Zero))
        assertNull(viewerZoomCommand(Key.Spacebar))
    }
}
