package com.mudlej.mjgallery.media

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import android.os.ParcelFileDescriptor
import android.view.Choreographer
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.Closeable
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.ceil
import kotlin.math.max
import kotlin.coroutines.resume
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
import me.saket.telephoto.zoomable.DoubleClickToZoomListener
import me.saket.telephoto.zoomable.ZoomSpec
import me.saket.telephoto.zoomable.rememberZoomableState
import me.saket.telephoto.zoomable.zoomable
import pl.droidsonroids.gif.GifDecoder
import pl.droidsonroids.gif.GifOptions
import pl.droidsonroids.gif.InputSource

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
)

fun MediaTile.isGif(): Boolean = key.kind == com.mudlej.mjgallery.domain.media.MediaKind.IMAGE &&
    mimeType.equals("image/gif", ignoreCase = true)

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
    private var prepared: Prepared? = null
    private var prepareJob: Job? = null
    private var playbackJob: Job? = null
    private var seekJob: Job? = null
    private val callbacks = MediaCallbackFence()
    private var foreground = false
    private var playIntent = true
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
        playIntent = true
        completedPlays = 0
        mutableState.value = ViewerGifState(key = source?.key)
    }

    override fun setViewport(width: Int, height: Int) {
        if (closed || width <= 0 || height <= 0 || selected == null) return
        if (viewport == (width to height) && prepareJob?.isActive == true) return
        val previous = prepared
        viewport = width to height
        if (previous != null && sampleSize(previous.timeline, width, height) == previous.sample) {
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
            var produced: Prepared? = null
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
                        mutableState.value = state.value.copy(
                            animated = true,
                            durationMs = outcome.value.timeline.durationMs,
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
            playIntent = true
            seek(0)
        } else if (playIntent) {
            playIntent = false
            suspendPlayback()
        } else {
            playIntent = true
            resumeIfEligible()
        }
    }

    override fun seek(positionMs: Long) {
        if (prepareJob?.isActive == true) {
            mutableState.value = state.value.copy(positionMs = positionMs.coerceIn(0, state.value.durationMs), ended = false)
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
            val frame = session.timeline.frameAt(target)
            withContext(decoderDispatcher) { session.seek(frame) }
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
        playIntent = false
        suspendPlayback()
    }

    override fun setPlaying(playing: Boolean) {
        if (closed || playIntent == playing) return
        playIntent = playing
        if (playing) resumeIfEligible() else suspendPlayback()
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
        val zoom = rememberZoomableState(zoomSpec = ZoomSpec(maxZoomFactor = 8f), autoApplyTransformations = false)
        val scope = rememberCoroutineScope()
        val zoomIn = stringResource(R.string.media_zoom_in)
        val zoomOut = stringResource(R.string.media_zoom_out)
        val reset = stringResource(R.string.media_zoom_reset)
        val level = stringResource(R.string.media_zoom_level, zoom.contentTransformation.scaleMetadata.userZoom)
        val semantics = Modifier.clearAndSetSemantics {
            contentDescription = description
            role = Role.Image
            stateDescription = level
            onClick(onClickLabel) { onClick(); true }
            customActions = listOf(
                CustomAccessibilityAction(zoomIn) { scope.launch { zoom.zoomBy(2f) }; true },
                CustomAccessibilityAction(zoomOut) { scope.launch { zoom.zoomBy(0.5f) }; true },
                CustomAccessibilityAction(reset) { scope.launch { zoom.resetZoom() }; true },
            )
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
                Box(Modifier.fillMaxSize().zoomable(
                    state = zoom,
                    onClick = { onClick() },
                    onDoubleClick = DoubleClickToZoomListener { state, centroid ->
                        DoubleClickToZoomListener.cycle(maxZoomFactor = DOUBLE_TAP_ZOOM)
                            .onDoubleClick(state, centroid)
                    },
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
        if (!foreground || !playIntent || state.value.ended || state.value.failure != null ||
            prepareJob?.isActive == true || playbackJob != null || seekJob != null) return
        playbackJob = scope.launch {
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
        }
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

    private fun prepare(source: MediaTile, width: Int, height: Int, position: Long, reservedBytes: Long): PrepareOutcome {
        var decoder: GifDecoder? = null
        val buffers = ArrayList<Bitmap>(3)
        var accepted = false
        return try {
            val asset = context.contentResolver.openAssetFileDescriptor(source.viewerUri(), "r")
                ?: return PrepareOutcome.Failed(GifFailure.UNAVAILABLE)
            val outcome = asset.use {
                asset.createInputStream().use { input ->
                    val timeline = GifTimeline.read(input)
                    val parsed = timeline.getOrNull() ?: return PrepareOutcome.Failed(timeline.leftOrNull()!!)
                    if (!parsed.animated) return PrepareOutcome.Static
                    val sample = sampleSize(parsed, width, height)
                    val pixels = max(1, parsed.width / sample).toLong() * max(1, parsed.height / sample)
                    if (reservedBytes + pixels * 16 + parsed.maxFramePixels > MAX_GIF_ALLOCATION_BYTES)
                        return PrepareOutcome.Failed(GifFailure.TOO_LARGE)
                    AssetFileDescriptor(ParcelFileDescriptor.dup(asset.fileDescriptor), asset.startOffset,
                        asset.declaredLength).use { nativeSource ->
                        decoder = GifDecoder(InputSource.AssetFileDescriptorSource(nativeSource),
                            GifOptions().apply { setInSampleSize(sample) })
                    }
                    val opened = checkNotNull(decoder)
                    if (opened.numberOfFrames != parsed.durationsMs.size ||
                        opened.width != max(1, parsed.width / sample) || opened.height != max(1, parsed.height / sample))
                        return PrepareOutcome.Failed(GifFailure.UNSUPPORTED)
                    val allocation = maxOf(opened.allocationByteCount, parsed.maxFramePixels + pixels * 4) + pixels * 12
                    if (reservedBytes + allocation > MAX_GIF_ALLOCATION_BYTES)
                        return PrepareOutcome.Failed(GifFailure.TOO_LARGE)
                    repeat(3) { buffers += Bitmap.createBitmap(opened.width, opened.height, Bitmap.Config.ARGB_8888) }
                    val value = Prepared(parsed, sample, allocation, opened, buffers[0], arrayOf(buffers[1], buffers[2]))
                    value.seek(parsed.frameAt(position))
                    PrepareOutcome.Ready(value)
                }
            }
            accepted = outcome is PrepareOutcome.Ready
            outcome
        } catch (_: IOException) {
            PrepareOutcome.Failed(GifFailure.UNAVAILABLE)
        } catch (_: SecurityException) {
            PrepareOutcome.Failed(GifFailure.UNAVAILABLE)
        } finally {
            if (!accepted) {
                decoder?.recycle()
                buffers.forEach(Bitmap::recycle)
            }
        }
    }

    private fun draw(scope: DrawScope) {
        prepared?.draw(scope)
    }

    private class Prepared(
        val timeline: GifTimeline,
        val sample: Int,
        val allocationBytes: Long,
        private val decoder: GifDecoder,
        private val decodeBuffer: Bitmap,
        private val displayBuffers: Array<Bitmap>,
    ) : Closeable {
        private val lock = Any()
        private var displayIndex = 0
        var currentFrame = -1
            private set
        private var closed = false
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        private val canvases = displayBuffers.map(::Canvas)
        private val images = displayBuffers.map(Bitmap::asImageBitmap)

        fun decode(frame: Int) {
            if (closed || frame == currentFrame) return
            decoder.seekToFrame(frame, decodeBuffer)
            publish(frame)
        }

        fun seek(frame: Int) {
            if (closed) return
            decoder.seekToFrame(0, decodeBuffer)
            if (frame > 0) decoder.seekToFrame(frame, decodeBuffer)
            publish(frame)
        }

        private fun publish(frame: Int) {
            val next = 1 - displayIndex
            canvases[next].apply {
                drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
                drawBitmap(decodeBuffer, 0f, 0f, paint)
            }
            synchronized(lock) {
                if (closed) return
                displayIndex = next
                currentFrame = frame
            }
        }

        fun draw(scope: DrawScope) = synchronized(lock) {
            val width = scope.size.width.toInt()
            val height = scope.size.height.toInt()
            if (closed || width <= 0 || height <= 0) return@synchronized
            val bitmap = displayBuffers[displayIndex]
            val scale = minOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
            val drawWidth = (bitmap.width * scale).toInt()
            val drawHeight = (bitmap.height * scale).toInt()
            val left = (width - drawWidth) / 2
            val top = (height - drawHeight) / 2
            scope.drawImage(images[displayIndex], dstOffset = IntOffset(left, top),
                dstSize = IntSize(drawWidth, drawHeight), filterQuality = FilterQuality.Medium)
        }

        override fun close() = synchronized(lock) {
            if (closed) return@synchronized
            closed = true
            decoder.recycle()
            decodeBuffer.recycle()
            displayBuffers.forEach(Bitmap::recycle)
        }
    }

    private sealed interface PrepareOutcome {
        data object Static : PrepareOutcome
        data class Ready(val value: Prepared) : PrepareOutcome
        data class Failed(val reason: GifFailure) : PrepareOutcome
    }

    private companion object {
        const val MAX_GIF_ALLOCATION_BYTES = 64L * 1024 * 1024
        fun sampleSize(timeline: GifTimeline, width: Int, height: Int): Int = max(1,
            max(ceil(timeline.width.toDouble() / width).toInt(), ceil(timeline.height.toDouble() / height).toInt()))
            .coerceAtMost(Character.MAX_VALUE.code)
        fun sameSource(left: MediaTile?, right: MediaTile?): Boolean = left?.key == right?.key &&
            left?.generationModified == right?.generationModified && left?.size == right?.size
    }
}

private object NoGifZoomHaptics : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}
