package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import android.graphics.Rect as AndroidRect
import android.graphics.RectF
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.unit.sp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import com.mudlej.mjgallery.design.MjTooltip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.media.edit.PixelSize
import com.mudlej.mjgallery.media.edit.PreviewPlayback
import com.mudlej.mjgallery.media.edit.VideoSpeed
import kotlin.math.ceil
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun TrimPanel(durationMs: Long, frameSize: PixelSize, trim: TrimSpan, playback: PreviewPlayback, thumbnails: List<Bitmap>?,
    endSelected: Boolean, onSelectEnd: (Boolean) -> Unit, model: TrimActions, parts: TrimPartsUi? = null,
    speed: VideoSpeed = VideoSpeed.NORMAL, extra: (@Composable () -> Unit)? = null) {
    val times = rememberTrimTimeFormat()
    val duration = durationMs
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                itemVerticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    val label = stringResource(if (playback.playing) R.string.editor_pause else R.string.editor_play)
                    IconButton(onClick = model::togglePlay, modifier = Modifier.testTag("editor-trim-play")) {
                        Icon(if (playback.playing) Icons.Default.Pause else Icons.Default.PlayArrow, label)
                    }
                    Text(ltrIsolated(stringResource(R.string.editor_position_value, ltrIsolated(times.format(playback.positionMs)),
                        ltrIsolated(times.format(duration)))), Modifier.testTag("editor-trim-position"), style = numberStyle(),
                        maxLines = 1, softWrap = false)
                }
                Row(Modifier.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    val length = speed.outputUs((parts?.let { TrimParts.lengthMs(it.parts) } ?: trim.lengthMs) * 1000) / 1000
                    Text(ltrIsolated(stringResource(R.string.editor_trim_length, ltrIsolated(times.format(length)))),
                        Modifier.padding(horizontal = 8.dp).testTag("editor-trim-length"), style = numberStyle(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, softWrap = false)
                    if (parts != null) SplitButton(parts.actions.canSplitAt(playback.positionMs), parts.actions::split)
                }
            }
            TrimTimeline(durationMs, frameSize, trim, playback.positionMs, thumbnails, times, endSelected, onSelectEnd, model, parts)
            TrimSteps(trim, times, endSelected, onSelectEnd, model)
            if (parts != null && (parts.many || parts.shown)) PartsRow(parts)
            extra?.invoke()
        }
    }
}

@Composable
private fun TrimSteps(trim: TrimSpan, times: TrimTimeFormat, endSelected: Boolean, onSelectEnd: (Boolean) -> Unit,
    model: TrimActions) {
    val segments = listOf(false to trim.startMs, true to trim.endMs).map { (end, value) ->
        val title = stringResource(if (end) R.string.editor_trim_end else R.string.editor_trim_start)
        val time = ltrIsolated(times.format(value))
        Segment(title, time, if (end) "editor-trim-end" else "editor-trim-start") {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(title, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                Text(time, style = numberStyle(), maxLines = 1, softWrap = false,
                    autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = numberStyle().fontSize))
            }
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        SegmentRow(segments, if (endSelected) 1 else 0, { onSelectEnd(it == 1) }, Modifier.weight(1f))
        Spacer(Modifier.width(4.dp))
        val step: (Int) -> Unit = { frames -> if (endSelected) model.stepEnd(frames) else model.stepStart(frames) }
        StepButton(Icons.Default.Remove, stringResource(if (endSelected) R.string.editor_end_back_frame
            else R.string.editor_start_back_frame), "editor-trim-back", { step(-1) }, model::commitTrim)
        StepButton(Icons.Default.Add, stringResource(if (endSelected) R.string.editor_end_forward_frame
            else R.string.editor_start_forward_frame), "editor-trim-forward", { step(1) }, model::commitTrim)
        val here = stringResource(if (endSelected) R.string.editor_end_at_position else R.string.editor_start_at_position)
        MjTooltip(here) {
            IconButton(onClick = { if (endSelected) model.endAtPlayhead() else model.startAtPlayhead() },
                modifier = Modifier.testTag("editor-trim-playhead")) {
                Icon(Icons.Outlined.ContentCut, here)
            }
        }
    }
}

@Composable
private fun TrimTimeline(durationMs: Long, frameSize: PixelSize, trim: TrimSpan, positionMs: Long, thumbnails: List<Bitmap>?,
    times: TrimTimeFormat, endSelected: Boolean, onSelectEnd: (Boolean) -> Unit, model: TrimActions, parts: TrimPartsUi?) {
    val duration = durationMs
    val placeholder = MaterialTheme.colorScheme.surfaceVariant
    val accent = MaterialTheme.colorScheme.primary
    val timelineLabel = stringResource(R.string.editor_timeline)
    val positionText = ltrIsolated(times.format(positionMs))
    BoxWithConstraints(Modifier.fillMaxWidth().height(TIMELINE_HEIGHT + RULER_BAND).testTag("editor-timeline")) {
        val density = LocalDensity.current
        val reachPx = with(density) { HANDLE_OUTER.toPx() }
        val stripPx = (constraints.maxWidth - 2 * reachPx).coerceAtLeast(1f)
        val stripHeightPx = with(density) { STRIP_HEIGHT.roundToPx() }
        val currentStrip by rememberUpdatedState(stripPx)
        val currentDuration by rememberUpdatedState(duration)
        val currentParts by rememberUpdatedState(parts)
        LaunchedEffect(Unit) {
            val frameWidth = stripHeightPx * frameSize.width.toFloat() / frameSize.height
            model.loadThumbnails(ceil(stripPx / frameWidth).toInt().coerceIn(1, MAX_THUMBNAILS), stripHeightPx)
        }
        fun msAt(x: Float) = (x / currentStrip * currentDuration).roundToLong().coerceIn(0, currentDuration)
        Box(Modifier.fillMaxWidth().height(TIMELINE_HEIGHT)) {
            Canvas(Modifier.padding(horizontal = HANDLE_OUTER).fillMaxWidth().height(STRIP_HEIGHT).align(Alignment.Center)
                .clip(RoundedCornerShape(6.dp)).testTag("editor-timeline-strip")
                .semantics {
                    contentDescription = timelineLabel
                    stateDescription = positionText
                    progressBarRangeInfo = ProgressBarRangeInfo(positionMs.toFloat(), 0f..duration.toFloat())
                    setProgress { target -> model.scrub(target.roundToLong()); true }
                }
                .pointerInput(Unit) {
                    detectTapGestures(onTap = { point ->
                        val at = msAt(point.x)
                        model.scrub(at)
                        currentParts?.actions?.choosePartAt(at)
                    })
                }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures { change, _ -> change.consume(); model.scrub(msAt(change.position.x)) }
                }) {
                drawThumbnails(thumbnails, placeholder)
                if (parts != null && parts.many) drawParts(parts, duration, accent) else {
                    val xs = size.width * trim.startMs / duration
                    val xe = size.width * trim.endMs / duration
                    val dim = Color.Black.copy(alpha = 0.62f)
                    drawRect(dim, Offset.Zero, Size(xs, size.height))
                    drawRect(dim, Offset(xe, 0f), Size(size.width - xe, size.height))
                    val edge = 2.dp.toPx()
                    drawRect(accent, Offset(xs, 0f), Size(xe - xs, edge))
                    drawRect(accent, Offset(xs, size.height - edge), Size(xe - xs, edge))
                }
                val xp = size.width * positionMs.coerceIn(0, duration) / duration
                drawLine(Color.White, Offset(xp, 0f), Offset(xp, size.height), 2.dp.toPx())
            }
            val startX = with(density) { (reachPx + stripPx * trim.startMs / duration).toDp() }
            val endX = with(density) { (reachPx + stripPx * trim.endMs / duration).toDp() }
            TrimHandle(stringResource(R.string.editor_start_handle), trim.startMs, duration, times, startX - HANDLE_OUTER,
                HANDLE_OUTER, stripPx, "editor-timeline-start", accent, { onSelectEnd(false); model.setStart(it) }, model::commitTrim)
            TrimHandle(stringResource(R.string.editor_end_handle), trim.endMs, duration, times, endX - HANDLE_INNER,
                HANDLE_INNER, stripPx, "editor-timeline-end", accent, { onSelectEnd(true); model.setEnd(it) }, model::commitTrim)
        }
        RangeRuler(vertical = false, range = duration.toFloat(), start = trim.startMs.toFloat(), end = trim.endMs.toFloat(),
            trackStart = reachPx, trackLength = stripPx,
            marks = parts?.takeIf { it.many }?.let { ui ->
                ui.parts.filterIndexed { index, _ -> index != ui.chosen }.map { it.startMs.toFloat() to it.endMs.toFloat() }
            }.orEmpty(),
            startThumb = RulerThumb(stringResource(R.string.editor_trim_start), ltrIsolated(times.format(trim.startMs)),
                "editor-trim-start-slider"),
            endThumb = RulerThumb(stringResource(R.string.editor_trim_end), ltrIsolated(times.format(trim.endMs)),
                "editor-trim-end-slider"),
            selectedEnd = endSelected,
            actions = RulerActions(
                onMove = { end, value -> if (end) model.setEnd(value.roundToLong()) else model.setStart(value.roundToLong()) },
                onStep = { end, direction -> if (end) model.stepEnd(direction) else model.stepStart(direction) },
                onDone = model::commitTrim,
                onSelect = onSelectEnd,
            ),
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth().height(RULER_BAND).testTag("editor-trim-ruler"))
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

private val TIMELINE_HEIGHT = 56.dp
private val STRIP_HEIGHT = 48.dp
private val HANDLE_WIDTH = 48.dp
private val HANDLE_OUTER = 32.dp
private val HANDLE_INNER = 16.dp
private const val MAX_THUMBNAILS = 40
