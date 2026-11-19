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

const val MEMORY_STORY_PROGRESS_TEST_TAG = "memory-story-progress"

internal const val STORY_SEGMENT_LIMIT = 30
private const val SETTLE_FRAMES = 30
private val Track = Color.White.copy(alpha = 0.35f)
private val TrackHeight = 3.dp
private val SegmentGap = 3.dp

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
        modifier.fillMaxWidth().height(TrackHeight).testTag(MEMORY_STORY_PROGRESS_TEST_TAG).clearAndSetSemantics {
            contentDescription = description
            progressBarRangeInfo = ProgressBarRangeInfo((current + 1).toFloat(), 1f..total.toFloat().coerceAtLeast(1f))
        },
    ) {
        val item = fraction.floatValue.coerceIn(0f, 1f)
        if (total > STORY_SEGMENT_LIMIT) {
            bar(0f, size.width, Track, rtl)
            bar(0f, size.width * ((current + item) / total), Color.White, rtl)
        } else {
            val gap = SegmentGap.toPx()
            val width = ((size.width - gap * (total - 1)) / total).coerceAtLeast(0f)
            repeat(total) { index ->
                val start = index * (width + gap)
                when {
                    index < current -> bar(start, width, Color.White, rtl)
                    index > current -> bar(start, width, Track, rtl)
                    else -> {
                        bar(start, width, Track, rtl)
                        if (item > 0f) bar(start, (width * item).coerceAtLeast(size.height.coerceAtMost(width)), Color.White, rtl)
                    }
                }
            }
        }
    }
}

private fun DrawScope.bar(start: Float, width: Float, color: Color, rtl: Boolean) {
    if (width <= 0f) return
    drawRoundRect(
        color = color,
        topLeft = Offset(if (rtl) size.width - start - width else start, 0f),
        size = Size(width, size.height),
        cornerRadius = CornerRadius(size.height / 2f),
    )
}
