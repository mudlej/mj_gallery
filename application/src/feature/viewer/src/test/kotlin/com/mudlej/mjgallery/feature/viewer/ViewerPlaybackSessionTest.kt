package com.mudlej.mjgallery.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import arrow.core.left
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.AnimatedMediaEngine
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import com.mudlej.mjgallery.media.VideoResumePolicy
import com.mudlej.mjgallery.media.VideoSessionEngine
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
import com.mudlej.mjgallery.media.ViewerGifState
import com.mudlej.mjgallery.media.ViewerVideoState
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerMediaFailure
import com.mudlej.mjgallery.media.ViewerPreviewSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ViewerPlaybackSessionTest {
    private val video = FakeVideo()
    private val animated = FakeAnimated()
    private var videoCreations = 0
    private var animatedCreations = 0
    private val session = ViewerPlaybackSession(
        VideoSessionEngineFactory { videoCreations++; video },
        AnimatedMediaEngineFactory { animatedCreations++; animated },
    )

    @Test fun `still only session never creates either engine including lifecycle and close`() {
        session.setForeground(true)
        session.select(item(MediaKind.IMAGE, "image/jpeg"))
        session.select(item(MediaKind.IMAGE, "image/png"))
        session.select(null)
        session.pause()
        session.setForeground(false)
        session.close()
        session.close()
        assertEquals(0, videoCreations)
        assertEquals(0, animatedCreations)
        assertNull(session.video)
        assertNull(session.animated)
    }

    @Test fun `selected video creates only video and inherits earlier foreground state`() {
        val source = item(MediaKind.VIDEO, "video/mp4")
        session.setForeground(true)
        session.select(source)
        assertEquals(1, videoCreations)
        assertEquals(0, animatedCreations)
        assertSame(video, session.video)
        assertEquals(listOf(source), video.selections)
        assertEquals(listOf(true), video.foreground)
        session.close()
        session.close()
        assertEquals(1, video.closes)
        assertEquals(0, animated.closes)
    }

    @Test fun `selected GIF creates only animation and inherits earlier foreground state`() {
        val source = item(MediaKind.IMAGE, "image/gif")
        session.setForeground(true)
        session.select(source)
        assertEquals(0, videoCreations)
        assertEquals(1, animatedCreations)
        assertSame(animated, session.animated)
        assertEquals(listOf(source), animated.selections)
        assertEquals(listOf(true), animated.foreground)
        session.close()
        session.close()
        assertEquals(0, video.closes)
        assertEquals(1, animated.closes)
    }

    @Test fun `source generation and size changes are forwarded without recreating engines`() {
        val source = item(MediaKind.VIDEO, "video/mp4")
        val changed = source.copy(generationModified = 9, size = 222)
        session.select(source)
        session.select(changed)
        assertEquals(listOf(source, changed), video.selections)
        val gif = item(MediaKind.IMAGE, "image/gif")
        val changedGif = gif.copy(generationModified = 12, size = 333)
        session.select(gif)
        session.select(changedGif)
        assertEquals(listOf(gif, changedGif), animated.selections)
        assertEquals(listOf(source, changed, null, null), video.selections)
        assertEquals(1, videoCreations)
        assertEquals(1, animatedCreations)
    }

    @Test fun `page away suspends selection but preserves one engine for revisits`() {
        val source = item(MediaKind.VIDEO, "video/mp4")
        val gif = item(MediaKind.IMAGE, "image/gif")
        session.select(source)
        session.select(gif)
        session.select(item(MediaKind.IMAGE, "image/jpeg"))
        session.select(source)
        session.select(gif)
        session.select(null)
        assertEquals(listOf(source, null, null, source, null, null), video.selections)
        assertEquals(listOf(gif, null, null, gif, null), animated.selections)
        assertEquals(1, videoCreations)
        assertEquals(1, animatedCreations)
        assertEquals(0, video.closes)
        assertEquals(0, animated.closes)
    }

    @Test fun `foreground and pause reach only owned engines and each closes exactly once`() {
        session.select(item(MediaKind.VIDEO, "video/mp4"))
        session.select(item(MediaKind.IMAGE, "image/gif"))
        session.setForeground(true)
        session.pause()
        session.setForeground(false)
        assertEquals(listOf(false, true, false), video.foreground)
        assertEquals(listOf(false, true, false), animated.foreground)
        assertEquals(1, video.pauses)
        assertEquals(1, animated.pauses)
        session.close()
        session.close()
        session.setForeground(true)
        session.pause()
        session.select(item(MediaKind.VIDEO, "video/mp4"))
        assertEquals(1, video.closes)
        assertEquals(1, animated.closes)
        assertEquals(1, video.pauses)
        assertEquals(1, animated.pauses)
        assertEquals(listOf(false, true, false), video.foreground)
        assertEquals(listOf(false, true, false), animated.foreground)
        assertEquals(2, video.selections.size)
        assertEquals(1, animated.selections.size)
    }

    @Test fun `selection after closing an unused session cannot allocate engines`() {
        session.close()
        session.select(item(MediaKind.VIDEO, "video/mp4"))
        session.select(item(MediaKind.IMAGE, "image/gif"))
        assertEquals(0, videoCreations)
        assertEquals(0, animatedCreations)
    }

    @Test fun `configuration replacement restores active playback after lifecycle pause`() {
        session.setForeground(true)
        session.select(item(MediaKind.VIDEO, "video/mp4"))
        video.state.value = ViewerVideoState(playing = true, playWhenReady = true)
        session.setForeground(false)
        video.state.value = video.state.value.copy(playing = false, playWhenReady = false)
        session.setForeground(false)
        session.hostStopped(changingConfigurations = true)
        session.setForeground(false)
        session.setForeground(true)
        assertEquals(1, video.playToggles)
        session.setForeground(true)
        assertEquals(1, video.playToggles, "Continuation is consumed once")
    }

    @Test fun `ordinary background and an explicit user pause never resume playback`() {
        session.setForeground(true)
        session.select(item(MediaKind.VIDEO, "video/mp4"))
        video.state.value = ViewerVideoState(playing = true, playWhenReady = true)
        session.setForeground(false)
        video.state.value = video.state.value.copy(playing = false, playWhenReady = false)
        session.hostStopped(changingConfigurations = false)
        session.setForeground(true)
        assertEquals(0, video.playToggles)
        session.setForeground(false)
        session.hostStopped(changingConfigurations = true)
        session.setForeground(true)
        assertEquals(0, video.playToggles)
    }

    @Test fun `page change and explicit session pause cancel configuration continuation`() {
        for (pageChanged in listOf(false, true)) {
            session.setForeground(true)
            session.select(item(MediaKind.VIDEO, "video/mp4"))
            video.state.value = ViewerVideoState(playing = true, playWhenReady = true)
            session.setForeground(false)
            video.state.value = video.state.value.copy(playing = false, playWhenReady = false)
            session.hostStopped(changingConfigurations = true)
            if (pageChanged) session.select(null) else session.pause()
            session.setForeground(true)
            assertEquals(0, video.playToggles)
        }
    }

    @Test fun `an abandoned swipe resumes the video it paused`() {
        session.setForeground(true)
        session.select(item(MediaKind.VIDEO, "video/mp4"))
        video.state.value = ViewerVideoState(playing = true, playWhenReady = true)
        session.setForeground(false, swiping = true)
        video.state.value = video.state.value.copy(playing = false, playWhenReady = false)
        session.setForeground(true)
        assertEquals(1, video.playToggles)
    }

    @Test fun `a completed swipe or a user pause never resumes playback`() {
        session.setForeground(true)
        session.select(item(MediaKind.VIDEO, "video/mp4"))
        video.state.value = ViewerVideoState(playing = true, playWhenReady = true)
        session.setForeground(false, swiping = true)
        video.state.value = video.state.value.copy(playing = false, playWhenReady = false)
        session.select(item(MediaKind.IMAGE, "image/jpeg"))
        session.setForeground(true)
        assertEquals(0, video.playToggles)
        session.select(item(MediaKind.VIDEO, "video/mp4"))
        session.setForeground(false, swiping = true)
        session.setForeground(true)
        assertEquals(0, video.playToggles)
    }

    @Test fun `poster failure cannot revoke an admitted video session or Play`() {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        val images = object : PreviewLoader {
            override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
            override suspend fun prepare(source: MediaTile, width: Int, height: Int) = ViewerMediaFailure.UNAVAILABLE.left()
            override fun offerOpening(frame: ViewerFrame): String = error("No poster")
            override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
            override fun discardOpening(id: String?) = Unit
            @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
        }
        try {
            val source = item(MediaKind.VIDEO, "video/mp4")
            val poster = ViewerPreviewSession(images, scope)
            session.setForeground(true)
            session.select(source)
            poster.load(source, 1080, 2400)
            assertTrue(poster.state.value.failed)
            checkNotNull(session.video).togglePlayback()
            assertEquals(1, video.playToggles)
            assertEquals(listOf(source), video.selections)
            assertEquals(1, videoCreations)
            assertFalse(video.state.value.failed)
        } finally { scope.cancel(); session.close() }
    }

    private fun item(kind: MediaKind, mime: String) = MediaTile(
        MediaKey.create("external_primary", kind, 1).getOrNull()!!,
        "source", mime, 20, 30, 0, 1000, 1, 1, 100,
    )

    private class FakeVideo : VideoSessionEngine {
        override val state = MutableStateFlow(ViewerVideoState())
        val selections = mutableListOf<MediaTile?>()
        val foreground = mutableListOf<Boolean>()
        var closes = 0
        var pauses = 0
        var playToggles = 0
        override fun setResumePolicy(policy: VideoResumePolicy) = Unit
        override fun select(source: MediaTile?) { selections += source }
        override fun setForeground(active: Boolean) { foreground += active }
        override fun pause() { pauses++ }
        override fun close() { closes++ }
        override fun trimMemory() = Unit
        override fun togglePlayback() { playToggles++ }
        override fun toggleMute() = Unit
        override fun seek(position: Long) = Unit
        override fun sample() = Unit
        @Composable override fun Surface(modifier: Modifier, shutter: @Composable () -> Unit) = Unit
    }

    private class FakeAnimated : AnimatedMediaEngine {
        override val state = MutableStateFlow(ViewerGifState())
        val selections = mutableListOf<MediaTile?>()
        val foreground = mutableListOf<Boolean>()
        var closes = 0
        var pauses = 0
        override fun select(source: MediaTile?) { selections += source }
        override fun setForeground(active: Boolean) { foreground += active }
        override fun pause() { pauses++ }
        override fun close(): kotlinx.coroutines.Job {
            closes++
            return kotlinx.coroutines.Job().apply { complete() }
        }
        override fun trimMemory() = Unit
        override fun togglePlayback() = Unit
        override fun seek(positionMs: Long) = Unit
        override fun setViewport(width: Int, height: Int) = Unit
        @Composable override fun Frame(source: MediaTile, width: Int, height: Int,
            onClickLabel: String, description: String, modifier: Modifier, onClick: () -> Unit) = Unit
    }
}
