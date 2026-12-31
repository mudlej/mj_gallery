package com.mudlej.mjgallery.feature.settings

import android.content.res.Resources
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjConnectedChoice
import com.mudlej.mjgallery.design.MjGroupPosition
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.GridSetting
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import com.mudlej.mjgallery.preferences.maximumColumns
import java.util.Locale

@Composable
internal fun GridSizeSection(
    title: String,
    grid: GridSetting,
    enabled: Boolean,
    onChange: (GridSetting) -> Unit,
    position: MjGroupPosition,
    modifier: Modifier = Modifier,
    narrowWidthDp: Int = narrowScreenWidthDp(),
) {
    val narrowMaximum = grid.maximumColumns(TimelineGridProfile.COMPACT, narrowWidthDp)
    var open by rememberSaveable { mutableStateOf(false) }
    SettingsRow(
        position = position,
        modifier = modifier,
        interaction = Modifier.clickable(enabled = enabled, role = Role.Button) { open = true },
        trailing = { Icon(Icons.Rounded.UnfoldMore, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
    ) {
        SettingsRowTitle(title)
        Text(
            text = gridValue(grid.copy(compact = grid.compact?.coerceAtMost(narrowMaximum))),
            style = MaterialTheme.typography.bodyMediumEmphasized,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    if (open) GridSizeDialog(title, grid, enabled, narrowMaximum) { changed ->
        open = false
        if (changed != grid) onChange(changed)
    }
}

@Composable
private fun narrowScreenWidthDp(): Int {
    LocalConfiguration.current
    return Resources.getSystem().configuration.smallestScreenWidthDp
}

@Composable
private fun gridValue(grid: GridSetting): String {
    if (grid.layout == CollectionLayout.LIST) return stringResource(R.string.settings_layout_list)
    if (grid.compact == grid.expanded) return columnsText(grid.compact)
    return stringResource(R.string.settings_grid_value, shortColumns(grid.compact), shortColumns(grid.expanded))
}

@Composable
private fun shortColumns(columns: Int?): String {
    if (columns == null) return stringResource(R.string.settings_automatic)
    return formatColumns(LocalConfiguration.current.locales[0], columns)
}

internal fun formatColumns(locale: Locale, columns: Int): String = String.format(locale, "%d", columns)

@Composable
private fun columnsText(columns: Int?): String =
    columns?.let { pluralStringResource(R.plurals.settings_columns, it, it) } ?: stringResource(R.string.settings_automatic)

@Composable
private fun GridSizeDialog(
    title: String,
    saved: GridSetting,
    enabled: Boolean,
    narrowMaximum: Int,
    onClose: (GridSetting) -> Unit,
) {
    var compact by rememberSaveable { mutableStateOf(saved.compact) }
    var expanded by rememberSaveable { mutableStateOf(saved.expanded) }
    var layout by rememberSaveable { mutableStateOf(saved.layout) }
    val draft = saved.copy(compact = compact, expanded = expanded, layout = layout)
    val reset = saved.copy(compact = null, expanded = null, layout = saved.layout?.let { CollectionLayout.GRID })
    AlertDialog(
        onDismissRequest = { onClose(draft) },
        title = { Text(title, style = MaterialTheme.typography.headlineSmallEmphasized) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(MjSpacing.lg)) {
                layout?.let { current ->
                    Column(verticalArrangement = Arrangement.spacedBy(MjSpacing.xs)) {
                        Text(stringResource(R.string.settings_grid_layout), style = MaterialTheme.typography.titleSmall)
                        MjConnectedChoice(
                            labels = listOf(stringResource(R.string.settings_layout_grid), stringResource(R.string.settings_layout_list)),
                            selected = if (current == CollectionLayout.GRID) 0 else 1,
                            onSelect = { layout = if (it == 0) CollectionLayout.GRID else CollectionLayout.LIST },
                            enabled = enabled,
                        )
                    }
                }
                if (layout != CollectionLayout.LIST) {
                    ColumnsChoice(TimelineGridProfile.COMPACT, narrowMaximum, compact?.coerceAtMost(narrowMaximum), enabled) { compact = it }
                    ColumnsChoice(TimelineGridProfile.EXPANDED, saved.maximumColumns(TimelineGridProfile.EXPANDED, 0), expanded, enabled) { expanded = it }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onClose(draft) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.settings_done)) }
        },
        dismissButton = {
            TextButton(
                onClick = { compact = reset.compact; expanded = reset.expanded; layout = reset.layout },
                enabled = enabled && draft != reset,
                shapes = ButtonDefaults.shapes(),
            ) { Text(stringResource(R.string.settings_double_tap_reset)) }
        },
    )
}

@Composable
private fun ColumnsChoice(
    profile: TimelineGridProfile,
    maximum: Int,
    columns: Int?,
    enabled: Boolean,
    onChange: (Int?) -> Unit,
) {
    val narrow = profile == TimelineGridProfile.COMPACT
    val options = listOf<Int?>(null) + (MINIMUM_COLUMNS..maximum)
    val label = stringResource(if (narrow) R.string.settings_grid_narrow else R.string.settings_grid_wide)
    val value = columnsText(columns)
    Column(verticalArrangement = Arrangement.spacedBy(MjSpacing.xs)) {
        Row(horizontalArrangement = Arrangement.spacedBy(MjSpacing.md), verticalAlignment = Alignment.CenterVertically) {
            GridPreview(narrow, columns)
            Column(Modifier.weight(1f)) {
                Text(label, style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(if (narrow) R.string.settings_grid_narrow_hint else R.string.settings_grid_wide_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(value, style = MaterialTheme.typography.labelLargeEmphasized, color = MaterialTheme.colorScheme.primary)
            }
        }
        Slider(
            value = options.indexOf(columns).coerceAtLeast(0).toFloat(),
            onValueChange = { onChange(options[it.toInt().coerceIn(options.indices)]) },
            valueRange = 0f..options.lastIndex.toFloat(),
            steps = options.size - 2,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = "$label, $value" },
        )
    }
}

@Composable
private fun GridPreview(narrow: Boolean, columns: Int?) {
    val outline = MaterialTheme.colorScheme.outline
    val tile = MaterialTheme.colorScheme.primary.copy(alpha = if (columns == null) 0.35f else 0.8f)
    val count = columns ?: if (narrow) AUTOMATIC_NARROW_PREVIEW else AUTOMATIC_WIDE_PREVIEW
    Canvas(Modifier.size(if (narrow) 40.dp else 64.dp, if (narrow) 64.dp else 40.dp)) {
        val inset = 4.dp.toPx()
        val gap = 1.dp.toPx()
        drawRoundRect(outline, cornerRadius = CornerRadius(6.dp.toPx()), style = Stroke(1.5.dp.toPx()))
        val width = size.width - inset * 2
        val side = (width - gap * (count - 1)) / count
        var top = inset
        while (top + side <= size.height - inset) {
            repeat(count) { column ->
                drawRect(tile, Offset(inset + column * (side + gap), top), Size(side, side))
            }
            top += side + gap
        }
    }
}

private const val MINIMUM_COLUMNS = 2
private const val AUTOMATIC_NARROW_PREVIEW = 4
private const val AUTOMATIC_WIDE_PREVIEW = 6
