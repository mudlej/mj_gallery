package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.ltrIsolated
import java.text.NumberFormat

internal class TrimPartsUi(val parts: List<TrimSpan>, val chosen: Int, val shown: Boolean, val actions: PartActions) {
    val many: Boolean get() = parts.size > 1
}

@Composable
internal fun SplitButton(enabled: Boolean, onSplit: () -> Unit) {
    val label = stringResource(R.string.editor_split)
    FilledTonalButton(onClick = onSplit, enabled = enabled, contentPadding = ButtonDefaults.ButtonWithIconContentPadding,
        modifier = Modifier.heightIn(min = 48.dp).testTag("editor-trim-split").semantics { contentDescription = label }) {
        Icon(SplitIcon, null, Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(stringResource(R.string.editor_split_short), Modifier.clearAndSetSemantics {}, maxLines = 1)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PartsRow(parts: TrimPartsUi) {
    val locale = LocalConfiguration.current.locales[0]
    val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    val count = ltrIsolated(stringResource(R.string.editor_part_count, numbers.format(parts.chosen + 1), numbers.format(parts.parts.size)))
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        val stacked = maxWidth < 340.dp || LocalDensity.current.fontScale > 1.5f
        if (stacked) Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(count, Modifier.testTag("editor-part-count").semantics { liveRegion = LiveRegionMode.Polite },
                style = numberStyle(), textAlign = TextAlign.Center, maxLines = 1)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(4.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                    verticalAlignment = Alignment.CenterVertically) {
                    PreviousPart(parts)
                    NextPart(parts)
                }
                RemovePart(parts)
            }
        } else Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh),
                verticalAlignment = Alignment.CenterVertically) {
                PreviousPart(parts)
                Text(count, Modifier.weight(1f).testTag("editor-part-count").semantics { liveRegion = LiveRegionMode.Polite },
                    style = numberStyle(), textAlign = TextAlign.Center, maxLines = 1)
                NextPart(parts)
            }
            RemovePart(parts)
        }
    }
}

@Composable
private fun PreviousPart(parts: TrimPartsUi) {
    val previous = stringResource(R.string.editor_part_previous)
    IconButton(onClick = parts.actions::previousPart, enabled = parts.chosen > 0, modifier = Modifier.testTag("editor-part-previous")) {
        Icon(Icons.Default.ChevronLeft, previous)
    }
}

@Composable
private fun NextPart(parts: TrimPartsUi) {
    val next = stringResource(R.string.editor_part_next)
    IconButton(onClick = parts.actions::nextPart, enabled = parts.chosen < parts.parts.lastIndex,
        modifier = Modifier.testTag("editor-part-next")) {
        Icon(Icons.Default.ChevronRight, next)
    }
}

@Composable
private fun RemovePart(parts: TrimPartsUi) {
    FilledTonalButton(onClick = parts.actions::removePart, enabled = parts.many, modifier = Modifier.heightIn(min = 48.dp)
        .testTag("editor-part-remove")) {
        Icon(Icons.Outlined.Delete, null, Modifier.size(20.dp))
        Spacer(Modifier.width(8.dp))
        Text(stringResource(R.string.editor_part_remove), maxLines = 1)
    }
}

internal fun DrawScope.drawParts(parts: TrimPartsUi, durationMs: Long, accent: Color) {
    fun x(ms: Long) = size.width * ms / durationMs
    val dim = Color.Black.copy(alpha = 0.62f)
    val hatch = Color.Black.copy(alpha = 0.55f)
    val step = 6.dp.toPx()
    TrimParts.removed(parts.parts, durationMs).forEach { span ->
        val left = x(span.startMs)
        val right = x(span.endMs)
        drawRect(dim, Offset(left, 0f), Size(right - left, size.height))
        clipRect(left, 0f, right, size.height) {
            var from = left - size.height
            while (from < right) {
                drawLine(hatch, Offset(from, size.height), Offset(from + size.height, 0f), 2.dp.toPx())
                from += step
            }
        }
    }
    val edge = 2.dp.toPx()
    parts.parts.forEachIndexed { index, part ->
        val left = x(part.startMs)
        val right = x(part.endMs)
        if (index == parts.chosen) {
            drawRect(accent, Offset(left, 0f), Size(right - left, edge))
            drawRect(accent, Offset(left, size.height - edge), Size(right - left, edge))
        } else {
            val line = 1.5.dp.toPx()
            drawRect(accent.copy(alpha = 0.5f), Offset(left + line / 2, line / 2), Size(right - left - line, size.height - line), style = Stroke(line))
        }
    }
}

private val SplitIcon: ImageVector = ImageVector.Builder("Split", 24.dp, 24.dp, 24f, 24f).path(
    stroke = SolidColor(Color.Black), strokeLineWidth = 2f, strokeLineCap = StrokeCap.Round, strokeLineJoin = StrokeJoin.Round,
) {
    moveTo(12f, 3f); verticalLineTo(21f)
    moveTo(8f, 8f); lineTo(4f, 12f); lineTo(8f, 16f)
    moveTo(16f, 8f); lineTo(20f, 12f); lineTo(16f, 16f)
}.build()
