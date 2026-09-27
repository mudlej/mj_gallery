package com.mudlej.mjgallery.feature.viewer

import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.AnimatedMediaEngine
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import com.mudlej.mjgallery.media.VideoSessionEngine
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
import com.mudlej.mjgallery.media.isGif

internal class ViewerPlaybackSession(
    private val videoFactory: VideoSessionEngineFactory,
    private val animatedFactory: AnimatedMediaEngineFactory,
) {
    var video: VideoSessionEngine? = null
        private set
    var animated: AnimatedMediaEngine? = null
        private set
    private var foreground = false
    private var closed = false
    private var playingBeforeBackground = false
    private var resumeAfterRecreation = false

    fun select(source: MediaTile?) {
        if (closed) return
        val videoSource = source?.takeIf { it.key.kind == MediaKind.VIDEO }
        if (videoSource == null) {
            playingBeforeBackground = false
            resumeAfterRecreation = false
        }
        val animatedSource = source?.takeIf { it.isGif() }
        if (videoSource != null && video == null) {
            video = videoFactory.create().also { it.setForeground(foreground) }
        }
        if (animatedSource != null && animated == null) {
            animated = animatedFactory.create().also { it.setForeground(foreground) }
        }
        video?.select(videoSource)
        animated?.select(animatedSource)
    }

    fun setForeground(active: Boolean) {
        if (closed) return
        if (foreground && !active) playingBeforeBackground = video?.state?.value?.let { it.playing || it.playWhenReady } == true
        foreground = active
        video?.setForeground(active)
        animated?.setForeground(active)
        if (active) {
            val resume = resumeAfterRecreation
            resumeAfterRecreation = false
            playingBeforeBackground = false
            if (resume && video?.state?.value?.let { !it.playing && !it.ended && !it.failed } == true) video?.togglePlayback()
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
