package com.mudlej.mjgallery.design

import androidx.compose.foundation.background
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.Shape
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

data class MjChoice(val label: String, val selected: Boolean, val icon: ImageVector? = null, val onClick: () -> Unit)

data class MjChoiceGroup(val title: String?, val choices: List<MjChoice>)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MjChoiceMenu(
    glyph: MjIconGlyph,
    contentDescription: String,
    groups: List<MjChoiceGroup>,
    modifier: Modifier = Modifier,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) { MjTopAppBarIconButton(glyph, contentDescription, onClick = { expanded = true }) }
    if (!expanded) return
    val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    MjModalSheet({ expanded = false }, state = state) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val fits = rememberPairFit(maxWidth)
            Column(
                Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(MjGroupRowGap),
            ) {
                groups.forEachIndexed { groupIndex, group ->
                    if (group.title != null) Text(
                        text = group.title,
                        style = MaterialTheme.typography.titleSmallEmphasized,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(start = 8.dp, top = if (groupIndex > 0) 14.dp else 0.dp, bottom = 6.dp)
                            .semantics { heading() },
                    )
                    else if (groupIndex > 0) Spacer(Modifier.height(10.dp))
                    val rows = group.choices.chunked(2).flatMap { pair ->
                        if (pair.all { fits(it.label, it.selected || it.icon != null) }) listOf(pair) else pair.map(::listOf)
                    }
                    rows.forEachIndexed { index, row ->
                        val position = mjGroupPosition(index, rows.size)
                        if (row.size == 1) ChoiceCell(row.single(), position.shape(), Modifier.fillMaxWidth(), paired = false)
                        else Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(MjGroupRowGap)) {
                            row.forEachIndexed { at, choice ->
                                ChoiceCell(choice, position.cellShape(at, row.size), Modifier.weight(1f).fillMaxHeight(), paired = true)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChoiceCell(choice: MjChoice, shape: Shape, modifier: Modifier, paired: Boolean) {
    val content = if (choice.selected) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
    val icon = if (choice.selected) Icons.Rounded.Check else choice.icon
    Row(
        modifier
            .clip(shape)
            .background(if (choice.selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHighest)
            .selectable(selected = choice.selected, role = Role.RadioButton, onClick = choice.onClick)
            .heightIn(min = 56.dp)
            .padding(start = if (paired) PairStart else 20.dp, end = if (paired) PairEnd else 20.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (paired) PairGap else 18.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(24.dp),
            tint = if (choice.selected) content else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(choice.label, style = MaterialTheme.typography.titleMedium, color = content)
    }
}
