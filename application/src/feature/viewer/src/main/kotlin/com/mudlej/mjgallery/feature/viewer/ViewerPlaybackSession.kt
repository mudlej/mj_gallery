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

    fun select(source: MediaTile?) {
        if (closed) return
        val videoSource = source?.takeIf { it.key.kind == MediaKind.VIDEO }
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
        foreground = active
        video?.setForeground(active)
        animated?.setForeground(active)
    }

    fun pause() {
        if (closed) return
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
