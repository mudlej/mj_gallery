package com.mudlej.mjgallery.feature.editor

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.CropSquare
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.FlipToFront
import androidx.compose.material.icons.outlined.PanoramaFishEye
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjTooltip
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
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AreaRow(recipe.hides, area, stage)
        if (area == null) {
            Text(stringResource(R.string.editor_hide_empty), Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("editor-hide-empty"), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        StyleRow(area, stage.actions, recipe.hides.indexOf(area), recipe.hides.size)
        if (area.style == HideStyle.REDACT) ColorRow(area, stage.actions) else {
            val label = stringResource(R.string.editor_hide_strength)
            AdjustSlider(label, area.strength, 0..HideRules.STRENGTH_LIMIT, "editor-hide-strength", "editor-hide-strength-slider",
                { stage.actions.strength(area.id, it) }, stage.actions::done, signs = false,
                steps = stringResource(R.string.editor_hide_strength_decrease) to stringResource(R.string.editor_hide_strength_increase))
        }
        EdgeRow(area, PixelSize(source.width, source.height), recipe, stage)
    }
}

@Composable
private fun AreaRow(hides: List<HideArea>, selected: HideArea?, stage: HideStage) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        PanelAction(Icons.Outlined.CropSquare, stringResource(R.string.editor_hide_add_rectangle), "editor-hide-add-rectangle") {
            stage.actions.add(EditShape.RECTANGLE)?.let(stage.onSelect)
        }
        PanelAction(Icons.Outlined.PanoramaFishEye, stringResource(R.string.editor_hide_add_ellipse), "editor-hide-add-ellipse") {
            stage.actions.add(EditShape.ELLIPSE)?.let(stage.onSelect)
        }
        Spacer(Modifier.width(4.dp))
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            val numbers = integerFormat()
            hides.forEachIndexed { index, area ->
                val name = stringResource(R.string.editor_hide_area, numbers.format(index + 1))
                val described = stringResource(R.string.editor_hide_area_state, stringResource(area.style.label),
                    stringResource(area.shape.label))
                FilterChip(selected = area.id == selected?.id, onClick = { stage.onSelect(area.id) },
                    modifier = Modifier.semantics { role = Role.RadioButton; contentDescription = name; stateDescription = described }
                        .testTag("editor-hide-area-${index + 1}"),
                    label = { Text(ltrIsolated(numbers.format(index + 1)), style = numberStyle()) },
                    leadingIcon = { Icon(area.shape.icon, null, Modifier.size(18.dp)) })
            }
        }
    }
}

@Composable
private fun StyleRow(area: HideArea, actions: HideActions, index: Int, count: Int) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            HideStyle.entries.forEach { style ->
                FilterChip(selected = area.style == style, onClick = { actions.style(area.id, style) },
                    modifier = Modifier.semantics { role = Role.RadioButton }.testTag("editor-hide-style-${style.name}"),
                    label = { Text(stringResource(style.label), maxLines = 1) })
            }
        }
        Spacer(Modifier.width(8.dp))
        val other = if (area.shape == EditShape.RECTANGLE) EditShape.ELLIPSE else EditShape.RECTANGLE
        PanelAction(other.icon, stringResource(if (other == EditShape.ELLIPSE) R.string.editor_hide_make_ellipse else R.string.editor_hide_make_rectangle),
            "editor-hide-shape") { actions.shape(area.id, other) }
        PanelAction(Icons.Outlined.FlipToBack, stringResource(R.string.editor_hide_earlier), "editor-hide-earlier", index > 0) {
            actions.move(area.id, -1)
        }
        PanelAction(Icons.Outlined.FlipToFront, stringResource(R.string.editor_hide_later), "editor-hide-later", index < count - 1) {
            actions.move(area.id, 1)
        }
        PanelAction(Icons.Outlined.Delete, stringResource(R.string.editor_hide_delete), "editor-hide-delete") { actions.remove(area.id) }
    }
}

@Composable
private fun ColorRow(area: HideArea, actions: HideActions) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = 12.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(R.string.editor_hide_color), style = MaterialTheme.typography.labelLarge)
        HideColor.entries.forEach { color ->
            val chosen = HideColor.of(area.color) == color
            val name = stringResource(color.label)
            Box(Modifier.size(48.dp).clip(CircleShape).selectable(chosen, role = Role.RadioButton) { actions.color(area.id, color) }
                .semantics { contentDescription = name }.testTag("editor-hide-color-${color.name}"), contentAlignment = Alignment.Center) {
                Box(Modifier.size(32.dp).clip(CircleShape).background(Color(color.argb))
                    .border(BorderStroke(if (chosen) 3.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else Color.Gray), CircleShape))
            }
        }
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

private val HideStyle.label: Int @StringRes get() = when (this) {
    HideStyle.REDACT -> R.string.editor_hide_redact
    HideStyle.PIXELATE -> R.string.editor_hide_pixelate
    HideStyle.BLUR -> R.string.editor_hide_blur
}

private val EditShape.label: Int @StringRes get() = when (this) {
    EditShape.RECTANGLE -> R.string.editor_hide_rectangle
    EditShape.ELLIPSE -> R.string.editor_hide_ellipse
}

private val EditShape.icon: ImageVector get() = when (this) {
    EditShape.RECTANGLE -> Icons.Outlined.CropSquare
    EditShape.ELLIPSE -> Icons.Outlined.PanoramaFishEye
}

private val HideColor.label: Int @StringRes get() = when (this) {
    HideColor.BLACK -> R.string.editor_hide_black
    HideColor.GREY -> R.string.editor_hide_grey
    HideColor.WHITE -> R.string.editor_hide_white
}
