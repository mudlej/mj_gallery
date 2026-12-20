package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.media.OutsideVideoStart
import com.mudlej.mjgallery.preferences.VideoStart
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OutsideViewerSettingsTest {
    @Test fun `outside video follows the when a video opens preference`() {
        assertEquals(OutsideVideoStart.TAP, VideoStart.TAP.toOutsideVideoStart())
        assertEquals(OutsideVideoStart.AUTOPLAY_MUTED, VideoStart.AUTOPLAY_MUTED.toOutsideVideoStart())
        assertEquals(OutsideVideoStart.AUTOPLAY_SOUND, VideoStart.AUTOPLAY_SOUND.toOutsideVideoStart())
    }
}
