package com.mudlej.mjgallery.feature.memories

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjMediaOverlay

const val MEMORY_STORY_PROGRESS_TEST_TAG = "memory-story-progress"

internal const val STORY_SEGMENT_LIMIT = 30
internal const val MEMORY_STORY_PROGRESS_TRACK_ALPHA = 0.65f
private const val SETTLE_FRAMES = 30
private val Played = MjMediaOverlay.content
private val Track = MjMediaOverlay.content.copy(alpha = MEMORY_STORY_PROGRESS_TRACK_ALPHA)
private val TrackHeight = 4.dp
private val CurrentHeight = 6.dp
private val SegmentGap = 4.dp

@Composable
internal fun MemoryStoryProgress(
    ordinal: Int,
    count: Int,
    running: Boolean,
    visit: Long,
    description: String,
    progress: () -> Float,
    modifier: Modifier = Modifier,
) {
    val fraction = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(running, visit, ordinal, count, progress) {
        fraction.floatValue = progress()
        if (running) while (true) withFrameNanos { fraction.floatValue = progress() }
        repeat(SETTLE_FRAMES) { withFrameNanos { fraction.floatValue = progress() } }
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val total = count.coerceAtLeast(1)
    val current = ordinal.coerceIn(0, total - 1)
    Canvas(
        modifier.fillMaxWidth().height(CurrentHeight).testTag(MEMORY_STORY_PROGRESS_TEST_TAG).clearAndSetSemantics {
            contentDescription = description
            progressBarRangeInfo = ProgressBarRangeInfo((current + 1).toFloat(), 1f..total.toFloat().coerceAtLeast(1f))
        },
    ) {
        val item = fraction.floatValue.coerceIn(0f, 1f)
        val thin = TrackHeight.toPx()
        if (total > STORY_SEGMENT_LIMIT) {
            bar(0f, size.width, thin, Track, rtl)
            bar(0f, size.width * ((current + item) / total), thin, Played, rtl)
        } else {
            val gap = SegmentGap.toPx()
            val width = ((size.width - gap * (total - 1)) / total).coerceAtLeast(0f)
            repeat(total) { index ->
                val start = index * (width + gap)
                when {
                    index < current -> bar(start, width, thin, Played, rtl)
                    index > current -> bar(start, width, thin, Track, rtl)
                    else -> {
                        bar(start, width, size.height, Track, rtl)
                        if (item > 0f) bar(start, (width * item).coerceAtLeast(size.height.coerceAtMost(width)), size.height, Played, rtl)
                    }
                }
            }
        }
    }
}

private fun DrawScope.bar(start: Float, width: Float, thickness: Float, color: Color, rtl: Boolean) {
    if (width <= 0f) return
    drawRoundRect(
        color = color,
        topLeft = Offset(if (rtl) size.width - start - width else start, (size.height - thickness) / 2f),
        size = Size(width, thickness),
        cornerRadius = CornerRadius(thickness / 2f),
    )
}
