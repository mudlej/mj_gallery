package com.mudlej.mjgallery.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.draw.clip
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjIcon
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing

@Composable
internal fun <T> DialogChoiceSection(
    title: String,
    choices: List<T>,
    selected: T,
    enabled: Boolean,
    itemKey: (T) -> Any,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pickerVisible by rememberSaveable { mutableStateOf(false) }
    SettingsActionCard(
        onClick = { pickerVisible = true },
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md)
            .heightIn(min = MjSizes.preferredTouchTarget),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MjSpacing.md, vertical = MjSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs),
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = label(selected),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            MjIcon(
                glyph = MjIconGlyph.CHEVRON_FORWARD,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (pickerVisible) {
        AlertDialog(
            onDismissRequest = { pickerVisible = false },
            title = { Text(title) },
            text = {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs),
                ) {
                    items(choices, key = itemKey) { choice ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .selectable(
                                    selected = choice == selected,
                                    enabled = enabled,
                                    role = Role.RadioButton,
                                    onClick = {
                                        pickerVisible = false
                                        if (choice != selected) onSelect(choice)
                                    },
                                )
                                .heightIn(min = MjSizes.minimumTouchTarget)
                                .padding(horizontal = MjSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MjSpacing.xs),
                        ) {
                            RadioButton(
                                selected = choice == selected,
                                onClick = null,
                                enabled = enabled,
                            )
                            Text(
                                text = label(choice),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { pickerVisible = false }) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun <T> SegmentedChoiceSection(
    title: String,
    choices: List<T>,
    selected: T?,
    enabled: Boolean,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    summary: String? = null,
    modifier: Modifier = Modifier,
) {
    SettingsCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md),
    ) {
        Column(
            modifier = Modifier.padding(MjSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            summary?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                choices.forEachIndexed { index, choice ->
                    SegmentedButton(
                        selected = choice == selected,
                        onClick = { if (choice != selected) onSelect(choice) },
                        shape = SegmentedButtonDefaults.itemShape(index, choices.size),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = MjSizes.minimumTouchTarget),
                        enabled = enabled,
                        label = {
                            Text(
                                text = label(choice),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun SwitchSection(
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md),
    ) {
        Row(
            modifier = Modifier
                .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onCheckedChange)
                .padding(MjSpacing.md),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MjSpacing.md),
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Switch(checked = checked, onCheckedChange = null, enabled = enabled)
        }
    }
}
