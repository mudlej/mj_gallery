package com.mudlej.mjgallery.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.AnimatedMediaEngine
import com.mudlej.mjgallery.media.VideoResumePolicy
import com.mudlej.mjgallery.media.VideoSessionEngine
import com.mudlej.mjgallery.media.ViewerGifState
import com.mudlej.mjgallery.media.ViewerVideoState
import com.mudlej.mjgallery.preferences.VideoStart
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ViewerPlaybackSettingsTest {
    private val video = PlayingVideo()
    private val animated = ConfiguredAnimation()
    private var settings = ViewerSettings()
    private val session = ViewerPlaybackSession({ video }, { animated }) { settings }
    private val first = item(MediaKind.VIDEO, "video/mp4", 1)
    private val second = item(MediaKind.VIDEO, "video/mp4", 2)

    @Test fun `tap to play never starts a video or touches mute`() {
        session.setForeground(true)
        session.select(first)
        session.select(null)
        session.select(second)
        assertEquals(0, video.playToggles)
        assertEquals(0, video.muteToggles)
        assertEquals(listOf(VideoResumePolicy.UNTIL_EXIT), video.policies)
    }

    @Test fun `muted autoplay starts each newly opened video without sound`() {
        settings = ViewerSettings(videoStart = VideoStart.AUTOPLAY_MUTED)
        session.setForeground(true)
        session.select(first)
        assertTrue(video.state.value.playWhenReady)
        assertTrue(video.state.value.muted)
        assertEquals(1, video.playToggles)
        session.select(first.copy(generationModified = 9))
        session.select(first)
        assertEquals(1, video.playToggles)
        session.select(null)
        session.select(second)
        assertEquals(2, video.playToggles)
        assertTrue(video.state.value.muted)
    }

    @Test fun `autoplay with sound starts unmuted`() {
        settings = ViewerSettings(videoStart = VideoStart.AUTOPLAY_SOUND)
        session.setForeground(true)
        session.select(first)
        assertTrue(video.state.value.playWhenReady)
        assertFalse(video.state.value.muted)
    }

    @Test fun `a mute chosen by hand lasts for the following videos of the session`() {
        settings = ViewerSettings(videoStart = VideoStart.AUTOPLAY_MUTED)
        session.setForeground(true)
        session.select(first)
        session.toggleMute()
        assertFalse(video.state.value.muted)
        session.select(null)
        session.select(second)
        assertFalse(video.state.value.muted)
        assertTrue(video.state.value.playWhenReady)

        val loud = PlayingVideo()
        val other = ViewerPlaybackSession({ loud }, { animated }) { ViewerSettings(videoStart = VideoStart.AUTOPLAY_SOUND) }
        other.setForeground(true)
        other.select(first)
        other.toggleMute()
        other.select(null)
        other.select(second)
        assertTrue(loud.state.value.muted)
    }

    @Test fun `autoplay waits for the page to be in front and starts once`() {
        settings = ViewerSettings(videoStart = VideoStart.AUTOPLAY_SOUND)
        session.select(first)
        assertEquals(0, video.playToggles)
        session.setForeground(true)
        assertEquals(1, video.playToggles)
        session.setForeground(false)
        assertFalse(video.state.value.playWhenReady)
        session.setForeground(true)
        assertEquals(1, video.playToggles)
    }

    @Test fun `autoplay does not restart a video the user paused or a page that was left`() {
        settings = ViewerSettings(videoStart = VideoStart.AUTOPLAY_SOUND)
        session.setForeground(true)
        session.select(first)
        checkNotNull(session.video).togglePlayback()
        assertFalse(video.state.value.playWhenReady)
        session.select(first)
        session.setForeground(false)
        session.setForeground(true)
        assertFalse(video.state.value.playWhenReady)

        session.select(null)
        session.setForeground(false)
        session.select(second)
        session.select(null)
        session.setForeground(true)
        assertEquals(2, video.playToggles)
    }

    @Test fun `a swipe that returns resumes the autoplayed video once`() {
        settings = ViewerSettings(videoStart = VideoStart.AUTOPLAY_MUTED)
        session.setForeground(true)
        session.select(first)
        session.setForeground(false, swiping = true)
        session.setForeground(true)
        assertTrue(video.state.value.playWhenReady)
        assertEquals(2, video.playToggles)
    }

    @Test fun `the position policy and animation settings are given to each engine before its first selection`() {
        settings = ViewerSettings(videoResume = VideoResumePolicy.REMEMBER, animatedAutoplay = false, doubleTapZoom = 3f)
        session.select(first)
        assertEquals(listOf(VideoResumePolicy.REMEMBER), video.policies)
        assertEquals(listOf("policy", "select"), video.calls.take(2))
        session.select(item(MediaKind.IMAGE, "image/gif", 3))
        assertEquals(listOf("autoplay=false", "zoom=3.0", "select"), animated.calls.take(3))
    }

    @Test fun `animations autoplay and zoom by two unless told otherwise`() {
        session.select(item(MediaKind.IMAGE, "image/gif", 3))
        assertEquals(listOf("autoplay=true", "zoom=2.0", "select"), animated.calls.take(3))
    }

    @Test fun `settings arriving later configure the open video without reopening it`() {
        val video = PlayingVideo()
        val animated = ConfiguredAnimation()
        var ready = false
        var current = ViewerSettings()
        val session = ViewerPlaybackSession({ video }, { animated }, { ready }) { current }
        session.setForeground(true)
        session.select(first)
        assertTrue(video.policies.isEmpty())
        assertEquals(0, video.playToggles)
        assertEquals(1, video.calls.count { it == "select" })
        ready = true
        current = ViewerSettings(videoStart = VideoStart.AUTOPLAY_MUTED, videoResume = VideoResumePolicy.REMEMBER)
        session.settingsChanged()
        assertEquals(listOf(VideoResumePolicy.REMEMBER), video.policies)
        assertEquals(1, video.playToggles)
        assertTrue(video.state.value.playWhenReady)
        assertTrue(video.state.value.muted)
        assertEquals(1, video.calls.count { it == "select" })
    }

    @Test fun `settings arriving later reconfigure an animation already created`() {
        val animated = ConfiguredAnimation()
        var ready = false
        var current = ViewerSettings()
        val session = ViewerPlaybackSession({ PlayingVideo() }, { animated }, { ready }) { current }
        session.select(item(MediaKind.IMAGE, "image/gif", 3))
        assertEquals(listOf("autoplay=true", "zoom=2.0", "select"), animated.calls)
        ready = true
        current = ViewerSettings(animatedAutoplay = false, doubleTapZoom = 3f)
        session.settingsChanged()
        assertEquals(listOf("autoplay=true", "zoom=2.0", "select", "autoplay=false", "zoom=3.0"), animated.calls)
    }

    private fun item(kind: MediaKind, mime: String, id: Long) = MediaTile(
        MediaKey.create("external_primary", kind, id).getOrNull()!!,
        "source", mime, 20, 30, 0, 1000, 1, 1, 100,
    )

    private class PlayingVideo : VideoSessionEngine {
        override val state = MutableStateFlow(ViewerVideoState())
        val policies = mutableListOf<VideoResumePolicy>()
        val calls = mutableListOf<String>()
        var playToggles = 0
        var muteToggles = 0
        private var foreground = false
        override fun setResumePolicy(policy: VideoResumePolicy) { policies += policy; calls += "policy" }
        override fun select(source: MediaTile?) {
            calls += "select"
            if (source?.key != state.value.key) state.value = ViewerVideoState(key = source?.key, muted = state.value.muted)
        }
        override fun setForeground(active: Boolean) { foreground = active; if (!active) pause() }
        override fun pause() { state.value = state.value.copy(playing = false, playWhenReady = false) }
        override fun togglePlayback() {
            if (!foreground) return
            playToggles++
            val playing = !state.value.playWhenReady
            state.value = state.value.copy(playing = playing, playWhenReady = playing, playbackRequested = true)
        }
        override fun toggleMute() { muteToggles++; state.value = state.value.copy(muted = !state.value.muted) }
        override fun close() = Unit
        override fun trimMemory() = Unit
        override fun seek(position: Long) = Unit
        override fun sample() = Unit
        @Composable override fun Surface(modifier: Modifier, shutter: @Composable () -> Unit) = Unit
    }

    private class ConfiguredAnimation : AnimatedMediaEngine {
        override val state = MutableStateFlow(ViewerGifState())
        val calls = mutableListOf<String>()
        override fun setAutoplay(enabled: Boolean) { calls += "autoplay=$enabled" }
        override fun setDoubleTapZoom(scale: Float, steps: Boolean) { calls += "zoom=$scale" }
        override fun select(source: MediaTile?) { calls += "select" }
        override fun setForeground(active: Boolean) = Unit
        override fun pause() = Unit
        override fun close(): kotlinx.coroutines.Job = kotlinx.coroutines.Job().apply { complete() }
        override fun trimMemory() = Unit
        override fun togglePlayback() = Unit
        override fun seek(positionMs: Long) = Unit
        override fun setViewport(width: Int, height: Int) = Unit
        @Composable override fun Frame(source: MediaTile, width: Int, height: Int,
            onClickLabel: String, description: String, modifier: Modifier, onClick: () -> Unit) = Unit
    }
}
