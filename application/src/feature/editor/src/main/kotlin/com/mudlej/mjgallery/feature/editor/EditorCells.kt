package com.mudlej.mjgallery.feature.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.max
import androidx.compose.ui.unit.sp

internal class Cell(val label: String, val tag: String, val value: String? = null, val enabled: Boolean = true,
    val glyph: @Composable () -> Unit)

internal fun iconCell(label: String, tag: String, icon: ImageVector, value: String? = null) =
    Cell(label, tag, value) { Icon(icon, null, Modifier.size(22.dp)) }

@Composable
internal fun CellRow(cells: List<Cell>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        val least = if (LocalDensity.current.fontScale > LARGE_CELL_FONT) LARGE_CELL else MIN_CELL
        val width = max(least, maxWidth / cells.size.coerceAtLeast(1))
        Row(Modifier.horizontalScroll(rememberScrollState()).selectableGroup()) {
            cells.forEachIndexed { index, cell -> CellItem(cell, index == selected, width) { onSelect(index) } }
        }
    }
}

@Composable
private fun CellItem(cell: Cell, chosen: Boolean, width: Dp, onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val changed = cell.value != null
    Column(Modifier.width(width).heightIn(min = 64.dp).clip(RoundedCornerShape(12.dp))
        .selectable(chosen, enabled = cell.enabled, role = Role.RadioButton, onClick = onClick)
        .semantics { cell.value?.let { stateDescription = it } }.testTag(cell.tag).padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(40.dp).background(if (chosen) scheme.primary else scheme.surfaceContainerHigh, CircleShape)
            .border(1.5.dp, if (changed && !chosen) scheme.primary else Color.Transparent, CircleShape),
            contentAlignment = Alignment.Center) {
            val tint = when {
                !cell.enabled -> scheme.onSurface.copy(alpha = 0.38f)
                chosen -> scheme.onPrimary
                changed -> scheme.primary
                else -> scheme.onSurfaceVariant
            }
            CompositionLocalProvider(LocalContentColor provides tint) {
                if (cell.value == null) cell.glyph() else Text(cell.value, style = numberStyle(), maxLines = 1, softWrap = false,
                    autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 13.sp))
            }
        }
        Text(cell.label, Modifier.padding(top = 3.dp, start = 2.dp, end = 2.dp), style = MaterialTheme.typography.labelSmall,
            color = if (chosen) scheme.onSurface else scheme.onSurfaceVariant, maxLines = 1, softWrap = false,
            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
            autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = MaterialTheme.typography.labelSmall.fontSize))
    }
}

private val MIN_CELL = 56.dp
private val LARGE_CELL = 92.dp
internal const val LARGE_CELL_FONT = 1.3f
