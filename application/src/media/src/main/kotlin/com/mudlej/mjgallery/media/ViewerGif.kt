package com.mudlej.mjgallery.media

import android.content.Context
import android.os.SystemClock
import android.view.Choreographer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.ZoomableContentLocation
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable

data class ViewerGifState(
    val key: MediaKey? = null,
    val animated: Boolean? = null,
    val playing: Boolean = false,
    val ended: Boolean = false,
    val positionMs: Long = 0,
    val durationMs: Long = 0,
    val frameReady: Boolean = false,
    val frameVersion: Long = 0,
    val failure: GifFailure? = null,
    val completedLoops: Long = 0,
    val awaitingPlay: Boolean = false,
)

internal class AnimationPlayIntent {
    var autoplay = true
    var wanted = true
        private set
    var awaiting = false
        private set

    fun selected() {
        wanted = autoplay
        awaiting = !autoplay
    }

    fun set(playing: Boolean) {
        wanted = playing
        if (playing) awaiting = false
    }
}

fun MediaTile.isGif(): Boolean = key.kind == com.mudlej.mjgallery.domain.media.MediaKind.IMAGE &&
    mimeType.equals("image/gif", ignoreCase = true)

fun MediaTile.isWebp(): Boolean = key.kind == com.mudlej.mjgallery.domain.media.MediaKind.IMAGE &&
    mimeType.equals("image/webp", ignoreCase = true)

fun MediaTile.mayAnimate(): Boolean = isGif() || isWebp()

@Singleton
internal class ViewerGifFactory @Inject constructor(@ApplicationContext private val context: Context) : AnimatedMediaEngineFactory {
    private val decoderDispatcher = Dispatchers.IO.limitedParallelism(1)
    override fun create(): AnimatedMediaEngine = ViewerGif(context, decoderDispatcher)
}

internal class ViewerGif(
    private val context: Context,
    private val decoderDispatcher: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
) : AnimatedMediaEngine {
    private val ownerJob = SupervisorJob()
    private val scope = CoroutineScope(ownerJob + Dispatchers.Main.immediate)
    private val mutableState = MutableStateFlow(ViewerGifState())
    override val state = mutableState.asStateFlow()
    private var selected: MediaTile? = null
    private var viewport = 0 to 0
    private var prepared: ViewerAnimationFrames? = null
    private var prepareJob: Job? = null
    private var playbackJob: Job? = null
    private var seekJob: Job? = null
    private val callbacks = MediaCallbackFence()
    private var foreground = false
    private val intent = AnimationPlayIntent()
    private var doubleTapZoom = DOUBLE_TAP_ZOOM
    private var doubleTapSteps = true
    private var completedPlays = 0L
    private var closed = false

    override fun select(source: MediaTile?) {
        if (closed || sameSource(selected, source)) return
        callbacks.advance()
        stopJobs()
        val old = prepared
        prepared = null
        old?.let { scope.launch(decoderDispatcher) { it.close() } }
        selected = source
        viewport = 0 to 0
        intent.selected()
        completedPlays = 0
        mutableState.value = ViewerGifState(key = source?.key, awaitingPlay = intent.awaiting)
    }

    override fun setAutoplay(enabled: Boolean) { intent.autoplay = enabled }

    override fun setDoubleTapZoom(scale: Float, steps: Boolean) {
        doubleTapZoom = scale
        doubleTapSteps = steps
    }

    override fun setViewport(width: Int, height: Int) {
        if (closed || width <= 0 || height <= 0 || selected == null) return
        if (viewport == (width to height) && prepareJob?.isActive == true) return
        val previous = prepared
        viewport = width to height
        if (previous != null && previous.fits(width, height)) {
            if (prepareJob?.isActive == true) { callbacks.advance(); prepareJob?.cancel() }
            resumeIfEligible()
            return
        }
        val previousPreparation = prepareJob
        callbacks.advance()
        stopJobs()
        mutableState.value = state.value.copy(playing = false)
        val source = checkNotNull(selected)
        val request = callbacks.generation
        val position = state.value.positionMs
        prepareJob = scope.launch {
            var produced: ViewerAnimationFrames? = null
            var accepted = false
            try {
                withContext(NonCancellable) { previousPreparation?.join() }
                val outcome = withContext(decoderDispatcher) {
                    prepare(source, width, height, position, previous?.allocationBytes ?: 0)
                        .also { produced = (it as? PrepareOutcome.Ready)?.value }
                }
                prepareJob = null
                if (!callbacks.accepts(request) || !sameSource(selected, source)) return@launch
                when (outcome) {
                    is PrepareOutcome.Failed -> mutableState.value = state.value.copy(
                        animated = true, failure = outcome.reason,
                    )
                    PrepareOutcome.Static -> mutableState.value = state.value.copy(animated = false)
                    is PrepareOutcome.Ready -> {
                        prepared = outcome.value
                        accepted = true
                        previous?.let { scope.launch(decoderDispatcher) { it.close() } }
                        val duration = outcome.value.timeline.durationMs
                        mutableState.value = state.value.copy(
                            animated = true,
                            durationMs = duration,
                            positionMs = state.value.positionMs.coerceIn(0, duration),
                            frameReady = true,
                            failure = null,
                            frameVersion = state.value.frameVersion + 1,
                        )
                        resumeIfEligible()
                    }
                }
            } finally {
                if (prepareJob === currentCoroutineContext().job) prepareJob = null
                if (!accepted) produced?.let { withContext(NonCancellable + decoderDispatcher) { it.close() } }
            }
        }
    }

    override fun setForeground(active: Boolean) {
        if (closed || foreground == active) return
        foreground = active
        if (active) {
            setViewport(viewport.first, viewport.second)
            resumeIfEligible()
        } else {
            prepareJob?.cancel()
            suspendPlayback()
        }
    }

    override fun togglePlayback() {
        if (closed || prepared == null) return
        if (state.value.ended) {
            completedPlays = 0
            intend(true)
            seek(0)
        } else if (intent.wanted) {
            intend(false)
            suspendPlayback()
        } else {
            intend(true)
            resumeIfEligible()
        }
    }

    override fun seek(positionMs: Long) {
        if (prepareJob?.isActive == true) {
            val duration = state.value.durationMs
            val target = if (duration > 0) positionMs.coerceIn(0, duration) else positionMs.coerceAtLeast(0)
            mutableState.value = state.value.copy(positionMs = target, ended = false)
            prepareJob?.cancel()
            setViewport(viewport.first, viewport.second)
            return
        }
        val session = prepared ?: return
        playbackJob?.cancel()
        playbackJob = null
        seekJob?.cancel()
        val request = callbacks.generation
        val target = positionMs.coerceIn(0, session.timeline.durationMs)
        mutableState.value = state.value.copy(playing = false, ended = false, positionMs = target)
        seekJob = scope.launch {
            try {
                val frame = session.timeline.frameAt(target)
                withContext(decoderDispatcher) { session.seek(frame) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                failAnimation(session, GifFailure.TOO_LARGE)
                return@launch
            } catch (_: IOException) {
                failAnimation(session, GifFailure.UNSUPPORTED)
                return@launch
            } catch (_: RuntimeException) {
                failAnimation(session, GifFailure.UNSUPPORTED)
                return@launch
            }
            if (!callbacks.accepts(request) || prepared !== session) return@launch
            mutableState.value = state.value.copy(
                frameReady = true,
                frameVersion = state.value.frameVersion + 1,
            )
            seekJob = null
            resumeIfEligible()
        }
    }

    override fun pause() {
        intend(false)
        suspendPlayback()
    }

    override fun setPlaying(playing: Boolean) {
        if (closed || intent.wanted == playing) return
        intend(playing)
        if (playing) resumeIfEligible() else suspendPlayback()
    }

    private fun intend(playing: Boolean) {
        intent.set(playing)
        if (state.value.awaitingPlay != intent.awaiting) mutableState.value = state.value.copy(awaitingPlay = intent.awaiting)
    }

    override fun close(): Job {
        if (closed) return ownerJob
        closed = true
        callbacks.close()
        stopJobs()
        val old = prepared
        prepared = null
        scope.launch(decoderDispatcher) { old?.close() }
        ownerJob.complete()
        return ownerJob
    }

    override fun trimMemory() {
        if (closed || foreground) return
        callbacks.advance()
        stopJobs()
        val old = prepared
        prepared = null
        old?.let { scope.launch(decoderDispatcher) { it.close() } }
        mutableState.value = state.value.copy(playing = false, frameReady = false)
    }

    @Composable
    override fun Frame(
        source: MediaTile,
        width: Int,
        height: Int,
        onClickLabel: String,
        description: String,
        modifier: Modifier,
        onClick: () -> Unit,
    ) {
        val frame by state.collectAsStateWithLifecycle()
        val version = frame.frameVersion
        LaunchedEffect(source.key, source.generationModified, source.size, frame.key, width, height) {
            setViewport(width, height)
        }
        val zoom = rememberZoomableState(zoomSpec = ZoomSpec(maxZoomFactor = MAXIMUM_ZOOM), autoApplyTransformations = false)
        var box by remember { mutableStateOf(IntSize.Zero) }
        LaunchedEffect(zoom, source.width, source.height) {
            if (source.width > 0 && source.height > 0) {
                zoom.setContentLocation(ZoomableContentLocation.scaledToFitAndCenterAligned(
                    androidx.compose.ui.geometry.Size(source.width.toFloat(), source.height.toFloat())))
            }
        }
        val scope = rememberCoroutineScope()
        rememberViewerZoomControl(zoom, scope)
        val labels = zoomActionLabels()
        val transformation = zoom.contentTransformation
        val level = stringResource(R.string.media_zoom_level, transformation.scaleMetadata.userZoom)
        val actions = zoomAccessibilityActions(zoom, scope, box, labels)
        val semantics = Modifier.clearAndSetSemantics {
            contentDescription = description
            role = Role.Image
            stateDescription = level
            onClick(onClickLabel) { onClick(); true }
            customActions = actions
        }
        Box(modifier.then(semantics)) {
            CompositionLocalProvider(LocalHapticFeedback provides NoGifZoomHaptics) {
                Canvas(Modifier.fillMaxSize()) {
                    version
                    val transformation = zoom.contentTransformation
                    if (transformation.isSpecified) {
                        val pivot = androidx.compose.ui.geometry.Offset(
                            size.width * transformation.transformOrigin.pivotFractionX,
                            size.height * transformation.transformOrigin.pivotFractionY,
                        )
                        withTransform({
                            translate(transformation.offset.x, transformation.offset.y)
                            scale(transformation.scale.scaleX, transformation.scale.scaleY, pivot)
                        }) { this@ViewerGif.draw(this) }
                    } else {
                        this@ViewerGif.draw(this)
                    }
                }
                Box(Modifier.fillMaxSize().onSizeChanged { box = it }.zoomable(
                    state = zoom,
                    onClick = { onClick() },
                    onDoubleClick = steppedDoubleTapZoom({ doubleTapZoom }, { doubleTapSteps }) { box },
                ))
            }
        }
    }

    @Composable
    override fun Plain(source: MediaTile, width: Int, height: Int, modifier: Modifier) {
        val frame by state.collectAsStateWithLifecycle()
        val version = frame.frameVersion
        LaunchedEffect(source.key, source.generationModified, source.size, frame.key, width, height) {
            setViewport(width, height)
        }
        Canvas(modifier) {
            version
            this@ViewerGif.draw(this)
        }
    }

    private fun resumeIfEligible() {
        val session = prepared ?: return
        if (!foreground || !intent.wanted || state.value.ended || state.value.failure != null ||
            prepareJob?.isActive == true || playbackJob != null || seekJob != null) return
        playbackJob = scope.launch {
            try {
                mutableState.value = state.value.copy(playing = true)
                var cycleStarted = SystemClock.elapsedRealtime() - state.value.positionMs
                while (true) {
                    val elapsed = (SystemClock.elapsedRealtime() - cycleStarted).coerceAtLeast(0)
                    if (elapsed >= session.timeline.durationMs) {
                        val plays = elapsed / session.timeline.durationMs
                        val allowed = session.timeline.totalPlays
                        if (allowed != null && completedPlays + plays >= allowed) {
                            val finalFrame = session.timeline.durationsMs.lastIndex
                            withContext(decoderDispatcher) { session.decode(finalFrame) }
                            mutableState.value = state.value.copy(
                                playing = false,
                                ended = true,
                                positionMs = session.timeline.durationMs,
                                frameVersion = state.value.frameVersion + 1,
                                completedLoops = state.value.completedLoops + plays,
                            )
                            playbackJob = null
                            return@launch
                        }
                        completedPlays += plays
                        cycleStarted += plays * session.timeline.durationMs
                        mutableState.value = state.value.copy(completedLoops = state.value.completedLoops + plays)
                    }
                    val position = (SystemClock.elapsedRealtime() - cycleStarted)
                        .coerceIn(0, session.timeline.durationMs)
                    val frame = session.timeline.frameAt(position)
                    val changed = frame != session.currentFrame
                    if (changed) withContext(decoderDispatcher) { session.decode(frame) }
                    mutableState.value = state.value.copy(
                        playing = true,
                        positionMs = position,
                        frameVersion = state.value.frameVersion + if (changed) 1 else 0,
                    )
                    val wait = (session.timeline.frameEndMs(frame) - (SystemClock.elapsedRealtime() - cycleStarted))
                        .coerceIn(0, 100)
                    delay(wait)
                    suspendCancellableCoroutine { continuation ->
                        val choreographer = Choreographer.getInstance()
                        val callback = Choreographer.FrameCallback { continuation.resume(Unit) }
                        choreographer.postFrameCallback(callback)
                        continuation.invokeOnCancellation { choreographer.removeFrameCallback(callback) }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OutOfMemoryError) {
                failAnimation(session, GifFailure.TOO_LARGE)
            } catch (_: IOException) {
                failAnimation(session, GifFailure.UNSUPPORTED)
            } catch (_: RuntimeException) {
                failAnimation(session, GifFailure.UNSUPPORTED)
            }
        }
    }

    private fun failAnimation(session: ViewerAnimationFrames, reason: GifFailure) {
        if (prepared !== session) return
        playbackJob?.cancel()
        playbackJob = null
        seekJob?.cancel()
        seekJob = null
        mutableState.value = state.value.copy(playing = false, animated = true, failure = reason)
    }

    private fun suspendPlayback() {
        playbackJob?.cancel()
        playbackJob = null
        mutableState.value = state.value.copy(playing = false)
    }

    private fun stopJobs() {
        prepareJob?.cancel()
        playbackJob?.cancel(); playbackJob = null
        seekJob?.cancel(); seekJob = null
    }

    private fun prepare(source: MediaTile, width: Int, height: Int, position: Long, reservedBytes: Long): PrepareOutcome =
        if (source.isGif()) prepareGif(context, source, width, height, position, reservedBytes)
        else prepareWebp(context, source, position, reservedBytes)

    private fun draw(scope: DrawScope) {
        prepared?.draw(scope)
    }

    private companion object {
        fun sameSource(left: MediaTile?, right: MediaTile?): Boolean = left?.key == right?.key &&
            left?.generationModified == right?.generationModified && left?.size == right?.size
    }
}

private object NoGifZoomHaptics : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}
