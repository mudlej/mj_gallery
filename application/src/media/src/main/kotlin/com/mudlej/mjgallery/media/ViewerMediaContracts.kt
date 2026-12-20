package com.mudlej.mjgallery.media

import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Job

interface PreviewLoader {
    @MainThread fun offerOpening(frame: ViewerFrame): String
    @MainThread fun takeOpening(id: String?, source: MediaTile): ViewerFrame?
    @MainThread fun discardOpening(id: String?)
    fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame?
    suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame>

    @Composable
    fun Fit(frame: ViewerFrame, modifier: Modifier = Modifier)
}

interface StillZoomRenderer {
    @Composable
    fun Still(
        frame: ViewerFrame,
        modifier: Modifier = Modifier,
        onClickLabel: String,
        description: String = frame.source.displayName,
        doubleTapZoom: Float = DOUBLE_TAP_ZOOM,
        doubleTapSteps: Boolean = true,
        onFitted: (Boolean) -> Unit = {},
        onClick: () -> Unit,
    )
}

interface StoryZoomRenderer {
    @Composable
    fun StoryStill(frame: ViewerFrame, modifier: Modifier = Modifier, onZoomed: (Boolean) -> Unit)
}

fun interface VideoSessionEngineFactory {
    fun create(): VideoSessionEngine
}

interface VideoSessionEngine {
    val state: StateFlow<ViewerVideoState>
    fun select(source: MediaTile?)
    fun setForeground(active: Boolean)
    fun togglePlayback()
    fun toggleMute()
    fun setMuted(muted: Boolean) {
        if (muted != state.value.muted) toggleMute()
    }
    fun setResumePolicy(policy: VideoResumePolicy)
    fun seek(position: Long)
    fun sample()
    fun pause()
    fun close()
    fun trimMemory()

    @Composable
    fun Surface(modifier: Modifier, shutter: @Composable () -> Unit)
}

fun interface AnimatedMediaEngineFactory {
    fun create(): AnimatedMediaEngine
}

interface AnimatedMediaEngine {
    val state: StateFlow<ViewerGifState>
    fun select(source: MediaTile?)
    fun setViewport(width: Int, height: Int)
    fun setForeground(active: Boolean)
    fun togglePlayback()
    fun seek(positionMs: Long)
    fun pause()
    fun setPlaying(playing: Boolean) {
        if (playing != state.value.playing) togglePlayback()
    }
    fun setAutoplay(enabled: Boolean) = Unit
    fun setDoubleTapZoom(scale: Float, steps: Boolean = true) = Unit
    fun close(): Job
    fun trimMemory()

    @Composable
    fun Frame(
        source: MediaTile,
        width: Int,
        height: Int,
        onClickLabel: String,
        description: String,
        modifier: Modifier = Modifier,
        onClick: () -> Unit,
    )

    @Composable
    fun Plain(source: MediaTile, width: Int, height: Int, modifier: Modifier) =
        Frame(source, width, height, "", "", modifier) {}
}
