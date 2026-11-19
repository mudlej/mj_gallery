package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import android.graphics.Rect as AndroidRect
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.media.edit.VideoEdit
import com.mudlej.mjgallery.media.edit.VideoPlayback
import com.mudlej.mjgallery.media.edit.VideoSource
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlinx.coroutines.delay

@Composable
internal fun VideoTrimPanel(source: VideoSource, trim: VideoEdit, playback: VideoPlayback, thumbnails: List<Bitmap>?,
    model: VideoEditorViewModel) {
    val times = rememberTrimTimeFormat()
    val duration = source.durationMs
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val label = stringResource(if (playback.playing) R.string.editor_pause else R.string.editor_play)
                IconButton(onClick = model::togglePlay, modifier = Modifier.testTag("editor-trim-play")) {
                    Icon(if (playback.playing) Icons.Default.Pause else Icons.Default.PlayArrow, label)
                }
                Text(ltrIsolated(stringResource(R.string.editor_position_value, ltrIsolated(times.format(playback.positionMs)),
                    ltrIsolated(times.format(duration)))), Modifier.testTag("editor-trim-position"), style = timeStyle())
            }
            TrimBlock(
                title = stringResource(R.string.editor_trim_start), value = trim.trimStartMs, duration = duration, times = times,
                tag = "editor-trim-start", onChange = model::setStart, onStep = model::stepStart, onDone = model::commitTrim,
                onPlayhead = model::startAtPlayhead, backLabel = stringResource(R.string.editor_start_back_frame),
                forwardLabel = stringResource(R.string.editor_start_forward_frame),
                playheadLabel = stringResource(R.string.editor_start_at_position),
            )
            TrimBlock(
                title = stringResource(R.string.editor_trim_end), value = trim.trimEndMs, duration = duration, times = times,
                tag = "editor-trim-end", onChange = model::setEnd, onStep = model::stepEnd, onDone = model::commitTrim,
                onPlayhead = model::endAtPlayhead, backLabel = stringResource(R.string.editor_end_back_frame),
                forwardLabel = stringResource(R.string.editor_end_forward_frame),
                playheadLabel = stringResource(R.string.editor_end_at_position),
            )
            Text(ltrIsolated(stringResource(R.string.editor_trim_length, ltrIsolated(times.format(trim.lengthMs)))),
                Modifier.testTag("editor-trim-length"), style = timeStyle())
            TrimTimeline(source, trim, playback.positionMs, thumbnails, times, model)
        }
    }
}

@Composable
private fun timeStyle() = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum", textDirection = TextDirection.Ltr)

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun TrimBlock(
    title: String, value: Long, duration: Long, times: TrimTimeFormat, tag: String,
    onChange: (Long) -> Unit, onStep: (Int) -> Unit, onDone: () -> Unit, onPlayhead: () -> Unit,
    backLabel: String, forwardLabel: String, playheadLabel: String,
) {
    val time = ltrIsolated(times.format(value))
    Column(Modifier.fillMaxWidth().testTag(tag)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Text(time, Modifier.testTag("$tag-value"), style = timeStyle())
        }
        Slider(
            value = value.toFloat(),
            onValueChange = { onChange(it.roundToLong()) },
            onValueChangeFinished = onDone,
            valueRange = 0f..duration.toFloat(),
            modifier = Modifier.fillMaxWidth().testTag("$tag-slider")
                .semantics { contentDescription = title; stateDescription = time }
                .onPreviewKeyEvent { event ->
                    val frames = when (event.key) {
                        Key.DirectionRight -> 1
                        Key.DirectionLeft -> -1
                        else -> return@onPreviewKeyEvent false
                    }
                    when (event.type) {
                        KeyEventType.KeyDown -> onStep(frames)
                        KeyEventType.KeyUp -> onDone()
                    }
                    true
                },
        )
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically) {
            StepButton(stringResource(R.string.editor_frame_back), backLabel, "$tag-back", { onStep(-1) }, onDone)
            StepButton(stringResource(R.string.editor_frame_forward), forwardLabel, "$tag-forward", { onStep(1) }, onDone)
            TextButton(onClick = onPlayhead, modifier = Modifier.testTag("$tag-playhead").semantics { contentDescription = playheadLabel }) {
                Text(stringResource(R.string.editor_use_position))
            }
        }
    }
}

@Composable
private fun StepButton(text: String, label: String, tag: String, onStep: () -> Unit, onDone: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var repeats by remember { mutableIntStateOf(0) }
    val step by rememberUpdatedState(onStep)
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(pressed) {
        if (pressed) {
            repeats = 0
            delay(STEP_REPEAT_DELAY_MS)
            while (true) {
                repeats++
                step()
                delay(STEP_REPEAT_INTERVAL_MS)
            }
        } else if (repeats > 0) done()
    }
    OutlinedButton(onClick = {
        if (repeats == 0) step()
        repeats = 0
        done()
    }, interactionSource = interaction, modifier = Modifier.testTag(tag).semantics { contentDescription = label }) {
        Text(text, style = timeStyle())
    }
}

@Composable
private fun TrimTimeline(source: VideoSource, trim: VideoEdit, positionMs: Long, thumbnails: List<Bitmap>?, times: TrimTimeFormat,
    model: VideoEditorViewModel) {
    val duration = source.durationMs
    val placeholder = MaterialTheme.colorScheme.surfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    val timelineLabel = stringResource(R.string.editor_timeline)
    val positionText = ltrIsolated(times.format(positionMs))
    BoxWithConstraints(Modifier.fillMaxWidth().height(TIMELINE_HEIGHT).testTag("editor-timeline")) {
        val density = LocalDensity.current
        val reachPx = with(density) { HANDLE_OUTER.toPx() }
        val stripPx = (constraints.maxWidth - 2 * reachPx).coerceAtLeast(1f)
        val stripHeightPx = with(density) { STRIP_HEIGHT.roundToPx() }
        val currentStrip by rememberUpdatedState(stripPx)
        val currentDuration by rememberUpdatedState(duration)
        LaunchedEffect(Unit) {
            val frameWidth = stripHeightPx * source.width.toFloat() / source.height
            model.loadThumbnails(ceil(stripPx / frameWidth).toInt().coerceIn(1, MAX_THUMBNAILS), stripHeightPx)
        }
        fun msAt(x: Float) = (x / currentStrip * currentDuration).roundToLong().coerceIn(0, currentDuration)
        Canvas(Modifier.padding(horizontal = HANDLE_OUTER).fillMaxWidth().height(STRIP_HEIGHT).align(Alignment.Center)
            .testTag("editor-timeline-strip")
            .semantics {
                contentDescription = timelineLabel
                stateDescription = positionText
                progressBarRangeInfo = ProgressBarRangeInfo(positionMs.toFloat(), 0f..duration.toFloat())
                setProgress { target -> model.scrub(target.roundToLong()); true }
            }
            .pointerInput(Unit) { detectTapGestures(onTap = { model.scrub(msAt(it.x)) }) }
            .pointerInput(Unit) {
                detectHorizontalDragGestures { change, _ -> change.consume(); model.scrub(msAt(change.position.x)) }
            }) {
            drawThumbnails(thumbnails, placeholder)
            val xs = size.width * trim.trimStartMs / duration
            val xe = size.width * trim.trimEndMs / duration
            val dim = Color.Black.copy(alpha = 0.62f)
            drawRect(dim, Offset.Zero, Size(xs, size.height))
            drawRect(dim, Offset(xe, 0f), Size(size.width - xe, size.height))
            val edge = 2.dp.toPx()
            drawRect(accent, Offset(xs, 0f), Size(xe - xs, edge))
            drawRect(accent, Offset(xs, size.height - edge), Size(xe - xs, edge))
            val xp = size.width * positionMs.coerceIn(0, duration) / duration
            drawLine(Color.White, Offset(xp, -4.dp.toPx()), Offset(xp, size.height + 4.dp.toPx()), 2.dp.toPx())
        }
        val startX = with(density) { (reachPx + stripPx * trim.trimStartMs / duration).toDp() }
        val endX = with(density) { (reachPx + stripPx * trim.trimEndMs / duration).toDp() }
        TrimHandle(stringResource(R.string.editor_start_handle), trim.trimStartMs, duration, times, startX - HANDLE_OUTER,
            HANDLE_OUTER, stripPx, "editor-timeline-start", accent, model::setStart, model::commitTrim)
        TrimHandle(stringResource(R.string.editor_end_handle), trim.trimEndMs, duration, times, endX - HANDLE_INNER,
            HANDLE_INNER, stripPx, "editor-timeline-end", accent, model::setEnd, model::commitTrim)
    }
}

@Composable
private fun TrimHandle(name: String, value: Long, duration: Long, times: TrimTimeFormat, left: androidx.compose.ui.unit.Dp,
    bar: androidx.compose.ui.unit.Dp, stripPx: Float, tag: String, color: Color, onChange: (Long) -> Unit, onDone: () -> Unit) {
    val time = ltrIsolated(times.format(value))
    val currentValue by rememberUpdatedState(value)
    val currentStrip by rememberUpdatedState(stripPx)
    val currentDuration by rememberUpdatedState(duration)
    val change by rememberUpdatedState(onChange)
    val done by rememberUpdatedState(onDone)
    Box(Modifier.offset { IntOffset(left.roundToPx(), 0) }.width(HANDLE_WIDTH).fillMaxHeight().testTag(tag)
        .semantics {
            contentDescription = name
            stateDescription = time
            progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), 0f..duration.toFloat())
            setProgress { target -> onChange(target.roundToLong()); onDone(); true }
        }
        .pointerInput(Unit) {
            var origin = 0L
            var moved = 0f
            detectHorizontalDragGestures(
                onDragStart = { origin = currentValue; moved = 0f },
                onDragEnd = { done() },
                onDragCancel = { done() },
            ) { pointer, dx ->
                pointer.consume()
                moved += dx
                change(origin + (moved / currentStrip * currentDuration).roundToLong())
            }
        }) {
        Canvas(Modifier.fillMaxHeight().width(HANDLE_WIDTH)) {
            val x = bar.toPx()
            val top = (size.height - STRIP_HEIGHT.toPx()) / 2
            drawRoundRect(color, Offset(x - 3.dp.toPx(), top - 4.dp.toPx()), Size(6.dp.toPx(), STRIP_HEIGHT.toPx() + 8.dp.toPx()),
                androidx.compose.ui.geometry.CornerRadius(3.dp.toPx()))
            drawLine(Color.Black.copy(alpha = 0.6f), Offset(x, size.height / 2 - 8.dp.toPx()), Offset(x, size.height / 2 + 8.dp.toPx()),
                1.dp.toPx())
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawThumbnails(thumbnails: List<Bitmap>?, placeholder: Color) {
    val frames = thumbnails?.filterNot { it.isRecycled }.orEmpty()
    if (frames.isEmpty()) {
        drawRect(placeholder)
        return
    }
    val slot = size.width / frames.size
    drawIntoCanvas { canvas ->
        frames.forEachIndexed { index, bitmap ->
            val target = RectF(index * slot, 0f, (index + 1) * slot, size.height)
            val wanted = slot / size.height
            val actual = bitmap.width.toFloat() / bitmap.height
            val source = if (actual > wanted) {
                val w = (bitmap.height * wanted).roundToInt().coerceIn(1, bitmap.width)
                AndroidRect((bitmap.width - w) / 2, 0, (bitmap.width + w) / 2, bitmap.height)
            } else {
                val h = (bitmap.width / wanted).roundToInt().coerceIn(1, bitmap.height)
                AndroidRect(0, (bitmap.height - h) / 2, bitmap.width, (bitmap.height + h) / 2)
            }
            canvas.nativeCanvas.drawBitmap(bitmap, source, target, null)
        }
    }
}

private val TIMELINE_HEIGHT = 64.dp
private val STRIP_HEIGHT = 48.dp
private val HANDLE_WIDTH = 48.dp
private val HANDLE_OUTER = 32.dp
private val HANDLE_INNER = 16.dp
private const val MAX_THUMBNAILS = 40
private const val STEP_REPEAT_DELAY_MS = 400L
private const val STEP_REPEAT_INTERVAL_MS = 80L
