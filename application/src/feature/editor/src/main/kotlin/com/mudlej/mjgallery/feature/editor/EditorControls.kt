package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjTooltip
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

@Composable
@OptIn(ExperimentalMaterial3Api::class)
internal fun EditorSlider(value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit, onDone: () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true, origin: Float = range.start) {
    val interaction = remember { MutableInteractionSource() }
    val dragged by interaction.collectIsDraggedAsState()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val surface = MaterialTheme.colorScheme.onSurface
    val accent = if (enabled) MaterialTheme.colorScheme.primary else surface.copy(alpha = 0.38f)
    val rail = surface.copy(alpha = if (enabled) 0.26f else 0.12f)
    val span = range.endInclusive - range.start
    val slider = remember(range) { SliderState(trackRange = range) }
    slider.value = value
    Slider(state = slider, onValueChange = onChange, modifier = modifier, enabled = enabled,
        onValueChangeFinished = onDone, interactionSource = interaction,
        thumb = {
            Canvas(Modifier.size(SLIDER_THUMB, SLIDER_HEIGHT)) {
                val pill = if (dragged) Size(8.dp.toPx(), 26.dp.toPx()) else Size(6.dp.toPx(), 22.dp.toPx())
                val halo = 3.dp.toPx()
                drawRoundRect(Color.Black, Offset(center.x - pill.width / 2 - halo, center.y - pill.height / 2 - halo),
                    Size(pill.width + 2 * halo, pill.height + 2 * halo), CornerRadius(pill.width / 2 + halo))
                drawRoundRect(accent, Offset(center.x - pill.width / 2, center.y - pill.height / 2), pill, CornerRadius(pill.width / 2))
            }
        },
        track = {
            Canvas(Modifier.fillMaxWidth().height(SLIDER_HEIGHT)) {
                fun x(of: Float) = ((of - range.start) / span).coerceIn(0f, 1f).let { size.width * if (rtl) 1 - it else it }
                val y = size.height / 2
                drawLine(rail, Offset(0f, y), Offset(size.width, y), 4.dp.toPx(), StrokeCap.Round)
                if (origin > range.start) drawCircle(surface.copy(alpha = 0.7f), 2.5.dp.toPx(), Offset(x(origin), y))
                drawLine(accent, Offset(x(origin), y), Offset(x(value), y), 4.dp.toPx(), StrokeCap.Round)
            }
        })
}

internal class Segment(val name: String, val state: String, val tag: String, val content: @Composable () -> Unit)

@Composable
internal fun SegmentRow(segments: List<Segment>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier,
    height: Dp = SEGMENT_HEIGHT) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier.heightIn(min = height).clip(RoundedCornerShape(14.dp)).background(scheme.surfaceContainerHigh).selectableGroup()) {
        segments.forEachIndexed { index, segment ->
            val chosen = index == selected
            Box(Modifier.weight(1f).fillMaxHeight().heightIn(min = height)
                .selectable(selected = chosen, role = Role.RadioButton) { onSelect(index) }
                .semantics { contentDescription = segment.name; stateDescription = segment.state }
                .testTag(segment.tag).padding(3.dp).clip(RoundedCornerShape(11.dp))
                .background(if (chosen) scheme.secondaryContainer else Color.Transparent),
                contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalContentColor provides if (chosen) scheme.onSecondaryContainer else scheme.onSurfaceVariant) {
                    Box(Modifier.clearAndSetSemantics {}) { segment.content() }
                }
            }
        }
    }
}

@Composable
internal fun StepButton(icon: ImageVector, label: String, tag: String, onStep: () -> Unit, onDone: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val click = rememberRepeatingStep(interaction, onStep, onDone)
    MjTooltip(label) {
        FilledTonalIconButton(onClick = click, interactionSource = interaction, modifier = Modifier.testTag(tag)) {
            Icon(icon, label)
        }
    }
}

@Composable
internal fun rememberRepeatingStep(interaction: MutableInteractionSource, onStep: () -> Unit, onDone: () -> Unit): () -> Unit {
    val repeats = remember { intArrayOf(0) }
    val step by rememberUpdatedState(onStep)
    val done by rememberUpdatedState(onDone)
    LaunchedEffect(interaction) {
        interaction.interactions.collectLatest { event ->
            when (event) {
                is PressInteraction.Press -> {
                    repeats[0] = 0
                    delay(REPEAT_DELAY_MS)
                    while (true) {
                        repeats[0]++
                        step()
                        delay(REPEAT_INTERVAL_MS)
                    }
                }
                is PressInteraction.Release, is PressInteraction.Cancel -> if (repeats[0] > 0) done()
            }
        }
    }
    return {
        if (repeats[0] == 0) step()
        repeats[0] = 0
        done()
    }
}

internal val SLIDER_HEIGHT = 44.dp
private val SLIDER_THUMB = 24.dp
private val SEGMENT_HEIGHT = 44.dp
private const val REPEAT_DELAY_MS = 400L
private const val REPEAT_INTERVAL_MS = 50L
