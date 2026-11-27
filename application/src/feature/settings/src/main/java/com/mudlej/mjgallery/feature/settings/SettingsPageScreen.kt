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
import androidx.compose.foundation.lazy.itemsIndexed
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
import com.mudlej.mjgallery.design.mjGroupPosition
import com.mudlej.mjgallery.domain.navigation.SettingTarget
import com.mudlej.mjgallery.preferences.AppLocale
import com.mudlej.mjgallery.preferences.AppPalette
import com.mudlej.mjgallery.preferences.AppTheme
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun SettingsPageScreen(
    state: SettingsPageState,
    callbacks: SettingsPageCallbacks,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val section = SettingsCatalog.page(state.page)
    val items = section.items
    val focusRequesters = remember {
        SettingTarget.entries.associateWith { FocusRequester() }
    }
    val placementEpochs = remember { mutableStateMapOf<SettingTarget, Int>() }
    val windowInfo = LocalWindowInfo.current
    var deepLinkFocusPending by rememberSaveable {
        mutableStateOf(state.target != null)
    }
    val target = state.target
    LaunchedEffect(target, deepLinkFocusPending) {
        if (target == null || !deepLinkFocusPending) return@LaunchedEffect
        val targetIndex = items.indexOfFirst { it.target == target }
        if (targetIndex < 0) return@LaunchedEffect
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
            title = stringResource(section.titleResource),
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
                itemsIndexed(
                    items = items,
                    key = { _, item -> item.target.name },
                ) { index, item ->
                    val targetModifier = Modifier
                        .testTag("setting-${item.target.name}")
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
                    val title = settingGroupTitle(item.target)
                    val startsGroup = index == 0 || title != null
                    val endsGroup = index == items.lastIndex || settingGroupTitle(items[index + 1].target) != null
                    Column(modifier = Modifier.padding(top = if (startsGroup) 0.dp else MjGroupRowGap)) {
                        title?.let { SettingsSectionTitle(stringResource(it), compact = index == 0) }
                        SettingItem(
                            item = item,
                            state = state,
                            callbacks = callbacks,
                            position = mjGroupPosition(joinsPrevious = !startsGroup, joinsNext = !endsGroup),
                            targetModifier = targetModifier,
                        )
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

private fun settingGroupTitle(target: SettingTarget): Int? = when (target) {
    SettingTarget.START_PAGE -> R.string.settings_section_navigation
    SettingTarget.COMPACT_GRID -> R.string.settings_section_timeline
    SettingTarget.ALBUMS_LAYOUT -> R.string.settings_section_collections
    SettingTarget.MEDIA_BADGES -> R.string.settings_section_thumbnails
    SettingTarget.VIDEO_START -> R.string.settings_section_videos
    SettingTarget.DOUBLE_TAP_ZOOM -> R.string.settings_section_photos
    SettingTarget.MEMORY_PHOTO_TIME -> R.string.settings_section_memories
    else -> null
}

private fun MjGroupPosition.head(): MjGroupPosition =
    if (this == MjGroupPosition.FIRST || this == MjGroupPosition.SINGLE) MjGroupPosition.FIRST else MjGroupPosition.MIDDLE

private fun MjGroupPosition.tail(): MjGroupPosition =
    if (this == MjGroupPosition.LAST || this == MjGroupPosition.SINGLE) MjGroupPosition.LAST else MjGroupPosition.MIDDLE

@Composable
private fun SettingItem(
    item: SettingCatalogItem,
    state: SettingsPageState,
    callbacks: SettingsPageCallbacks,
    position: MjGroupPosition,
    targetModifier: Modifier,
) {
    val enabled = !state.updateInProgress
    val rows = Arrangement.spacedBy(MjGroupRowGap)
    when (item.target) {
        SettingTarget.APP_LANGUAGE -> DialogChoiceSection(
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
            position = position,
            modifier = targetModifier,
        )
        SettingTarget.THEME -> ConnectedChoiceSection(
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
            position = position,
            modifier = targetModifier,
        )
        SettingTarget.COLOR_PALETTE -> PaletteChoiceSection(
            title = stringResource(item.titleResource),
            choices = AppPalette.entries,
            selected = state.palette,
            enabled = enabled,
            label = { paletteLabel(it) },
            onSelect = callbacks.onSelectPalette,
            position = position,
            modifier = targetModifier,
        )
        SettingTarget.NAVIGATION_ANIMATIONS -> SwitchSection(
            title = stringResource(item.titleResource),
            summary = stringResource(item.summaryResource),
            checked = state.navigationAnimations,
            enabled = enabled,
            onCheckedChange = callbacks.onSetNavigationAnimations,
            position = position,
            modifier = targetModifier,
        )
        SettingTarget.CONFIRM_TRASH -> SwitchSection(
            title = stringResource(item.titleResource),
            summary = stringResource(item.summaryResource),
            checked = state.confirmTrash,
            enabled = enabled,
            onCheckedChange = callbacks.onSetConfirmTrash,
            position = position,
            modifier = targetModifier,
        )
        SettingTarget.ASK_HOW_TO_SHARE -> SwitchSection(
            title = stringResource(item.titleResource),
            summary = stringResource(item.summaryResource),
            checked = state.askHowToShare,
            enabled = enabled && !state.askHowToShare,
            onCheckedChange = callbacks.onSetAskHowToShare,
            position = position,
            modifier = targetModifier,
        )
        SettingTarget.CLEAN_SHARED_VIDEOS -> SwitchSection(
            title = stringResource(item.titleResource),
            summary = stringResource(item.summaryResource),
            checked = state.cleanSharedVideos,
            enabled = enabled,
            onCheckedChange = callbacks.onSetCleanSharedVideos,
            position = position,
            modifier = targetModifier,
        )
        SettingTarget.ROOT_SWIPE,
        SettingTarget.MEDIA_BADGES,
        SettingTarget.LAST_VIEWED_LABEL,
        SettingTarget.ALBUM_JUMP_BACK,
        SettingTarget.VIDEO_KEEP_SCREEN_ON,
        SettingTarget.ANIMATED_AUTOPLAY,
        SettingTarget.VIEWER_SYSTEM_BARS,
        SettingTarget.MEMORY_VIDEOS_MUTED,
        -> {
            val toggle = requireNotNull(item.target.toggle)
            SwitchSection(
                title = stringResource(item.titleResource),
                summary = stringResource(item.summaryResource),
                checked = state.toggles[toggle] ?: toggle.default,
                enabled = enabled,
                onCheckedChange = { callbacks.onSetToggle(toggle, it) },
                position = position,
                modifier = targetModifier,
            )
        }
        SettingTarget.START_PAGE,
        SettingTarget.VIDEO_START,
        SettingTarget.VIDEO_RESUME,
        SettingTarget.SEEK_STEP,
        SettingTarget.DOUBLE_TAP_ZOOM,
        SettingTarget.MEMORY_PHOTO_TIME,
        -> {
            val choice = requireNotNull(item.target.choice)
            DialogChoiceSection(
                title = stringResource(item.titleResource),
                choices = choice.options,
                selected = state.choices[choice] ?: choice.default,
                enabled = enabled,
                itemKey = { it.name },
                label = { stringResource(choiceLabel(it)) },
                onSelect = { callbacks.onSelectChoice(choice, it) },
                position = position,
                modifier = targetModifier,
            )
        }
        SettingTarget.ALBUMS_LAYOUT -> DialogChoiceSection(
            title = stringResource(item.titleResource),
            choices = CollectionLayout.entries,
            selected = state.albumsLayout,
            enabled = enabled,
            itemKey = CollectionLayout::name,
            label = {
                stringResource(
                    if (it == CollectionLayout.GRID) R.string.settings_layout_grid else R.string.settings_layout_list,
                )
            },
            onSelect = callbacks.onSelectAlbumsLayout,
            position = position,
            modifier = targetModifier,
        )
        SettingTarget.ALBUMS_GRID -> Column(targetModifier, verticalArrangement = rows) {
            MediaGridChoiceSection(
                stringResource(R.string.settings_albums_compact_grid),
                state.albumsGridDensity, enabled, position.head(),
            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.ALBUMS, TimelineGridProfile.COMPACT, it) }
            MediaGridChoiceSection(
                stringResource(R.string.settings_albums_expanded_grid),
                state.expandedAlbumsGridDensity, enabled, position.tail(),
            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.ALBUMS, TimelineGridProfile.EXPANDED, it) }
        }
        SettingTarget.COMPACT_GRID -> GridChoiceSection(
            item, TimelineGridProfile.COMPACT, state.compactTimelineGridColumns,
            enabled, position, targetModifier,
        ) { callbacks.onSelectTimelineGridColumns(TimelineGridProfile.COMPACT, it) }
        SettingTarget.EXPANDED_GRID -> GridChoiceSection(
            item, TimelineGridProfile.EXPANDED, state.expandedTimelineGridColumns,
            enabled, position, targetModifier,
        ) { callbacks.onSelectTimelineGridColumns(TimelineGridProfile.EXPANDED, it) }
        SettingTarget.ALBUM_CONTENT_GRID -> Column(targetModifier, verticalArrangement = rows) {
            MediaGridChoiceSection(
                stringResource(R.string.settings_album_content_compact_grid),
                state.albumContentGridDensity, enabled, position.head(),
            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.ALBUM_CONTENT, TimelineGridProfile.COMPACT, it) }
            MediaGridChoiceSection(
                stringResource(R.string.settings_album_content_expanded_grid),
                state.expandedAlbumContentGridDensity, enabled, position.tail(),
            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.ALBUM_CONTENT, TimelineGridProfile.EXPANDED, it) }
        }
        SettingTarget.FOLDER_MEDIA_GRID -> Column(targetModifier, verticalArrangement = rows) {
            MediaGridChoiceSection(
                stringResource(R.string.settings_folder_media_compact_grid),
                state.folderMediaGridDensity, enabled, position.head(),
            ) { callbacks.onSelectMediaGridDensity(MediaGridSurface.FOLDER_MEDIA, TimelineGridProfile.COMPACT, it) }
            MediaGridChoiceSection(
                stringResource(R.string.settings_folder_media_expanded_grid),
                state.expandedFolderMediaGridDensity, enabled, position.tail(),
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
    item: SettingCatalogItem,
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
