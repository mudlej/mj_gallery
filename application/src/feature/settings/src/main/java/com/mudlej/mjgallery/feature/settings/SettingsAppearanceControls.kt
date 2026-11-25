package com.mudlej.mjgallery.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.UnfoldMore
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjConnectedChoice
import com.mudlej.mjgallery.design.MjGroupPosition
import com.mudlej.mjgallery.design.MjGroupRowGap
import com.mudlej.mjgallery.design.MjShape
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.asShape
import com.mudlej.mjgallery.design.mjGroupPosition
import com.mudlej.mjgallery.design.shape

@Composable
internal fun <T> DialogChoiceSection(
    title: String,
    choices: List<T>,
    selected: T,
    enabled: Boolean,
    itemKey: (T) -> Any,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    position: MjGroupPosition,
    modifier: Modifier = Modifier,
) {
    var pickerVisible by rememberSaveable { mutableStateOf(false) }
    SettingsRow(
        position = position,
        modifier = modifier,
        interaction = Modifier.clickable(enabled = enabled, role = Role.Button) { pickerVisible = true },
        trailing = {
            Icon(
                imageVector = Icons.Rounded.UnfoldMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
    ) {
        SettingsRowTitle(title)
        Text(
            text = label(selected),
            style = MaterialTheme.typography.bodyMediumEmphasized,
            color = MaterialTheme.colorScheme.primary,
        )
    }
    if (pickerVisible) {
        AlertDialog(
            onDismissRequest = { pickerVisible = false },
            title = { Text(title, style = MaterialTheme.typography.headlineSmallEmphasized) },
            text = {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(MjGroupRowGap),
                ) {
                    itemsIndexed(choices, key = { _, choice -> itemKey(choice) }) { index, choice ->
                        DialogChoiceRow(
                            label = label(choice),
                            selected = choice == selected,
                            enabled = enabled,
                            position = mjGroupPosition(index, choices.size),
                            onClick = {
                                pickerVisible = false
                                if (choice != selected) onSelect(choice)
                            },
                        )
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { pickerVisible = false }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
    }
}

@Composable
private fun DialogChoiceRow(
    label: String,
    selected: Boolean,
    enabled: Boolean,
    position: MjGroupPosition,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(position.shape())
            .background(if (selected) scheme.primaryContainer else scheme.surface)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = MjSizes.preferredTouchTarget)
            .padding(horizontal = MjSpacing.md, vertical = MjSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
    ) {
        Text(
            text = label,
            style = if (selected) MaterialTheme.typography.bodyLargeEmphasized else MaterialTheme.typography.bodyLarge,
            color = if (selected) scheme.onPrimaryContainer else scheme.onSurface,
            modifier = Modifier.weight(1f),
        )
        Box(
            modifier = Modifier
                .size(28.dp)
                .then(
                    if (selected) Modifier.background(scheme.onPrimaryContainer, MjShape.COOKIE9.asShape()) else Modifier,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = null,
                    tint = scheme.primaryContainer,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
internal fun <T> ConnectedChoiceSection(
    title: String,
    choices: List<T>,
    selected: T?,
    enabled: Boolean,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    position: MjGroupPosition,
    summary: String? = null,
    modifier: Modifier = Modifier,
) {
    SettingsPanel(modifier = modifier, position = position) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            SettingsPanelTitle(title)
            summary?.let { SettingsRowSupporting(it) }
        }
        MjConnectedChoice(
            labels = choices.map { label(it) },
            selected = choices.indexOf(selected),
            onSelect = { index -> choices[index].let { if (it != selected) onSelect(it) } },
            enabled = enabled,
        )
    }
}

@Composable
internal fun SwitchSection(
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    position: MjGroupPosition,
    modifier: Modifier = Modifier,
) {
    SettingsRow(
        position = position,
        modifier = modifier,
        interaction = Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                enabled = enabled,
                colors = SwitchDefaults.colors(checkedIconColor = MaterialTheme.colorScheme.primary),
                thumbContent = if (checked) {
                    {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(SwitchDefaults.IconSize),
                        )
                    }
                } else {
                    null
                },
            )
        },
    ) {
        SettingsRowTitle(title)
        SettingsRowSupporting(summary)
    }
}
