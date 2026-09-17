package com.mudlej.mjgallery.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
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
)

fun MediaTile.isGif(): Boolean = key.kind == com.mudlej.mjgallery.domain.media.MediaKind.IMAGE &&
    mimeType.equals("image/gif", ignoreCase = true)

@Singleton
internal class ViewerGifFactory @Inject constructor(@ApplicationContext private val context: Context) : AnimatedMediaEngineFactory {
    override fun create(): AnimatedMediaEngine = ViewerGif(context)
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
        if (prepared != null || prepareJob != null) return
        viewport = width to height
        val source = checkNotNull(selected)
        val request = callbacks.generation
        prepareJob = scope.launch {
            var produced: Prepared? = null
            var accepted = false
            try {
                val outcome = withContext(decoderDispatcher) {
                    prepare(source, width, height).also { produced = (it as? PrepareOutcome.Ready)?.value }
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
                        mutableState.value = state.value.copy(
                            animated = true,
                            durationMs = outcome.value.timeline.durationMs,
                            frameReady = true,
                            frameVersion = state.value.frameVersion + 1,
                        )
                        resumeIfEligible()
                    }
                }
            } finally {
                if (!accepted) produced?.let { withContext(NonCancellable + decoderDispatcher) { it.close() } }
            }
        }
    }

    override fun setForeground(active: Boolean) {
        if (closed || foreground == active) return
        foreground = active
        if (active) resumeIfEligible() else suspendPlayback()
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

    override fun close() {
        if (closed) return
        closed = true
        callbacks.close()
        stopJobs()
        val old = prepared
        prepared = null
        scope.launch(decoderDispatcher) {
            old?.close()
            ownerJob.cancel()
        }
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
        frame.frameVersion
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
                        DoubleClickToZoomListener.cycle(maxZoomFactor = state.zoomSpec.maximum.factor / 2f)
                            .onDoubleClick(state, centroid)
                    },
                ))
            }
        }
    }

    private fun resumeIfEligible() {
        val session = prepared ?: return
        if (!foreground || !playIntent || state.value.ended || playbackJob != null || seekJob != null) return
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
                        )
                        playbackJob = null
                        return@launch
                    }
                    completedPlays += plays
                    cycleStarted += plays * session.timeline.durationMs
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
                val wait = (session.timeline.frameEndMs(frame) - position).coerceIn(1, 100)
                delay(wait)
            }
        }
    }

    private fun suspendPlayback() {
        playbackJob?.cancel()
        playbackJob = null
        mutableState.value = state.value.copy(playing = false)
    }

    private fun stopJobs() {
        prepareJob?.cancel(); prepareJob = null
        playbackJob?.cancel(); playbackJob = null
        seekJob?.cancel(); seekJob = null
    }

    private suspend fun prepare(source: MediaTile, width: Int, height: Int): PrepareOutcome {
        val timeline = context.contentResolver.openInputStream(source.viewerUri())?.use { GifTimeline.read(it) }
            ?: return PrepareOutcome.Failed(GifFailure.UNAVAILABLE)
        val parsed = timeline.getOrNull() ?: return PrepareOutcome.Failed(timeline.leftOrNull()!!)
        if (!parsed.animated) return PrepareOutcome.Static
        val sample = max(1, max(ceil(parsed.width.toDouble() / width).toInt(), ceil(parsed.height.toDouble() / height).toInt()))
            .coerceAtMost(Character.MAX_VALUE.code)
        val outputWidth = max(1, parsed.width / sample)
        val outputHeight = max(1, parsed.height / sample)
        val displayBytes = outputWidth.toLong() * outputHeight * 4L * 3L
        if (displayBytes > MAX_GIF_ALLOCATION_BYTES) return PrepareOutcome.Failed(GifFailure.TOO_LARGE)
        var decoder: GifDecoder? = null
        return try {
            val options = GifOptions().apply { setInSampleSize(sample) }
            decoder = GifDecoder(InputSource.UriSource(context.contentResolver, source.viewerUri()), options)
            val decode = Bitmap.createBitmap(decoder.width, decoder.height, Bitmap.Config.ARGB_8888)
            val displays = Array(2) { Bitmap.createBitmap(decoder.width, decoder.height, Bitmap.Config.ARGB_8888) }
            val nativeBytes = decoder.allocationByteCount + decode.allocationByteCount.toLong() +
                displays.sumOf { it.allocationByteCount.toLong() }
            if (nativeBytes > MAX_GIF_ALLOCATION_BYTES) {
                decode.recycle(); displays.forEach(Bitmap::recycle); decoder.recycle()
                PrepareOutcome.Failed(GifFailure.TOO_LARGE)
            } else {
                val value = Prepared(parsed, decoder, decode, displays)
                decoder = null
                value.decode(parsed.frameAt(0))
                PrepareOutcome.Ready(value)
            }
        } catch (_: IOException) {
            decoder?.recycle()
            PrepareOutcome.Failed(GifFailure.UNAVAILABLE)
        } catch (_: IllegalArgumentException) {
            decoder?.recycle()
            PrepareOutcome.Failed(GifFailure.UNSUPPORTED)
        }
    }

    private fun draw(scope: DrawScope) {
        prepared?.draw(scope)
    }

    private class Prepared(
        val timeline: GifTimeline,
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
            synchronized(lock) {
                if (closed) return
                val next = 1 - displayIndex
                Canvas(displayBuffers[next]).apply {
                    drawColor(Color.TRANSPARENT, android.graphics.PorterDuff.Mode.CLEAR)
                    drawBitmap(decodeBuffer, 0f, 0f, paint)
                }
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
            scope.drawImage(bitmap.asImageBitmap(), dstOffset = IntOffset(left, top),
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
        fun sameSource(left: MediaTile?, right: MediaTile?): Boolean = left?.key == right?.key &&
            left?.generationModified == right?.generationModified && left?.size == right?.size
    }
}

private object NoGifZoomHaptics : HapticFeedback {
    override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) = Unit
}
