package com.mudlej.mjgallery.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.mudlej.mjgallery.design.MjIcon
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.domain.navigation.SettingsSection
import com.mudlej.mjgallery.domain.preferences.AppLocale
import com.mudlej.mjgallery.domain.preferences.AppPalette
import com.mudlej.mjgallery.domain.preferences.AppTheme

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    state: SettingsState,
    callbacks: SettingsCallbacks,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val languageFocusRequester = remember { FocusRequester() }
    val appearanceFocusRequester = remember { FocusRequester() }
    val diagnosticsFocusRequester = remember { FocusRequester() }
    LaunchedEffect(state.section) {
        val section = state.section ?: return@LaunchedEffect
        listState.scrollToItem(settingsSectionItemIndex(section))
        withFrameNanos { }
        when (section) {
            SettingsSection.LANGUAGE -> languageFocusRequester
            SettingsSection.APPEARANCE -> appearanceFocusRequester
            SettingsSection.DIAGNOSTICS -> diagnosticsFocusRequester
        }.requestFocus()
    }
    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.settings_title), callbacks.onBack)
        Box(modifier = Modifier.weight(1f)) {
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = MjSpacing.sm, bottom = MjSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                modifier = Modifier.fillMaxSize(),
        ) {
            item {
                LanguageChoiceSection(
                    title = stringResource(R.string.settings_language),
                    choices = AppLocale.entries,
                    selected = state.locale,
                    enabled = !state.updateInProgress,
                    label = {
                        when (it) {
                            AppLocale.SYSTEM -> stringResource(R.string.settings_system)
                            AppLocale.ENGLISH -> stringResource(R.string.settings_english)
                            AppLocale.ARABIC -> stringResource(R.string.settings_arabic)
                        }
                    },
                    onSelect = callbacks.onSelectLocale,
                    modifier = Modifier.focusRequester(languageFocusRequester).focusable(),
                )
            }
            item {
                SectionHeading(
                    title = stringResource(R.string.settings_appearance),
                    modifier = Modifier.focusRequester(appearanceFocusRequester).focusable(),
                )
            }
            item {
                SegmentedChoiceSection(
                    title = stringResource(R.string.settings_theme),
                    choices = AppTheme.entries,
                    selected = state.theme,
                    enabled = !state.updateInProgress,
                    label = {
                        when (it) {
                            AppTheme.SYSTEM -> stringResource(R.string.settings_system)
                            AppTheme.LIGHT -> stringResource(R.string.settings_light)
                            AppTheme.DARK -> stringResource(R.string.settings_dark)
                        }
                    },
                    onSelect = callbacks.onSelectTheme,
                )
            }
            item {
                PaletteChoiceSection(
                    title = stringResource(R.string.settings_palette),
                    choices = AppPalette.entries,
                    selected = state.palette,
                    enabled = !state.updateInProgress,
                    label = {
                        when (it) {
                            AppPalette.DYNAMIC -> stringResource(R.string.settings_dynamic)
                            AppPalette.VIOLET -> stringResource(R.string.settings_palette_violet)
                            AppPalette.INDIGO -> stringResource(R.string.settings_palette_indigo)
                            AppPalette.BLUE -> stringResource(R.string.settings_palette_blue)
                            AppPalette.OCEAN -> stringResource(R.string.settings_palette_ocean)
                            AppPalette.TEAL -> stringResource(R.string.settings_palette_teal)
                            AppPalette.FOREST -> stringResource(R.string.settings_palette_forest)
                            AppPalette.LIME -> stringResource(R.string.settings_palette_lime)
                            AppPalette.AMBER -> stringResource(R.string.settings_palette_amber)
                            AppPalette.ORANGE -> stringResource(R.string.settings_palette_orange)
                            AppPalette.RED -> stringResource(R.string.settings_palette_red)
                            AppPalette.ROSE -> stringResource(R.string.settings_palette_rose)
                        }
                    },
                    onSelect = callbacks.onSelectPalette,
                )
            }
            item {
                SettingsLink(
                    title = stringResource(R.string.settings_diagnostics),
                    onClick = callbacks.onOpenDiagnostics,
                    modifier = Modifier.focusRequester(diagnosticsFocusRequester),
                )
            }
            item {
                SettingsLink(
                    title = stringResource(R.string.settings_about),
                    summary = stringResource(R.string.settings_about_summary),
                    onClick = callbacks.onOpenAbout,
                )
            }
        }
            if (state.updateInProgress) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter),
                )
            }
        }
    }
}

@Composable
internal fun SettingsHeader(title: String, onBack: (() -> Unit)? = null) {
    MjTopAppBar(
        title = title,
        navigation = onBack?.let { navigateBack ->
            {
                MjTopAppBarIconButton(
                    glyph = MjIconGlyph.BACK,
                    contentDescription = stringResource(R.string.settings_back),
                    onClick = navigateBack,
                )
            }
        },
    )
}

@Composable
internal fun SettingsCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        content = content,
    )
}

@Composable
internal fun SettingsActionCard(
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        content = content,
    )
}

@Composable
private fun SectionHeading(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = MjSpacing.lg, end = MjSpacing.lg, top = MjSpacing.sm, bottom = 0.dp)
            .semantics { heading() },
    )
}

@Composable
private fun LanguageChoiceSection(
    title: String,
    choices: List<AppLocale>,
    selected: AppLocale,
    enabled: Boolean,
    label: @Composable (AppLocale) -> String,
    onSelect: (AppLocale) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pickerVisible by rememberSaveable { mutableStateOf(false) }
    SettingsActionCard(
        onClick = { pickerVisible = true },
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md),
    ) {
        Column(
            modifier = Modifier.padding(MjSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MjSpacing.xs),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = MjSizes.minimumTouchTarget),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = label(selected),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.weight(1f),
                )
                MjIcon(
                    glyph = MjIconGlyph.CHEVRON_FORWARD,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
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
                    items(choices, key = AppLocale::name) { choice ->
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
private fun <T> SegmentedChoiceSection(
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaletteChoiceSection(
    title: String,
    choices: List<AppPalette>,
    selected: AppPalette?,
    enabled: Boolean,
    label: @Composable (AppPalette) -> String,
    onSelect: (AppPalette) -> Unit,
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
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val columnCount = paletteColumnCount(maxWidth.value)
                val gap = MjSpacing.xs
                val optionWidth = (maxWidth - gap * columnCount) / columnCount
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    maxItemsInEachRow = columnCount,
                    horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.xs),
                ) {
                    choices.forEach { choice ->
                        PaletteOption(
                            palette = choice,
                            label = label(choice),
                            selected = choice == selected,
                            enabled = enabled,
                            onSelect = { if (choice != selected) onSelect(choice) },
                            modifier = Modifier.width(optionWidth),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PaletteOption(
    palette: AppPalette,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .heightIn(min = MjSizes.minimumTouchTarget + MjSpacing.md)
            .clip(MaterialTheme.shapes.medium)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .padding(horizontal = MjSpacing.xxs, vertical = MjSpacing.xxs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(0.dp, Alignment.CenterVertically),
    ) {
        Box(
            modifier = Modifier.size(40.dp),
            contentAlignment = Alignment.Center,
        ) {
            PaletteSwatch(palette)
            if (selected) {
                Surface(
                    modifier = Modifier
                        .size(16.dp)
                        .align(Alignment.TopEnd),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(2.dp),
                    )
                }
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

internal fun paletteColumnCount(availableWidthDp: Float): Int = when {
    availableWidthDp >= 720f -> 6
    availableWidthDp >= 480f -> 5
    availableWidthDp >= 280f -> 4
    else -> 3
}

@Composable
private fun SettingsLink(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
) {
    SettingsActionCard(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md)
            .heightIn(min = MjSizes.preferredTouchTarget),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MjSpacing.md, vertical = MjSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                summary?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            MjIcon(
                glyph = MjIconGlyph.CHEVRON_FORWARD,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun PaletteSwatch(palette: AppPalette) {
    if (palette == AppPalette.DYNAMIC) {
        Icon(
            imageVector = Icons.Outlined.Palette,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(28.dp),
        )
        return
    }
    Box(
        modifier = Modifier
            .size(32.dp)
            .background(
                color = Color(requireNotNull(palettePreviewArgb(palette))),
                shape = CircleShape,
            ),
    )
}


internal fun palettePreviewArgb(palette: AppPalette): Long? = when (palette) {
    AppPalette.DYNAMIC -> null
    AppPalette.VIOLET -> 0xFF6750A4
    AppPalette.INDIGO -> 0xFF3F51B5
    AppPalette.BLUE -> 0xFF1A73E8
    AppPalette.OCEAN -> 0xFF006874
    AppPalette.TEAL -> 0xFF006B5F
    AppPalette.FOREST -> 0xFF386A20
    AppPalette.LIME -> 0xFF586500
    AppPalette.AMBER -> 0xFF7D5700
    AppPalette.ORANGE -> 0xFF8C4A00
    AppPalette.RED -> 0xFFB3261E
    AppPalette.ROSE -> 0xFF984061
}

internal fun settingsSectionItemIndex(section: SettingsSection): Int = when (section) {
    SettingsSection.LANGUAGE -> 0
    SettingsSection.APPEARANCE -> 1
    SettingsSection.DIAGNOSTICS -> 4
}
