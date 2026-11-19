package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxWithConstraintsScope
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.AspectRatio
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Flip
import androidx.compose.material.icons.outlined.Rotate90DegreesCcw
import androidx.compose.material.icons.outlined.Rotate90DegreesCw
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjTooltip
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditCrop
import com.mudlej.mjgallery.media.edit.PixelSize
import java.text.NumberFormat
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun integerFormat(): NumberFormat = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0])

@Composable
internal fun cropSizeText(width: Int, height: Int): String {
    val numbers = integerFormat()
    return ltrIsolated(stringResource(R.string.editor_crop_size, ltrIsolated(numbers.format(width)),
        ltrIsolated(numbers.format(height))))
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
internal fun EditorCropPanel(aspect: EditorAspect, display: PixelSize, crop: EditCrop, actions: CropActions, step: Int = 1,
    modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            CropAction(Icons.Outlined.Rotate90DegreesCcw, stringResource(R.string.editor_rotate_left), actions::rotateLeft)
            CropAction(Icons.Outlined.Rotate90DegreesCw, stringResource(R.string.editor_rotate_right), actions::rotateRight)
            CropAction(Icons.Outlined.Flip, stringResource(R.string.editor_flip_horizontal), actions::flipHorizontal)
            CropAction(Icons.Outlined.Flip, stringResource(R.string.editor_flip_vertical), actions::flipVertical, turned = true)
            AspectAction(aspect, actions::setAspect)
        }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                EdgeBlock(
                    title = stringResource(R.string.editor_horizontal),
                    start = crop.left, end = crop.right, bound = display.width,
                    startEdge = CropEdge.LEFT, endEdge = CropEdge.RIGHT,
                    startLabel = stringResource(R.string.editor_left), endLabel = stringResource(R.string.editor_right),
                    startName = stringResource(R.string.editor_edge_left), endName = stringResource(R.string.editor_edge_right),
                    tag = "editor-horizontal", step = step, actions = actions,
                )
                EdgeBlock(
                    title = stringResource(R.string.editor_vertical),
                    start = crop.top, end = crop.bottom, bound = display.height,
                    startEdge = CropEdge.TOP, endEdge = CropEdge.BOTTOM,
                    startLabel = stringResource(R.string.editor_top), endLabel = stringResource(R.string.editor_bottom),
                    startName = stringResource(R.string.editor_edge_top), endName = stringResource(R.string.editor_edge_bottom),
                    tag = "editor-vertical", step = step, actions = actions,
                )
            }
        }
        Text(cropSizeText(crop.width, crop.height), Modifier.fillMaxWidth().testTag("editor-crop-size"),
            style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr), textAlign = TextAlign.Center)
    }
}

@Composable
private fun CropAction(icon: ImageVector, label: String, onClick: () -> Unit, turned: Boolean = false) {
    Box(contentAlignment = Alignment.Center) {
        MjTooltip(label) {
            ActionCell(icon, label, onClick, turned = turned)
        }
    }
}

@Composable
private fun ActionCell(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    turned: Boolean = false) {
    Column(modifier.clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = onClick)
        .heightIn(min = 48.dp).padding(horizontal = 4.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, if (turned) Modifier.rotate(90f) else Modifier)
        Text(label, Modifier.widthIn(max = LABEL_WIDTH * LocalDensity.current.fontScale.coerceAtLeast(1f)),
            style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center)
    }
}

@Composable
private fun AspectAction(aspect: EditorAspect, onAspect: (EditorAspect) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val title = stringResource(R.string.editor_aspect)
    val current = aspect.label()
    Box(contentAlignment = Alignment.Center) {
        MjTooltip(title) {
            ActionCell(Icons.Outlined.AspectRatio, current, { expanded = true },
                modifier = Modifier.semantics { contentDescription = title; stateDescription = current })
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            EditorAspect.entries.forEach { choice ->
                val selected = choice == aspect
                DropdownMenuItem(text = { Text(choice.label()) },
                    leadingIcon = { if (selected) Icon(Icons.Outlined.Check, null) else Spacer(Modifier.size(24.dp)) },
                    onClick = { expanded = false; onAspect(choice) },
                    modifier = Modifier.semantics { role = Role.RadioButton; this.selected = selected })
            }
        }
    }
}

@Composable
internal fun EditorAspect.label(): String = when (this) {
    EditorAspect.FREE -> stringResource(R.string.editor_aspect_free)
    EditorAspect.ORIGINAL -> stringResource(R.string.editor_aspect_original)
    else -> ltrIsolated("${integerFormat().format(width)}:${integerFormat().format(height)}")
}

@Composable
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
private fun EdgeBlock(
    title: String, start: Int, end: Int, bound: Int, startEdge: CropEdge, endEdge: CropEdge,
    startLabel: String, endLabel: String, startName: String, endName: String, tag: String, step: Int, actions: CropActions,
) {
    val numbers = integerFormat()
    val readout = ltrIsolated(stringResource(R.string.editor_crop_readout,
        ltrIsolated(numbers.format(start)), ltrIsolated(numbers.format(end)), ltrIsolated(numbers.format(end - start))))
    val startState = pluralStringResource(R.plurals.editor_pixels, start, numbers.format(start))
    val endState = pluralStringResource(R.plurals.editor_pixels, end, numbers.format(end))
    val startInteraction = remember { MutableInteractionSource() }
    val endInteraction = remember { MutableInteractionSource() }
    val startFocused by startInteraction.collectIsFocusedAsState()
    val endFocused by endInteraction.collectIsFocusedAsState()
    val currentStart by rememberUpdatedState(start)
    val currentEnd by rememberUpdatedState(end)
    Column(Modifier.fillMaxWidth().testTag(tag)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.padding(end = 12.dp), style = MaterialTheme.typography.titleSmall)
            Text(readout, Modifier.testTag("$tag-readout"), style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Ltr))
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            RangeSlider(
                value = start.toFloat()..end.toFloat(),
                onValueChange = { range ->
                    val low = range.start.roundToInt()
                    val high = range.endInclusive.roundToInt()
                    if (low != currentStart) actions.cropEdge(startEdge, low)
                    else if (high != currentEnd) actions.cropEdge(endEdge, high)
                },
                onValueChangeFinished = actions::commitCrop,
                valueRange = 0f..bound.toFloat(),
                startInteractionSource = startInteraction,
                endInteractionSource = endInteraction,
                modifier = Modifier.fillMaxWidth().testTag("$tag-slider").clearAndSetSemantics {}.onPreviewKeyEvent { event ->
                    val edge = when {
                        startFocused -> startEdge
                        endFocused -> endEdge
                        else -> return@onPreviewKeyEvent false
                    }
                    val delta = when (event.key) {
                        Key.DirectionRight -> step
                        Key.DirectionLeft -> -step
                        else -> return@onPreviewKeyEvent false
                    }
                    when (event.type) {
                        KeyEventType.KeyDown -> actions.nudgeEdge(edge, delta)
                        KeyEventType.KeyUp -> actions.commitCrop()
                    }
                    true
                },
            )
            val track = maxWidth - THUMB_WIDTH
            ThumbSemantics(startName, startState, start, bound, THUMB_WIDTH / 2 + track * (start.toFloat() / bound)) {
                actions.cropEdge(startEdge, it); actions.commitCrop()
            }
            ThumbSemantics(endName, endState, end, bound, THUMB_WIDTH / 2 + track * (end.toFloat() / bound)) {
                actions.cropEdge(endEdge, it); actions.commitCrop()
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            NudgePair(startLabel, startName, startEdge, step, actions, Modifier.testTag("$tag-start"))
            Spacer(Modifier.weight(1f))
            NudgePair(endLabel, endName, endEdge, step, actions, Modifier.testTag("$tag-end"))
        }
    }
}

@Composable
private fun BoxWithConstraintsScope.ThumbSemantics(name: String, state: String, value: Int, bound: Int, centre: Dp,
    onSet: (Int) -> Unit) {
    Box(Modifier.align(Alignment.CenterStart).offset(x = centre - 24.dp).size(48.dp).semantics {
        contentDescription = name
        stateDescription = state
        progressBarRangeInfo = ProgressBarRangeInfo(value.toFloat(), 0f..bound.toFloat())
        setProgress { target -> onSet(target.roundToInt()); true }
    })
}

@Composable
private fun NudgePair(label: String, name: String, edge: CropEdge, step: Int, actions: CropActions, modifier: Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Spacer(Modifier.width(4.dp))
        NudgeButton(Icons.Default.Remove, stringResource(if (step == 1) R.string.editor_nudge_decrease
            else R.string.editor_nudge_decrease_two, name), { actions.nudgeEdge(edge, -step) }, actions::commitCrop)
        NudgeButton(Icons.Default.Add, stringResource(if (step == 1) R.string.editor_nudge_increase
            else R.string.editor_nudge_increase_two, name), { actions.nudgeEdge(edge, step) }, actions::commitCrop)
    }
}

@Composable
private fun NudgeButton(icon: ImageVector, label: String, onStep: () -> Unit, onDone: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val click = rememberRepeatingStep(interaction, onStep, onDone)
    MjTooltip(label) {
        IconButton(onClick = click, interactionSource = interaction) {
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

private val THUMB_WIDTH = 24.dp
private val LABEL_WIDTH = 88.dp
private const val REPEAT_DELAY_MS = 400L
private const val REPEAT_INTERVAL_MS = 50L
