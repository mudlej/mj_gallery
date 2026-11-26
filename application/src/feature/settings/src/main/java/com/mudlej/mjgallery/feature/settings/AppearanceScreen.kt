package com.mudlej.mjgallery.feature.settings

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjGroupPosition
import com.mudlej.mjgallery.design.MjGroupRowGap
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.domain.navigation.AppearanceTarget
import com.mudlej.mjgallery.preferences.AppLocale
import com.mudlej.mjgallery.preferences.AppPalette
import com.mudlej.mjgallery.preferences.AppTheme
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun AppearanceScreen(
    state: AppearanceState,
    callbacks: AppearanceCallbacks,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val focusRequesters = remember {
        AppearanceTarget.entries.associateWith { FocusRequester() }
    }
    val placementEpochs = remember { mutableStateMapOf<AppearanceTarget, Int>() }
    val windowInfo = LocalWindowInfo.current
    var deepLinkFocusPending by rememberSaveable {
        mutableStateOf(state.target != null)
    }
    val target = state.target
    LaunchedEffect(target, deepLinkFocusPending) {
        if (target == null || !deepLinkFocusPending) return@LaunchedEffect
        val targetIndex = SettingsCatalog.appearanceItems.indexOfFirst { it.target == target }
        require(targetIndex >= 0)
        listState.scrollToItem(targetIndex)
        snapshotFlow {
            Triple(
                placementEpochs[target] ?: 0,
                windowInfo.isWindowFocused,
                deepLinkFocusPending,
            )
        }.collect { (placementEpoch, windowFocused, pending) ->
            if (pending && placementEpoch > 0 && windowFocused) {
                focusRequesters.getValue(target).requestFocus()
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(
            title = stringResource(SettingsCatalog.sections.first().titleResource),
            onBack = callbacks.onBack,
        )
        if (state.loading) {
            MjLoadingState(
                status = stringResource(R.string.settings_loading_preferences),
                modifier = Modifier.fillMaxSize(),
            )
            return@Column
        }
        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                contentPadding = SettingsPagePadding,
                modifier = Modifier.fillMaxSize(),
            ) {
                items(
                    items = SettingsCatalog.appearanceItems,
                    key = { it.target.name },
                ) { item ->
                    val targetModifier = Modifier
                        .testTag("appearance-${item.target.name}")
                        .onGloballyPositioned {
                            placementEpochs[item.target] =
                                (placementEpochs[item.target] ?: 0) + 1
                        }
                        .onFocusChanged { focusState ->
                            if (
                                focusState.isFocused &&
                                state.target == item.target &&
                                deepLinkFocusPending
                            ) {
                                deepLinkFocusPending = false
                            }
                        }
                        .focusRequester(focusRequesters.getValue(item.target))
                        .focusable()
                    val section = appearanceSectionTitle(item.target)
                    Column(
                        modifier = Modifier.padding(
                            top = if (section == null && item.target != AppearanceTarget.APP_LANGUAGE) MjGroupRowGap else 0.dp,
                        ),
                    ) {
                        section?.let { SettingsSectionTitle(stringResource(it)) }
                        AppearanceItem(item, state, callbacks, targetModifier)
                    }
                }
            }
            if (state.updateInProgress) {
                LinearWavyProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = MjSpacing.md)
                        .align(Alignment.TopCenter),
                )
            }
            state.failureMessage?.let { message ->
                SettingsPanel(
                    modifier = Modifier
                        .padding(MjSpacing.md)
                        .align(Alignment.TopCenter),
                    container = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                    ) {
                        Text(
                            text = message,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = callbacks.onRetry,
                            shapes = ButtonDefaults.shapes(),
                            colors = ButtonDefaults.textButtonColors(
                                contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            ),
                        ) {
                            Text(stringResource(R.string.settings_try_again))
                        }
                    }
                }
            }
        }
    }
}

private fun appearanceSectionTitle(target: AppearanceTarget): Int? = when (target) {
    AppearanceTarget.NAVIGATION_ANIMATIONS -> R.string.settings_section_behavior
    AppearanceTarget.COMPACT_GRID -> R.string.settings_section_grids
    else -> null
}

@Composable
private fun AppearanceItem(
    item: AppearanceCatalogItem,
    state: AppearanceState,
    callbacks: AppearanceCallbacks,
    targetModifier: Modifier,
) {
    val enabled = !state.updateInProgress
    val rows = Arrangement.spacedBy(MjGroupRowGap)
    when (item.target) {
        AppearanceTarget.APP_LANGUAGE -> DialogChoiceSection(
            title = stringResource(item.titleResource),
            choices = AppLocale.entries,
            selected = state.locale,
            enabled = enabled,
            itemKey = AppLocale::name,
            label = {
                when (it) {
                    AppLocale.SYSTEM -> stringResource(R.string.settings_system)
                    AppLocale.ENGLISH -> stringResource(R.string.settings_english)
                    AppLocale.ARABIC -> stringResource(R.string.settings_arabic)
                }
            },
            onSelect = callbacks.onSelectLocale,
            position = MjGroupPosition.FIRST,
            modifier = targetModifier,
        )
        AppearanceTarget.THEME -> ConnectedChoiceSection(
            title = stringResource(item.titleResource),
            summary = stringResource(item.summaryResource),
            choices = AppTheme.entries,
            selected = state.theme,
            enabled = enabled,
            label = {
                when (it) {
                    AppTheme.SYSTEM -> stringResource(R.string.settings_system)
                    AppTheme.LIGHT -> stringResource(R.string.settings_light)
                    AppTheme.DARK -> stringResource(R.string.settings_dark)
                }
            },
            onSelect = callbacks.onSelectTheme,
            position = MjGroupPosition.MIDDLE,
            modifier = targetModifier,
        )
        AppearanceTarget.COLOR_PALETTE -> PaletteChoiceSection(
            title = stringResource(item.titleResource),
            choices = AppPalette.entries,
            selected = state.palette,
            enabled = enabled,
            label = { paletteLabel(it) },
            onSelect = callbacks.onSelectPalette,
            position = MjGroupPosition.LAST,
            modifier = targetModifier,
        )
        AppearanceTarget.NAVIGATION_ANIMATIONS -> SwitchSection(
            title = stringResource(item.titleResource),
            summary = stringResource(item.summaryResource),
            checked = state.navigationAnimations,
            enabled = enabled,
            onCheckedChange = callbacks.onSetNavigationAnimations,
            position = MjGroupPosition.FIRST,
            modifier = targetModifier,
        )
        AppearanceTarget.CONFIRM_TRASH -> Column(targetModifier, verticalArrangement = rows) {
            SwitchSection(
                title = stringResource(item.titleResource),
                summary = stringResource(item.summaryResource),
                checked = state.confirmTrash,
                enabled = enabled,
                onCheckedChange = callbacks.onSetConfirmTrash,
                position = MjGroupPosition.MIDDLE,
            )
            SwitchSection(
                title = stringResource(R.string.settings_ask_share),
                summary = stringResource(R.string.settings_ask_share_summary),
                checked = state.askHowToShare,
                enabled = enabled && !state.askHowToShare,
                onCheckedChange = callbacks.onSetAskHowToShare,
                position = MjGroupPosition.MIDDLE,
            )
            SwitchSection(
                title = stringResource(R.string.settings_clean_videos),
                summary = stringResource(R.string.settings_clean_videos_summary),
                checked = state.cleanSharedVideos,
                enabled = enabled,
                onCheckedChange = callbacks.onSetCleanSharedVideos,
                position = MjGroupPosition.LAST,
            )
        }
        AppearanceTarget.COMPACT_GRID -> GridChoiceSection(
            item, TimelineGridProfile.COMPACT, state.compactTimelineGridColumns,
            enabled, MjGroupPosition.FIRST, targetModifier,
        ) { callbacks.onSelectTimelineGridColumns(TimelineGridProfile.COMPACT, it) }
        AppearanceTarget.EXPANDED_GRID -> GridChoiceSection(
            item, TimelineGridProfile.EXPANDED, state.expandedTimelineGridColumns,
            enabled, MjGroupPosition.MIDDLE, targetModifier,
        ) { callbacks.onSelectTimelineGridColumns(TimelineGridProfile.EXPANDED, it) }
        AppearanceTarget.ALBUM_CONTENT_GRID -> Column(targetModifier, verticalArrangement = rows) {
            MediaGridChoiceSection(
                stringResource(R.string.settings_album_content_compact_grid),
                state.albumContentGridDensity, enabled, MjGroupPosition.MIDDLE,
            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.ALBUM_CONTENT, TimelineGridProfile.COMPACT, it) }
            MediaGridChoiceSection(
                stringResource(R.string.settings_album_content_expanded_grid),
                state.expandedAlbumContentGridDensity, enabled, MjGroupPosition.MIDDLE,
            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.ALBUM_CONTENT, TimelineGridProfile.EXPANDED, it) }
        }
        AppearanceTarget.FOLDER_MEDIA_GRID -> Column(targetModifier, verticalArrangement = rows) {
            MediaGridChoiceSection(
                stringResource(R.string.settings_folder_media_compact_grid),
                state.folderMediaGridDensity, enabled, MjGroupPosition.MIDDLE,
            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.FOLDER_MEDIA, TimelineGridProfile.COMPACT, it) }
            MediaGridChoiceSection(
                stringResource(R.string.settings_folder_media_expanded_grid),
                state.expandedFolderMediaGridDensity, enabled, MjGroupPosition.LAST,
            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.FOLDER_MEDIA, TimelineGridProfile.EXPANDED, it) }
        }
    }
}

@Composable
private fun paletteLabel(palette: AppPalette): String = stringResource(
    when (palette) {
        AppPalette.DYNAMIC -> R.string.settings_dynamic
        AppPalette.VIOLET -> R.string.settings_palette_violet
        AppPalette.INDIGO -> R.string.settings_palette_indigo
        AppPalette.BLUE -> R.string.settings_palette_blue
        AppPalette.OCEAN -> R.string.settings_palette_ocean
        AppPalette.TEAL -> R.string.settings_palette_teal
        AppPalette.FOREST -> R.string.settings_palette_forest
        AppPalette.LIME -> R.string.settings_palette_lime
        AppPalette.AMBER -> R.string.settings_palette_amber
        AppPalette.ORANGE -> R.string.settings_palette_orange
        AppPalette.RED -> R.string.settings_palette_red
        AppPalette.ROSE -> R.string.settings_palette_rose
    },
)

@Composable
private fun GridChoiceSection(
    item: AppearanceCatalogItem,
    profile: TimelineGridProfile,
    selected: TimelineGridColumnChoice,
    enabled: Boolean,
    position: MjGroupPosition,
    modifier: Modifier,
    onSelect: (TimelineGridColumnChoice) -> Unit,
) {
    DialogChoiceSection(
        title = stringResource(item.titleResource),
        choices = TimelineGridColumnChoice.entries.filter { it.isValidFor(profile) },
        selected = selected,
        enabled = enabled,
        itemKey = TimelineGridColumnChoice::name,
        label = { choice -> columnsLabel(choice.columns) },
        onSelect = onSelect,
        position = position,
        modifier = modifier,
    )
}

@Composable
private fun MediaGridChoiceSection(
    title: String,
    selected: MediaGridDensity,
    enabled: Boolean,
    position: MjGroupPosition,
    onSelect: (MediaGridDensity) -> Unit,
) {
    DialogChoiceSection(
        title = title,
        choices = MediaGridDensity.entries,
        selected = selected,
        enabled = enabled,
        itemKey = MediaGridDensity::name,
        label = { choice -> columnsLabel(choice.columns) },
        onSelect = onSelect,
        position = position,
    )
}

@Composable
private fun columnsLabel(columns: Int?): String =
    columns?.let { pluralStringResource(R.plurals.settings_columns, it, it) }
        ?: stringResource(R.string.settings_automatic)
