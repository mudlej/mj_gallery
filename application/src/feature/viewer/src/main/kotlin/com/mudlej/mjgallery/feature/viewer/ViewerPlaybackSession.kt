package com.mudlej.mjgallery.feature.viewer

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.AnimatedMediaEngine
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import com.mudlej.mjgallery.media.VideoResumePolicy
import com.mudlej.mjgallery.media.VideoSessionEngine
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
import com.mudlej.mjgallery.media.mayAnimate
import com.mudlej.mjgallery.preferences.VideoStart

internal class ViewerPlaybackSession(
    private val videoFactory: VideoSessionEngineFactory,
    private val animatedFactory: AnimatedMediaEngineFactory,
    private val settingsReady: () -> Boolean = { true },
    private val settings: () -> ViewerSettings = { ViewerSettings() },
) {
    var video: VideoSessionEngine? = null
        private set
    var animated: AnimatedMediaEngine? = null
        private set
    private var foreground = false
    private var closed = false
    private var playingBeforeBackground = false
    private var resumeAfterRecreation = false
    private var resumeAfterSwipe = false
    private var selectedVideo: MediaKey? = null
    private var autoplayDue = false
    private var autoplayDecided = false
    private var resumeApplied: VideoResumePolicy? = null
    private var muteChosen = false

    fun select(source: MediaTile?) {
        if (closed) return
        val videoSource = source?.takeIf { it.key.kind == MediaKind.VIDEO }
        val opened = videoSource != null && videoSource.key != selectedVideo
        if (videoSource?.key != selectedVideo) {
            resumeAfterSwipe = false
            autoplayDue = false
            autoplayDecided = false
        }
        selectedVideo = videoSource?.key
        if (videoSource == null) {
            playingBeforeBackground = false
            resumeAfterRecreation = false
        }
        val animatedSource = source?.takeIf { it.mayAnimate() }
        if (videoSource != null && video == null) {
            val engine = videoFactory.create()
            video = engine
            applyResumePolicy()
            engine.setForeground(foreground)
        }
        if (animatedSource != null && animated == null) {
            animated = animatedFactory.create().also {
                it.setAutoplay(settings().animatedAutoplay)
                it.setDoubleTapZoom(settings().doubleTapZoom, settings().doubleTapSteps)
                it.setForeground(foreground)
            }
        }
        video?.select(videoSource)
        animated?.select(animatedSource)
        if (opened) applyAutoplay()
    }

    fun settingsChanged() {
        if (closed || !settingsReady()) return
        applyResumePolicy()
        val current = settings()
        animated?.setAutoplay(current.animatedAutoplay)
        animated?.setDoubleTapZoom(current.doubleTapZoom, current.doubleTapSteps)
        applyAutoplay()
    }

    private fun applyResumePolicy() {
        if (!settingsReady()) return
        val engine = video ?: return
        val policy = settings().videoResume
        if (resumeApplied == policy) return
        resumeApplied = policy
        engine.setResumePolicy(policy)
    }

    private fun applyAutoplay() {
        if (autoplayDecided || !settingsReady() || selectedVideo == null) return
        autoplayDecided = true
        val engine = video ?: return
        val state = engine.state.value
        if (state.playing || state.playWhenReady || state.ended || state.failed) return
        val start = settings().videoStart
        if (start == VideoStart.TAP) return
        if (!muteChosen) engine.setMuted(start == VideoStart.AUTOPLAY_MUTED)
        autoplayDue = true
        autoplayIfDue()
    }

    fun toggleMute() {
        if (closed) return
        muteChosen = true
        video?.toggleMute()
    }

    private fun autoplayIfDue() {
        val engine = video ?: return
        if (!autoplayDue || !foreground) return
        autoplayDue = false
        if (engine.state.value.let { !it.playing && !it.playWhenReady && !it.ended && !it.failed }) engine.togglePlayback()
    }

    fun setForeground(active: Boolean, swiping: Boolean = false) {
        if (closed) return
        if (foreground && !active) {
            playingBeforeBackground = video?.state?.value?.let { it.playing || it.playWhenReady } == true
            resumeAfterSwipe = swiping && playingBeforeBackground
        }
        foreground = active
        video?.setForeground(active)
        animated?.setForeground(active)
        if (active) {
            val resume = resumeAfterRecreation || resumeAfterSwipe
            resumeAfterRecreation = false
            resumeAfterSwipe = false
            playingBeforeBackground = false
            if (resume) {
                autoplayDue = false
                if (video?.state?.value?.let { !it.playing && !it.ended && !it.failed } == true) video?.togglePlayback()
            } else autoplayIfDue()
        }
    }

    fun hostStopped(changingConfigurations: Boolean) {
        if (closed) return
        resumeAfterRecreation = changingConfigurations && playingBeforeBackground
        if (!changingConfigurations) playingBeforeBackground = false
    }

    fun pause() {
        if (closed) return
        playingBeforeBackground = false
        resumeAfterRecreation = false
        resumeAfterSwipe = false
        autoplayDue = false
        video?.pause()
        animated?.pause()
    }

    fun close() {
        if (closed) return
        closed = true
        video?.close()
        animated?.close()
    }

    fun trimMemory() {
        if (closed) return
        video?.trimMemory()
        animated?.trimMemory()
    }
}
