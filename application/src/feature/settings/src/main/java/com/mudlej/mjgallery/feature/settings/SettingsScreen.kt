package com.mudlej.mjgallery.feature.settings

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjIcon
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.domain.navigation.SettingsSection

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
    LaunchedEffect(state.section, state.palette) {
        val section = state.section ?: return@LaunchedEffect
        listState.scrollToItem(
            settingsSectionItemIndex(
                section = section,
                includesPinnedPalette = state.palette == SettingsPalette.PINNED,
            ),
        )
        withFrameNanos { }
        when (section) {
            SettingsSection.LANGUAGE -> languageFocusRequester
            SettingsSection.APPEARANCE -> appearanceFocusRequester
            SettingsSection.DIAGNOSTICS -> diagnosticsFocusRequester
        }.requestFocus()
    }
    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.settings_title), callbacks.onBack)
        if (state.updateInProgress) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(top = MjSpacing.sm, bottom = MjSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
            modifier = Modifier.weight(1f),
        ) {
            item {
                ChoiceSection(
                    title = stringResource(R.string.settings_language),
                    summary = stringResource(R.string.settings_language_summary),
                    choices = SettingsLocale.entries,
                    selected = state.locale,
                    enabled = !state.updateInProgress,
                    label = {
                        when (it) {
                            SettingsLocale.SYSTEM -> stringResource(R.string.settings_system)
                            SettingsLocale.ENGLISH -> stringResource(R.string.settings_english)
                            SettingsLocale.ARABIC -> stringResource(R.string.settings_arabic)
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
                ChoiceSection(
                    title = stringResource(R.string.settings_theme),
                    choices = SettingsTheme.entries,
                    selected = state.theme,
                    enabled = !state.updateInProgress,
                    label = {
                        when (it) {
                            SettingsTheme.SYSTEM -> stringResource(R.string.settings_system)
                            SettingsTheme.LIGHT -> stringResource(R.string.settings_light)
                            SettingsTheme.DARK -> stringResource(R.string.settings_dark)
                        }
                    },
                    onSelect = callbacks.onSelectTheme,
                )
            }
            item {
                ChoiceSection(
                    title = stringResource(R.string.settings_palette),
                    choices = SettingsPalette.entries,
                    selected = state.palette,
                    enabled = !state.updateInProgress,
                    label = {
                        when (it) {
                            SettingsPalette.DYNAMIC -> stringResource(R.string.settings_dynamic)
                            SettingsPalette.PINNED -> stringResource(R.string.settings_pinned)
                        }
                    },
                    onSelect = callbacks.onSelectPalette,
                )
            }
            if (state.palette == SettingsPalette.PINNED) {
                item {
                    ChoiceSection(
                        title = stringResource(R.string.settings_pinned_palette),
                        summary = stringResource(R.string.settings_pinned_palette_summary),
                        choices = SettingsPinnedPalette.entries,
                        selected = state.pinnedPalette,
                        enabled = !state.updateInProgress,
                        label = {
                            when (it) {
                                SettingsPinnedPalette.VIOLET -> stringResource(R.string.settings_palette_violet)
                                SettingsPinnedPalette.OCEAN -> stringResource(R.string.settings_palette_ocean)
                                SettingsPinnedPalette.FOREST -> stringResource(R.string.settings_palette_forest)
                                SettingsPinnedPalette.ROSE -> stringResource(R.string.settings_palette_rose)
                            }
                        },
                        onSelect = callbacks.onSelectPinnedPalette,
                    )
                }
            }
            item {
                ChoiceSection(
                    title = stringResource(R.string.settings_effect),
                    summary = stringResource(R.string.settings_effect_summary),
                    choices = SettingsEffect.entries,
                    selected = state.effect,
                    enabled = !state.updateInProgress,
                    label = {
                        when (it) {
                            SettingsEffect.LIVE -> stringResource(R.string.settings_live)
                            SettingsEffect.FROSTED -> stringResource(R.string.settings_frosted)
                        }
                    },
                    onSelect = callbacks.onSelectEffect,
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> ChoiceSection(
    title: String,
    choices: List<T>,
    selected: T?,
    enabled: Boolean,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    summary: String? = null,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(MjSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MjSpacing.xs),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            summary?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(MjSpacing.xs),
                verticalArrangement = Arrangement.spacedBy(MjSpacing.xs),
            ) {
                choices.forEach { choice ->
                    FilterChip(
                        selected = choice == selected,
                        onClick = { if (choice != selected) onSelect(choice) },
                        enabled = enabled,
                        label = { Text(label(choice), maxLines = 2) },
                        modifier = Modifier.heightIn(min = MjSizes.minimumTouchTarget),
                        shape = MaterialTheme.shapes.small,
                        colors = FilterChipDefaults.filterChipColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsLink(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md)
            .heightIn(min = MjSizes.preferredTouchTarget),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MjSpacing.md, vertical = MjSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                summary?.let {
                    Text(
                        it,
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

internal fun settingsSectionItemIndex(
    section: SettingsSection,
    includesPinnedPalette: Boolean,
): Int = when (section) {
    SettingsSection.LANGUAGE -> 0
    SettingsSection.APPEARANCE -> 1
    SettingsSection.DIAGNOSTICS -> if (includesPinnedPalette) 6 else 5
}
