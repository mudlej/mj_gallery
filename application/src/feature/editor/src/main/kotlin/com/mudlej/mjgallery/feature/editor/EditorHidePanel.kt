package com.mudlej.mjgallery.feature.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.Brush
import androidx.compose.material.icons.outlined.CropSquare
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.OpenWith
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.FlipToFront
import androidx.compose.material.icons.outlined.PanoramaFishEye
import androidx.compose.material3.TextButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.activity.compose.BackHandler
import com.mudlej.mjgallery.design.MjOverflowItem
import com.mudlej.mjgallery.design.MjOverflowMenu
import com.mudlej.mjgallery.design.MjTooltip
import kotlin.math.roundToInt
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.media.edit.CropEdge
import com.mudlej.mjgallery.media.edit.EditShape
import com.mudlej.mjgallery.media.edit.HideArea
import com.mudlej.mjgallery.media.edit.HideRules
import com.mudlej.mjgallery.media.edit.HideStyle
import com.mudlej.mjgallery.media.edit.PixelSize

@Composable
internal fun EditorHidePanel(state: EditorState, stage: HideStage) {
    val recipe = state.recipe ?: return
    val source = state.source ?: return
    val area = stage.selected
    val choice = stage.choice
    BackHandler(enabled = area != null) { if (stage.placing) stage.onPlacing(false) else stage.onSelect(null) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (area != null && stage.placing) {
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.editor_mark_place), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                TextButton(onClick = { stage.onPlacing(false) }, modifier = Modifier.heightIn(min = 48.dp).testTag("editor-hide-place-done")) {
                    Text(stringResource(R.string.editor_mark_done))
                }
            }
            EdgeRow(area, PixelSize(source.width, source.height), recipe, stage)
            return@Column
        }
        StyleRow(area, stage)
        ShapeRow(area, stage)
        if ((area?.shape ?: choice.shape) == EditShape.STROKE) SizeRow(area, stage)
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            val style = area?.style ?: choice.style
            Box(Modifier.weight(1f)) {
                if (style == HideStyle.REDACT) ColorRow(area, stage) else StrengthRow(area, stage)
            }
            if (area != null) PanelAction(Icons.Outlined.Delete, stringResource(R.string.editor_hide_delete), "editor-hide-delete") {
                stage.onSelect(null)
                stage.actions.remove(area.id)
            }
            val index = recipe.hides.indexOf(area)
            val add = MjOverflowItem(stringResource(R.string.editor_hide_add), icon = Icons.Default.Add) {
                stage.actions.add(choice)?.let(stage.onSelect)
            }
            MjOverflowMenu(if (area == null) listOf(add) else listOf(
                MjOverflowItem(stringResource(R.string.editor_mark_place), icon = Icons.Outlined.OpenWith) { stage.onPlacing(true) },
                MjOverflowItem(stringResource(R.string.editor_hide_later), enabled = index < recipe.hides.lastIndex,
                    icon = Icons.Outlined.FlipToFront) { stage.actions.move(area.id, 1) },
                MjOverflowItem(stringResource(R.string.editor_hide_earlier), enabled = index > 0, icon = Icons.Outlined.FlipToBack) {
                    stage.actions.move(area.id, -1)
                },
                add,
            ), Modifier.testTag("editor-hide-more"))
        }
    }
}

@Composable
private fun StyleRow(area: HideArea?, stage: HideStage) {
    val choice = stage.choice
    SegmentRow(HIDE_STYLES.map { style ->
        val name = stringResource(style.label)
        Segment(name, "", "editor-hide-style-${style.name}") { Text(name, maxLines = 1, style = MaterialTheme.typography.labelLarge) }
    }, HIDE_STYLES.indexOf(area?.style ?: choice.style), {
        stage.onChoice(choice.copy(style = HIDE_STYLES[it]))
        if (area != null) stage.actions.style(area.id, HIDE_STYLES[it])
    }, Modifier.fillMaxWidth().padding(horizontal = 12.dp), height = 48.dp)
}

@Composable
private fun ShapeRow(area: HideArea?, stage: HideStage) {
    val choice = stage.choice
    SegmentRow(HIDE_SHAPES.map { shape ->
        val name = stringResource(shape.label)
        Segment(name, "", "editor-hide-shape-${if (shape == EditShape.STROKE) "BRUSH" else shape.name}") {
            Row(Modifier.padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(shape.icon, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(name, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            }
        }
    }, HIDE_SHAPES.indexOf(area?.shape ?: choice.shape), {
        val picked = HIDE_SHAPES[it]
        stage.onChoice(choice.copy(shape = picked))
        when {
            area == null || area.shape == picked -> Unit
            area.shape == EditShape.STROKE || picked == EditShape.STROKE -> stage.onSelect(null)
            else -> stage.actions.shape(area.id, picked)
        }
    }, Modifier.fillMaxWidth().padding(horizontal = 12.dp), height = 48.dp)
}

@Composable
private fun SizeRow(area: HideArea?, stage: HideStage) {
    val current = area?.let { BrushSize.of(it.width) } ?: stage.choice.brush
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).selectableGroup()) {
            BrushSize.entries.forEachIndexed { index, size ->
                IconChoice(stringResource(size.label), size == current, "editor-hide-size-${size.name}", Modifier.weight(1f), onClick = {
                    stage.onChoice(stage.choice.copy(brush = size))
                    if (area != null) stage.actions.brush(area.id, size)
                }) { Box(Modifier.size(SIZE_DOTS[index]).background(LocalContentColor.current, CircleShape)) }
            }
        }
    }
}

@Composable
private fun ColorRow(area: HideArea?, stage: HideStage) {
    val current = area?.let { HideColor.of(it.color) } ?: stage.choice.color
    val group = stringResource(R.string.editor_hide_color)
    Row(Modifier.selectableGroup().semantics { contentDescription = group }, verticalAlignment = Alignment.CenterVertically) {
        HideColor.entries.forEach { color ->
            val chosen = current == color
            val name = stringResource(color.label)
            Box(Modifier.size(48.dp).clip(CircleShape).selectable(chosen, role = Role.RadioButton) {
                stage.onChoice(stage.choice.copy(color = color))
                if (area != null) stage.actions.color(area.id, color)
            }.semantics { contentDescription = name }.testTag("editor-hide-color-${color.name}"), contentAlignment = Alignment.Center) {
                if (chosen) Box(Modifier.size(38.dp).border(2.5.dp, MaterialTheme.colorScheme.onSurface, CircleShape))
                Box(Modifier.size(if (chosen) 24.dp else 30.dp).clip(CircleShape).background(Color(color.argb))
                    .border(BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)), CircleShape))
            }
        }
    }
}

@Composable
private fun StrengthRow(area: HideArea?, stage: HideStage) {
    val value = area?.strength ?: stage.choice.strength
    val label = stringResource(R.string.editor_hide_strength)
    val shown = ltrIsolated(integerFormat().format(value))
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(shown, Modifier.widthIn(min = 40.dp).testTag("editor-hide-strength-value"), textAlign = TextAlign.Center, style = numberStyle(),
            maxLines = 1)
        EditorSlider(value.toFloat(), 0f..HideRules.STRENGTH_LIMIT.toFloat(), {
            val next = it.roundToInt().coerceIn(0, HideRules.STRENGTH_LIMIT)
            stage.onChoice(stage.choice.copy(strength = next))
            if (area != null) stage.actions.strength(area.id, next)
        }, { if (area != null) stage.actions.done() }, Modifier.weight(1f).testTag("editor-hide-strength-slider")
            .semantics { contentDescription = label; stateDescription = shown })
    }
}

@Composable
private fun EdgeRow(area: HideArea, source: PixelSize, recipe: com.mudlej.mjgallery.media.edit.EditRecipe, stage: HideStage) {
    val rect = HideAreas.display(area, source, recipe)
    val numbers = integerFormat()
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            val edges = listOf(CropEdge.LEFT, CropEdge.RIGHT, CropEdge.TOP, CropEdge.BOTTOM)
            val segments = edges.map { edge ->
                val value = when (edge) {
                    CropEdge.LEFT -> rect.left
                    CropEdge.RIGHT -> rect.right
                    CropEdge.TOP -> rect.top
                    CropEdge.BOTTOM -> rect.bottom
                }
                Segment(edge.label(), pluralStringResource(R.plurals.editor_pixels, value, numbers.format(value)), "editor-hide-edge-${edge.name}") {
                    Text(ltrIsolated(numbers.format(value)), style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1, softWrap = false, textAlign = TextAlign.Center)
                }
            }
            SegmentRow(segments, edges.indexOf(stage.edge), { stage.onEdge(edges[it]) }, Modifier.weight(1f))
            Spacer(Modifier.width(4.dp))
            val name = stage.edge.label()
            StepButton(Icons.Default.Remove, stringResource(R.string.editor_nudge_decrease, name), "editor-hide-edge-minus",
                { stage.actions.nudge(area.id, stage.edge, -1) }, stage.actions::done)
            StepButton(Icons.Default.Add, stringResource(R.string.editor_nudge_increase, name), "editor-hide-edge-plus",
                { stage.actions.nudge(area.id, stage.edge, 1) }, stage.actions::done)
        }
    }
}

@Composable
private fun PanelAction(icon: ImageVector, label: String, tag: String, enabled: Boolean = true, onClick: () -> Unit) {
    MjTooltip(label) {
        IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag)) { Icon(icon, label) }
    }
}

internal val HideStyle.label: Int @StringRes get() = when (this) {
    HideStyle.REDACT -> R.string.editor_hide_redact
    HideStyle.PIXELATE -> R.string.editor_hide_pixelate
    HideStyle.BLUR -> R.string.editor_hide_blur
}

internal val EditShape.label: Int @StringRes get() = when (this) {
    EditShape.RECTANGLE -> R.string.editor_hide_rectangle
    EditShape.ELLIPSE -> R.string.editor_hide_ellipse
    EditShape.STROKE -> R.string.editor_hide_brush
}

private val EditShape.icon: ImageVector get() = when (this) {
    EditShape.RECTANGLE -> Icons.Outlined.CropSquare
    EditShape.ELLIPSE -> Icons.Outlined.PanoramaFishEye
    EditShape.STROKE -> Icons.Outlined.Brush
}

private val SIZE_DOTS = listOf(6.dp, 10.dp, 15.dp, 20.dp, 25.dp)

internal val HIDE_STYLES = listOf(HideStyle.BLUR, HideStyle.PIXELATE, HideStyle.REDACT)
private val HIDE_SHAPES = listOf(EditShape.STROKE, EditShape.RECTANGLE, EditShape.ELLIPSE)

private val HideColor.label: Int @StringRes get() = when (this) {
    HideColor.BLACK -> R.string.editor_hide_black
    HideColor.GREY -> R.string.editor_hide_grey
    HideColor.WHITE -> R.string.editor_hide_white
}
