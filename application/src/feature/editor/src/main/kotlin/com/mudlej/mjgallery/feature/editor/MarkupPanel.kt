package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.List
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.East
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.West
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.FlipToFront
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.media.edit.ImageRect
import com.mudlej.mjgallery.media.edit.LineMark
import com.mudlej.mjgallery.media.edit.MarkItem
import com.mudlej.mjgallery.media.edit.ShapeMark
import com.mudlej.mjgallery.media.edit.StrokeMark
import com.mudlej.mjgallery.media.edit.TextMark
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

@Composable
internal fun MarkupPanel(markup: MarkupState) {
    var listing by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().testTag("editor-markup"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val selected = markup.selected
        if (selected == null) ModeRow(markup)
        else SelectedActions(markup, selected) { listing = true }
        PaletteRow(markup, selected)
        if (selected != null) SelectedPlace(markup, selected)
        else Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            AddButton(markup)
            if (markup.recipe.marks.isNotEmpty()) ItemsButton { listing = true }
        }
    }
    if (listing) ItemsDialog(markup) { listing = false }
}

@Composable
private fun ModeRow(markup: MarkupState) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp).selectableGroup()
        .testTag("editor-mark-modes"), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
        MarkupMode.entries.forEach { mode ->
            FilterChip(selected = markup.mode == mode, onClick = { markup.mode = mode },
                modifier = Modifier.heightIn(min = 48.dp).semantics { role = Role.RadioButton }.testTag("editor-mark-mode-${mode.name}"),
                leadingIcon = { Icon(mode.icon, null, Modifier.size(18.dp)) },
                label = { Text(stringResource(mode.label), maxLines = 1) })
        }
    }
}

@Composable
private fun PaletteRow(markup: MarkupState, selected: MarkItem?) {
    val colour = selected?.let { MarkColour.of(it.color) } ?: markup.colour.takeIf { selected == null }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.selectableGroup().testTag("editor-mark-palette")) {
            MarkColour.entries.forEach { entry ->
                Swatch(entry, entry == colour) {
                    if (selected == null) markup.colour = entry
                    else markup.commit { MarkupEdits.replaced(it, recoloured(selected, entry.argb)) }
                }
            }
        }
        val width = selected?.let(::widthOf)
        if (selected == null && markup.mode != MarkupMode.TEXT && markup.mode != MarkupMode.SELECT || width != null) {
            Row(Modifier.padding(start = 8.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                MarkWidth.entries.forEach { entry ->
                    val chosen = if (selected == null) markup.width == entry else width == entry.of(modeOf(selected))
                    FilterChip(selected = chosen, onClick = {
                        if (selected == null) markup.width = entry
                        else markup.commit { MarkupEdits.replaced(it, rewidened(selected, entry.of(modeOf(selected)))) }
                    }, modifier = Modifier.heightIn(min = 48.dp).semantics { role = Role.RadioButton }.testTag("editor-mark-width-${entry.name}"),
                        label = { Text(stringResource(entry.label), maxLines = 1) })
                }
            }
        }
    }
}

@Composable
private fun Swatch(colour: MarkColour, chosen: Boolean, onClick: () -> Unit) {
    val name = stringResource(colour.label)
    val ring = MaterialTheme.colorScheme.onSurface
    Box(Modifier.size(48.dp).selectable(chosen, role = Role.RadioButton, onClick = onClick).semantics { contentDescription = name }
        .testTag("editor-mark-colour-${colour.name}"), contentAlignment = Alignment.Center) {
        Box(Modifier.size(30.dp).background(Color(colour.argb), CircleShape)
            .border(if (chosen) 3.dp else 1.dp, if (chosen) MaterialTheme.colorScheme.primary else ring.copy(alpha = 0.4f), CircleShape),
            contentAlignment = Alignment.Center) {
            if (chosen) Icon(Icons.Default.Check, null, Modifier.size(18.dp),
                tint = if (colour == MarkColour.WHITE || colour == MarkColour.YELLOW) Color.Black else Color.White)
        }
    }
}

@Composable
private fun AddButton(markup: MarkupState) {
    val mode = markup.mode
    if (mode.freehand || mode == MarkupMode.SELECT) {
        if (mode.freehand) Text(stringResource(R.string.editor_mark_draw_hint), Modifier.padding(horizontal = 4.dp),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val label = stringResource(R.string.editor_mark_add, stringResource(mode.label))
    OutlinedButton(onClick = {
        if (mode == MarkupMode.TEXT) markup.text.open(null) else markup.add { id -> defaultMark(markup, mode, id) }
    }, modifier = Modifier.heightIn(min = 48.dp).testTag("editor-mark-add")) {
        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
        Text(label, Modifier.padding(start = 6.dp), maxLines = 1)
    }
}

@Composable
private fun ItemsButton(onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = Modifier.heightIn(min = 48.dp).testTag("editor-mark-items")) {
        Icon(Icons.AutoMirrored.Outlined.List, null, Modifier.size(18.dp))
        Text(stringResource(R.string.editor_mark_items), Modifier.padding(start = 6.dp), maxLines = 1)
    }
}

internal fun defaultMark(markup: MarkupState, mode: MarkupMode, id: Long): MarkItem {
    val crop = markup.recipe.crop
    val centre = markup.view.fromPicture((crop.left + crop.right) / 2.0, (crop.top + crop.bottom) / 2.0)
    val half = min(crop.width, crop.height) / 5f
    val x = centre.x.toFloat()
    val y = centre.y.toFloat()
    val frame = ImageRect(x - half, y - half * 0.75f, x + half, y + half * 0.75f)
    val width = markup.width.of(mode)
    val colour = markup.colour.argb
    return when (mode) {
        MarkupMode.LINE, MarkupMode.ARROW -> LineMark(id, mode == MarkupMode.ARROW, com.mudlej.mjgallery.media.edit.ImagePoint(x - half, y + half / 2),
            com.mudlej.mjgallery.media.edit.ImagePoint(x + half, y - half / 2), width, colour)
        MarkupMode.ELLIPSE -> ShapeMark(id, com.mudlej.mjgallery.media.edit.EditShape.ELLIPSE, frame, width, colour)
        else -> ShapeMark(id, com.mudlej.mjgallery.media.edit.EditShape.RECTANGLE, frame, width, colour)
    }
}

@Composable
private fun SelectedActions(markup: MarkupState, selected: MarkItem, onList: () -> Unit) {
    val index = markup.recipe.marks.indexOfFirst { it.id == selected.id }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = { markup.selectedId = null }, modifier = Modifier.heightIn(min = 48.dp).testTag("editor-mark-done")) {
            Icon(Icons.Default.Check, null, Modifier.size(18.dp))
            Text(stringResource(R.string.editor_mark_done), Modifier.padding(start = 6.dp))
        }
        Action(Icons.AutoMirrored.Outlined.List, stringResource(R.string.editor_mark_items), "editor-mark-items", onClick = onList)
        if (selected is TextMark) Action(Icons.Outlined.Edit, stringResource(R.string.editor_mark_edit_text), "editor-mark-edit-text") {
            markup.text.open(selected, markup.texts.bodies[selected.body]?.text.orEmpty())
        }
        Action(Icons.Outlined.FlipToFront, stringResource(R.string.editor_mark_forward), "editor-mark-forward",
            enabled = index < markup.recipe.marks.lastIndex) { markup.commit { MarkupEdits.reordered(it, selected.id, up = true) } }
        Action(Icons.Outlined.FlipToBack, stringResource(R.string.editor_mark_backward), "editor-mark-backward", enabled = index > 0) {
            markup.commit { MarkupEdits.reordered(it, selected.id, up = false) }
        }
        Action(Icons.Outlined.Delete, stringResource(R.string.editor_mark_delete), "editor-mark-delete") {
            markup.selectedId = null
            markup.commit { MarkupEdits.removed(it, selected.id) }
        }
    }
}

@Composable
private fun Action(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tag: String, enabled: Boolean = true,
    onClick: () -> Unit) {
    com.mudlej.mjgallery.design.MjTooltip(label) {
        androidx.compose.material3.IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.testTag(tag)) { Icon(icon, label) }
    }
}

@Composable
private fun SelectedPlace(markup: MarkupState, selected: MarkItem) {
    val box = markup.box(selected) ?: return
    val view = markup.view
    val turned = view.turned(box)
    val display = view.turnedSize
    val step = max(1f, min(markup.picture.width, markup.picture.height) / STEPS)
    fun apply(next: ImageRect) {
        val current = markup.selected ?: return
        val from = markup.box(current) ?: return
        markup.model.change { MarkupEdits.replaced(it, MarkupEdits.reframed(current, from, view.unturned(next))) }
    }
    val currentTurned = { markup.selected?.let(markup::box)?.let(view::turned) ?: turned }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(Modifier.fillMaxWidth()) {
            EdgeRuler(stringResource(R.string.editor_mark_across), display.width.toFloat(), turned.left, turned.right,
                MarkEdge.LEFT to R.string.editor_mark_left_edge, MarkEdge.RIGHT to R.string.editor_mark_right_edge, "editor-mark-across",
                step, { edge, value -> apply(MarkupEdits.edge(currentTurned(), edge, value)) }, markup.model::finishChange)
            EdgeRuler(stringResource(R.string.editor_mark_down), display.height.toFloat(), turned.top, turned.bottom,
                MarkEdge.TOP to R.string.editor_mark_top_edge, MarkEdge.BOTTOM to R.string.editor_mark_bottom_edge, "editor-mark-down",
                step, { edge, value -> apply(MarkupEdits.edge(currentTurned(), edge, value)) }, markup.model::finishChange)
            Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                fun shift(dx: Float, dy: Float) = currentTurned().let { ImageRect(it.left + dx, it.top + dy, it.right + dx, it.bottom + dy) }
                StepButton(Icons.Default.West, stringResource(R.string.editor_mark_move_left), "editor-mark-left", { apply(shift(-step, 0f)) },
                    markup.model::finishChange)
                StepButton(Icons.Default.East, stringResource(R.string.editor_mark_move_right), "editor-mark-right", { apply(shift(step, 0f)) },
                    markup.model::finishChange)
                StepButton(Icons.Default.ArrowUpward, stringResource(R.string.editor_mark_move_up), "editor-mark-up", { apply(shift(0f, -step)) },
                    markup.model::finishChange)
                StepButton(Icons.Default.ArrowDownward, stringResource(R.string.editor_mark_move_down), "editor-mark-down-step",
                    { apply(shift(0f, step)) }, markup.model::finishChange)
                StepButton(Icons.Default.Remove, stringResource(R.string.editor_mark_smaller), "editor-mark-smaller",
                    { apply(MarkupEdits.scaled(currentTurned(), 1 / SCALE_STEP)) }, markup.model::finishChange)
                StepButton(Icons.Default.Add, stringResource(R.string.editor_mark_larger), "editor-mark-larger",
                    { apply(MarkupEdits.scaled(currentTurned(), SCALE_STEP)) }, markup.model::finishChange)
            }
        }
    }
}

@Composable
private fun EdgeRuler(label: String, range: Float, start: Float, end: Float, first: Pair<MarkEdge, Int>, second: Pair<MarkEdge, Int>,
    tag: String, step: Float, onMove: (MarkEdge, Float) -> Unit, onDone: () -> Unit) {
    var active by remember { mutableStateOf<Boolean?>(null) }
    val format = integerFormat()
    Row(Modifier.fillMaxWidth().padding(start = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.widthIn(min = 64.dp), style = MaterialTheme.typography.labelLarge, maxLines = 1)
        BoxWithConstraints(Modifier.weight(1f).height(RULER_BAND)) {
            val density = LocalDensity.current
            val reach = with(density) { 24.dp.toPx() }
            val width = constraints.maxWidth.toFloat()
            @Composable fun thumb(edge: Pair<MarkEdge, Int>, value: Float) = RulerThumb(stringResource(edge.second),
                pluralStringResource(R.plurals.editor_pixels, value.roundToInt(), format.format(value.roundToInt())), "$tag-${edge.first.name}")
            RangeRuler(vertical = false, range = range, start = start.coerceIn(0f, range), end = end.coerceIn(0f, range),
                trackStart = reach, trackLength = width - 2 * reach, startThumb = thumb(first, start), endThumb = thumb(second, end),
                selectedEnd = active, actions = RulerActions(
                    onMove = { isEnd, value -> onMove(if (isEnd) second.first else first.first, value) },
                    onStep = { isEnd, direction -> onMove(if (isEnd) second.first else first.first, (if (isEnd) end else start) + direction * step) },
                    onDone = onDone,
                    onSelect = { active = it },
                ), modifier = Modifier.fillMaxWidth().height(RULER_BAND).testTag(tag))
        }
    }
}

@Composable
private fun ItemsDialog(markup: MarkupState, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, confirmButton = {
        TextButton(onClick = onDismiss, modifier = Modifier.testTag("editor-mark-items-close")) { Text(stringResource(R.string.editor_mark_done)) }
    }, title = { Text(stringResource(R.string.editor_mark_items)) }, text = {
        val marks = markup.recipe.marks
        if (marks.isEmpty()) Text(stringResource(R.string.editor_mark_items_empty))
        else LazyColumn(Modifier.selectableGroup().testTag("editor-mark-item-list")) {
            itemsIndexed(marks.asReversed()) { position, mark ->
                val name = itemName(markup, mark, marks.size - position)
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(mark.id == markup.selectedId, role = Role.RadioButton) {
                    markup.mode = MarkupMode.SELECT
                    markup.selectedId = mark.id
                    onDismiss()
                }.testTag("editor-mark-item-${mark.id}").padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(modeOf(mark).icon, null, Modifier.size(20.dp))
                    Text(name, Modifier.padding(start = 12.dp), maxLines = 1)
                }
            }
        }
    })
}

@Composable
internal fun itemName(markup: MarkupState, mark: MarkItem, number: Int): String {
    val kind = stringResource(modeOf(mark).label)
    if (mark is TextMark) {
        val text = markup.texts.bodies[mark.body]?.text?.lineSequence()?.firstOrNull()?.take(24)
        if (!text.isNullOrBlank()) return stringResource(R.string.editor_mark_item_text, kind, text)
    }
    return stringResource(R.string.editor_mark_item, kind, integerFormat().format(number))
}

internal fun modeOf(mark: MarkItem): MarkupMode = when (mark) {
    is StrokeMark -> if (mark.highlighter) MarkupMode.HIGHLIGHTER else MarkupMode.PEN
    is LineMark -> if (mark.arrow) MarkupMode.ARROW else MarkupMode.LINE
    is ShapeMark -> if (mark.shape == com.mudlej.mjgallery.media.edit.EditShape.ELLIPSE) MarkupMode.ELLIPSE else MarkupMode.RECTANGLE
    is TextMark -> MarkupMode.TEXT
}

private fun widthOf(mark: MarkItem): Float? = when (mark) {
    is StrokeMark -> mark.width
    is LineMark -> mark.width
    is ShapeMark -> mark.width
    is TextMark -> null
}

private fun recoloured(mark: MarkItem, color: Int): MarkItem = when (mark) {
    is StrokeMark -> mark.copy(color = color)
    is LineMark -> mark.copy(color = color)
    is ShapeMark -> mark.copy(color = color)
    is TextMark -> mark.copy(color = color)
}

private fun rewidened(mark: MarkItem, width: Float): MarkItem = when (mark) {
    is StrokeMark -> mark.copy(width = width)
    is LineMark -> mark.copy(width = width)
    is ShapeMark -> mark.copy(width = width)
    is TextMark -> mark
}

private const val STEPS = 200f
private const val SCALE_STEP = 1.05f
