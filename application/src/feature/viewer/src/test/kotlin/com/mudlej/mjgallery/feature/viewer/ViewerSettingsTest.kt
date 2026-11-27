package com.mudlej.mjgallery.feature.viewer

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.FastRewind
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Forward5
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Replay5
import com.mudlej.mjgallery.media.VideoResumePolicy
import com.mudlej.mjgallery.media.ViewerVideoState
import com.mudlej.mjgallery.preferences.AppChoice
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.AppToggle
import com.mudlej.mjgallery.preferences.DoubleTapZoom
import com.mudlej.mjgallery.preferences.SeekStep
import com.mudlej.mjgallery.preferences.VideoResume
import com.mudlej.mjgallery.preferences.VideoStart
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ViewerSettingsTest {
    @Test fun `untouched preferences give the viewer it had before the settings existed`() {
        val settings = AppPreferences().viewerSettings()
        assertEquals(ViewerSettings(), settings)
        assertEquals(VideoStart.TAP, settings.videoStart)
        assertEquals(VideoResumePolicy.UNTIL_EXIT, settings.videoResume)
        assertEquals(5, settings.seekStepSeconds)
        assertEquals(2f, settings.doubleTapZoom)
        assertTrue(settings.animatedAutoplay)
        assertFalse(settings.keepSystemBars)
    }

    @Test fun `every stored choice and switch reaches the viewer`() {
        val settings = AppPreferences(
            toggles = mapOf(AppToggle.VIEWER_SYSTEM_BARS to true, AppToggle.VIDEO_KEEP_SCREEN_ON to false,
                AppToggle.ANIMATED_AUTOPLAY to false),
            choices = mapOf(AppChoice.VIDEO_START to VideoStart.AUTOPLAY_MUTED.name,
                AppChoice.VIDEO_RESUME to VideoResume.REMEMBER.name, AppChoice.DOUBLE_TAP_ZOOM to DoubleTapZoom.X4.name,
                AppChoice.SEEK_STEP to SeekStep.S15.name),
        ).viewerSettings()
        assertEquals(ViewerSettings(VideoStart.AUTOPLAY_MUTED, VideoResumePolicy.REMEMBER, 15, keepScreenOn = false,
            doubleTapZoom = 4f, animatedAutoplay = false, keepSystemBars = true), settings)
        assertEquals(VideoResumePolicy.RESTART,
            AppPreferences(choices = mapOf(AppChoice.VIDEO_RESUME to VideoResume.RESTART.name)).viewerSettings().videoResume)
        assertEquals(3f,
            AppPreferences(choices = mapOf(AppChoice.DOUBLE_TAP_ZOOM to DoubleTapZoom.X3.name)).viewerSettings().doubleTapZoom)
    }

    @Test fun `the status bar hides with the controls unless system bars are kept`() {
        assertTrue(ViewerSettings().statusBarVisible(chrome = true))
        assertFalse(ViewerSettings().statusBarVisible(chrome = false))
        assertTrue(ViewerSettings(keepSystemBars = true).statusBarVisible(chrome = false))
        assertTrue(ViewerSettings(keepSystemBars = true).statusBarVisible(chrome = true))
    }

    @Test fun `the screen is kept on only while a video plays and the setting allows it`() {
        val on = ViewerSettings()
        assertTrue(on.keepsScreenOn(ViewerVideoState(playing = true, playWhenReady = true)))
        assertTrue(on.keepsScreenOn(ViewerVideoState(playWhenReady = true)))
        assertFalse(on.keepsScreenOn(ViewerVideoState()))
        assertFalse(on.keepsScreenOn(ViewerVideoState(playWhenReady = true, ended = true)))
        assertFalse(on.keepsScreenOn(ViewerVideoState(playWhenReady = true, failed = true)))
        assertFalse(ViewerSettings(keepScreenOn = false).keepsScreenOn(ViewerVideoState(playing = true, playWhenReady = true)))
    }

    @Test fun `the skip buttons move by the chosen step`() {
        assertEquals(25_000, seekTarget(30_000, 5, forward = false))
        assertEquals(35_000, seekTarget(30_000, 5, forward = true))
        assertEquals(40_000, seekTarget(30_000, 10, forward = true))
        assertEquals(15_000, seekTarget(30_000, 15, forward = false))
        assertEquals(-10_000, seekTarget(5_000, 15, forward = false))
    }

    @Test fun `a skip icon never states a number other than its step`() {
        assertSame(Icons.Rounded.Replay5, seekIcon(5, forward = false))
        assertSame(Icons.Rounded.Forward5, seekIcon(5, forward = true))
        assertSame(Icons.Rounded.Replay10, seekIcon(10, forward = false))
        assertSame(Icons.Rounded.Forward10, seekIcon(10, forward = true))
        assertSame(Icons.Rounded.FastRewind, seekIcon(15, forward = false))
        assertSame(Icons.Rounded.FastForward, seekIcon(15, forward = true))
    }
}
