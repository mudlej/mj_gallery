package com.mudlej.mjgallery.feature.settings

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.LinearProgressIndicator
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
                contentPadding = PaddingValues(top = MjSpacing.sm, bottom = MjSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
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
                    when (item.target) {
                        AppearanceTarget.APP_LANGUAGE -> {
                            DialogChoiceSection(
                                title = stringResource(item.titleResource),
                                choices = AppLocale.entries,
                                selected = state.locale,
                                enabled = !state.updateInProgress,
                                itemKey = AppLocale::name,
                                label = {
                                    when (it) {
                                        AppLocale.SYSTEM -> stringResource(R.string.settings_system)
                                        AppLocale.ENGLISH -> stringResource(R.string.settings_english)
                                        AppLocale.ARABIC -> stringResource(R.string.settings_arabic)
                                    }
                                },
                                onSelect = callbacks.onSelectLocale,
                                modifier = targetModifier,
                            )
                        }
                        AppearanceTarget.THEME -> {
                            SegmentedChoiceSection(
                                title = stringResource(item.titleResource),
                                summary = stringResource(item.summaryResource),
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
                                modifier = targetModifier,
                            )
                        }
                        AppearanceTarget.COLOR_PALETTE -> {
                            PaletteChoiceSection(
                                title = stringResource(item.titleResource),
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
                                modifier = targetModifier,
                            )
                        }
                        AppearanceTarget.NAVIGATION_ANIMATIONS -> {
                            SwitchSection(
                                title = stringResource(item.titleResource),
                                summary = stringResource(item.summaryResource),
                                checked = state.navigationAnimations,
                                enabled = !state.updateInProgress,
                                onCheckedChange = callbacks.onSetNavigationAnimations,
                                modifier = targetModifier,
                            )
                        }
                        AppearanceTarget.CONFIRM_TRASH -> Column(targetModifier, verticalArrangement = Arrangement.spacedBy(MjSpacing.sm)) {
                            SwitchSection(
                                title = stringResource(item.titleResource),
                                summary = stringResource(item.summaryResource),
                                checked = state.confirmTrash,
                                enabled = !state.updateInProgress,
                                onCheckedChange = callbacks.onSetConfirmTrash,
                            )
                            SwitchSection(
                                title = stringResource(R.string.settings_ask_share),
                                summary = stringResource(R.string.settings_ask_share_summary),
                                checked = state.askHowToShare,
                                enabled = !state.updateInProgress && !state.askHowToShare,
                                onCheckedChange = callbacks.onSetAskHowToShare,
                            )
                            SwitchSection(
                                title = stringResource(R.string.settings_clean_videos),
                                summary = stringResource(R.string.settings_clean_videos_summary),
                                checked = state.cleanSharedVideos,
                                enabled = !state.updateInProgress,
                                onCheckedChange = callbacks.onSetCleanSharedVideos,
                            )
                        }
                        AppearanceTarget.COMPACT_GRID -> {
                            GridChoiceSection(
                                item, TimelineGridProfile.COMPACT,
                                state.compactTimelineGridColumns, state, targetModifier,
                            ) { callbacks.onSelectTimelineGridColumns(TimelineGridProfile.COMPACT, it) }
                        }
                        AppearanceTarget.EXPANDED_GRID -> {
                            GridChoiceSection(
                                item, TimelineGridProfile.EXPANDED,
                                state.expandedTimelineGridColumns, state, targetModifier,
                            ) { callbacks.onSelectTimelineGridColumns(TimelineGridProfile.EXPANDED, it) }
                        }
                        AppearanceTarget.ALBUM_CONTENT_GRID -> Column(targetModifier) {
                            MediaGridChoiceSection(
                                stringResource(R.string.settings_album_content_compact_grid),
                                state.albumContentGridDensity, state,
                            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.ALBUM_CONTENT, TimelineGridProfile.COMPACT, it) }
                            MediaGridChoiceSection(
                                stringResource(R.string.settings_album_content_expanded_grid),
                                state.expandedAlbumContentGridDensity, state,
                            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.ALBUM_CONTENT, TimelineGridProfile.EXPANDED, it) }
                        }
                        AppearanceTarget.FOLDER_MEDIA_GRID -> Column(targetModifier) {
                            MediaGridChoiceSection(
                                stringResource(R.string.settings_folder_media_compact_grid),
                                state.folderMediaGridDensity, state,
                            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.FOLDER_MEDIA, TimelineGridProfile.COMPACT, it) }
                            MediaGridChoiceSection(
                                stringResource(R.string.settings_folder_media_expanded_grid),
                                state.expandedFolderMediaGridDensity, state,
                            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.FOLDER_MEDIA, TimelineGridProfile.EXPANDED, it) }
                        }
                    }
                }
            }
            if (state.updateInProgress) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter),
                )
            }
            state.failureMessage?.let { message ->
                SettingsCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(MjSpacing.md)
                        .align(Alignment.TopCenter),
                ) {
                    Row(
                        modifier = Modifier.padding(MjSpacing.md),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                    ) {
                        Text(
                            text = message,
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(onClick = callbacks.onRetry) {
                            Text(stringResource(R.string.settings_try_again))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GridChoiceSection(
    item: AppearanceCatalogItem,
    profile: TimelineGridProfile,
    selected: TimelineGridColumnChoice,
    state: AppearanceState,
    modifier: Modifier,
    onSelect: (TimelineGridColumnChoice) -> Unit,
) {
    DialogChoiceSection(
        title = stringResource(item.titleResource),
        choices = TimelineGridColumnChoice.entries.filter { it.isValidFor(profile) },
        selected = selected,
        enabled = !state.updateInProgress,
        itemKey = TimelineGridColumnChoice::name,
        label = { gridChoiceLabel(it) },
        onSelect = onSelect,
        modifier = modifier,
    )
}

@Composable
private fun gridChoiceLabel(choice: TimelineGridColumnChoice): String =
    choice.columns?.let { pluralStringResource(R.plurals.settings_columns, it, it) }
        ?: stringResource(R.string.settings_automatic)

@Composable
private fun MediaGridChoiceSection(
    title: String,
    selected: MediaGridDensity,
    state: AppearanceState,
    onSelect: (MediaGridDensity) -> Unit,
) {
    DialogChoiceSection(
        title = title,
        choices = MediaGridDensity.entries,
        selected = selected,
        enabled = !state.updateInProgress,
        itemKey = MediaGridDensity::name,
        label = { choice ->
            choice.columns?.let { pluralStringResource(R.plurals.settings_columns, it, it) }
                ?: stringResource(R.string.settings_automatic)
        },
        onSelect = onSelect,
    )
}
