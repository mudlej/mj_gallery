package com.mudlej.mjgallery.feature.browse

import android.text.BidiFormatter
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material3.Icon
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjPermissionState
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton

@Composable
fun <K : Any> BrowseScreen(
    state: BrowseState<K>,
    callbacks: BrowseCallbacks<K>,
    modifier: Modifier = Modifier,
    layoutRegions: List<MjRootLayoutRegion> = emptyList(),
) {
    MjRegionAwareRootLayout(
        layoutRegions = layoutRegions,
        ready = state.content is BrowseContent.Ready,
        modifier = modifier,
        header = { BrowseTopBar(state, callbacks) },
    ) { regionIndex, regionCount, bottomOverlayClearanceDp, regionModifier ->
        BrowseBody(
            state,
            callbacks,
            regionIndex,
            regionCount,
            bottomOverlayClearanceDp,
            regionModifier,
        )
    }
}

@Composable
private fun <K : Any> BrowseBody(
    state: BrowseState<K>,
    callbacks: BrowseCallbacks<K>,
    regionIndex: Int,
    regionCount: Int,
    bottomOverlayClearanceDp: Float,
    modifier: Modifier,
) {
    when (val content = state.content) {
        BrowseContent.AuthorityUnavailable -> Unit
        is BrowseContent.Loading -> MjLoadingState(
            status = isolate(content.status),
            progress = content.progress,
            onCancel = callbacks.onCancelLoading.takeIf { content.cancellable },
            modifier = modifier,
        )
        is BrowseContent.Empty -> BrowseEmpty(content.reason, callbacks, modifier)
        is BrowseContent.PermissionRequired -> MjPermissionState(
            scope = content.scope,
            onRequestAccess = callbacks.onRequestPermission,
            modifier = modifier,
        )
        is BrowseContent.Error -> MjErrorState(
            message = isolate(content.message),
            onRetry = callbacks.onRetry,
            modifier = modifier,
        )
        is BrowseContent.Ready -> {
            val visibleSections = remember(content.sections, regionIndex, regionCount) {
                content.sections.forRegion(regionIndex, regionCount)
            }
            BrowseReady(
                state = state,
                sections = visibleSections,
                allSections = content.sections,
                callbacks = callbacks,
                bottomOverlayClearanceDp = bottomOverlayClearanceDp,
                modifier = modifier,
            )
        }
    }
}

@Composable
private fun <K : Any> BrowseTopBar(
    state: BrowseState<K>,
    callbacks: BrowseCallbacks<K>,
    modifier: Modifier = Modifier,
) {
    val actionsEnabled = state.content is BrowseContent.Ready
    MjTopAppBar(
        title = stringResource(state.root.titleResource),
        modifier = modifier,
        actions = {
            MjTopAppBarIconButton(
                glyph = MjIconGlyph.SEARCH,
                contentDescription = stringResource(R.string.browse_search),
                onClick = callbacks.onSearch,
                enabled = actionsEnabled,
            )
            MjTopAppBarIconButton(
                glyph = if (state.layout == BrowseLayout.GRID) MjIconGlyph.LIST else MjIconGlyph.GRID,
                contentDescription = stringResource(
                    if (state.layout == BrowseLayout.GRID) R.string.browse_show_list else R.string.browse_show_grid,
                ),
                onClick = callbacks.onToggleLayout,
                enabled = actionsEnabled,
            )
            MjTopAppBarIconButton(
                glyph = MjIconGlyph.SORT,
                contentDescription = stringResource(R.string.browse_sort_group),
                onClick = callbacks.onSortOrGroup,
                enabled = actionsEnabled,
            )
            if (state.root == BrowseRoot.TIMELINE) {
                MjTopAppBarIconButton(
                    glyph = MjIconGlyph.FAVORITE,
                    contentDescription = stringResource(
                        if (state.favoritesOnly) R.string.browse_all_media else R.string.browse_favorites,
                    ),
                    onClick = callbacks.onToggleFavoritesFilter,
                    enabled = actionsEnabled,
                    selected = state.favoritesOnly,
                )
            }
            MjTopAppBarIconButton(
                glyph = MjIconGlyph.SETTINGS,
                contentDescription = stringResource(com.mudlej.mjgallery.design.R.string.design_settings),
                onClick = callbacks.onOpenSettings,
            )
        },
    )
}


private val BrowseRoot.titleResource: Int
    get() = when (this) {
        BrowseRoot.TIMELINE -> R.string.browse_title_timeline
        BrowseRoot.ALBUMS -> R.string.browse_title_albums
        BrowseRoot.FOLDERS -> R.string.browse_title_folders
        BrowseRoot.TRASH -> R.string.browse_title_trash
    }
@Composable
private fun <K : Any> BrowseReady(
    state: BrowseState<K>,
    sections: List<BrowseSection<K>>,
    allSections: List<BrowseSection<K>>,
    callbacks: BrowseCallbacks<K>,
    bottomOverlayClearanceDp: Float,
    modifier: Modifier,
) {
    val bottomPadding = bottomOverlayClearanceDp.dp
    val focusRequesters = remember(sections) {
        buildMap {
            sections.forEach { section ->
                section.entries.forEach { entry -> put(entry.stableId, FocusRequester()) }
            }
        }
    }
    val globalOrdinals = remember(allSections) {
        buildMap {
            var ordinal = 0
            allSections.forEach { section ->
                section.entries.forEach { entry ->
                    put(entry.stableId, ordinal)
                    ordinal += 1
                }
            }
        }
    }
    val resolvedFocus = resolveBrowseFocusAnchor(state.focusAnchor, allSections)
    val visibleFocus = resolvedFocus?.takeIf { it.stableId in focusRequesters }
    val focusTargetIndex = visibleFocus?.let { browseLazyItemIndex(sections, it.stableId) }
    val focusRequester = visibleFocus?.let { focusRequesters.getValue(it.stableId) }
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    val inputModeManager = LocalInputModeManager.current
    LaunchedEffect(state.layout, visibleFocus, focusTargetIndex, focusRequester) {
        if (focusRequester != null && focusTargetIndex != null) {
            when (state.layout) {
                BrowseLayout.GRID -> gridState.scrollToItem(focusTargetIndex)
                BrowseLayout.LIST -> listState.scrollToItem(focusTargetIndex)
            }
            withFrameNanos { }
            inputModeManager.requestInputMode(InputMode.Keyboard)
            focusRequester.requestFocus()
        }
    }
    BoxWithConstraints(modifier = modifier) {
        val maximumTouchSafeColumns =
            (maxWidth.value / MjSizes.minimumTouchTarget.value).toInt().coerceAtLeast(1)
        if (state.layout == BrowseLayout.GRID) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(state.gridColumns.coerceAtMost(maximumTouchSafeColumns)),
                state = gridState,
                contentPadding = PaddingValues(
                    start = MjSpacing.xxs,
                    top = MjSpacing.xs,
                    end = MjSpacing.xxs,
                    bottom = bottomPadding,
                ),
                horizontalArrangement = Arrangement.spacedBy(MjSizes.gridGap),
                verticalArrangement = Arrangement.spacedBy(MjSizes.gridGap),
            ) {
                sections.forEach { section ->
                    item(key = "heading:${section.stableId}", span = { GridItemSpan(maxLineSpan) }) {
                        SectionHeading(section)
                    }
                    section.entries.forEach { entry ->
                        val entryOrdinal = globalOrdinals.getValue(entry.stableId)
                        item(key = entry.stableId) {
                            BrowseGridEntry(
                                entry = entry,
                                ordinal = entryOrdinal,
                                focusRequester = focusRequesters.getValue(entry.stableId),
                                callbacks = callbacks,
                            )
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(bottom = bottomPadding),
            ) {
                sections.forEach { section ->
                    item(key = "heading:${section.stableId}") { SectionHeading(section) }
                    section.entries.forEach { entry ->
                        val entryOrdinal = globalOrdinals.getValue(entry.stableId)
                        item(key = entry.stableId) {
                            BrowseListEntry(
                                entry = entry,
                                ordinal = entryOrdinal,
                                focusRequester = focusRequesters.getValue(entry.stableId),
                                callbacks = callbacks,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun <K : Any> browseLazyItemIndex(
    sections: List<BrowseSection<K>>,
    stableId: String,
): Int? {
    var lazyIndex = 0
    sections.forEach { section ->
        lazyIndex += 1
        section.entries.forEach { entry ->
            if (entry.stableId == stableId) return lazyIndex
            lazyIndex += 1
        }
    }
    return null
}

private fun <K : Any> List<BrowseSection<K>>.forRegion(
    regionIndex: Int,
    regionCount: Int,
): List<BrowseSection<K>> {
    var ordinal = 0
    return mapNotNull { section ->
        val entries = section.entries.filter {
            val include = ordinal % regionCount == regionIndex
            ordinal += 1
            include
        }
        section.copy(entries = entries).takeIf { entries.isNotEmpty() }
    }
}

@Composable
private fun <K : Any> SectionHeading(section: BrowseSection<K>) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = MjSpacing.md, vertical = MjSpacing.sm).semantics { heading() },
    ) {
        Text(isolate(section.heading), style = MaterialTheme.typography.titleMedium)
        section.context?.let {
            Text(isolate(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun <K : Any> BrowseGridEntry(
    entry: BrowseEntry<K>,
    ordinal: Int,
    focusRequester: FocusRequester,
    callbacks: BrowseCallbacks<K>,
) {
    val selectionActionLabel = when (entry) {
        is BrowseEntry.Media -> stringResource(
            if (entry.selected) R.string.browse_deselect_media else R.string.browse_select_media,
        )
        is BrowseEntry.Collection -> null
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .browseEntryInteraction(entry, ordinal, focusRequester, callbacks, selectionActionLabel),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column {
            Preview(entry, Modifier.fillMaxWidth().aspectRatio(1f))
            EntryText(entry, Modifier.padding(MjSpacing.xs))
            if (entry is BrowseEntry.Media) {
                Checkbox(
                    checked = entry.selected,
                    onCheckedChange = { callbacks.onToggleMediaSelection(entry.mediaKey) },
                    modifier = Modifier
                        .align(Alignment.End)
                        .size(MjSizes.minimumTouchTarget)
                        .clearAndSetSemantics {},
                )
            }
        }
    }
}

@Composable
private fun <K : Any> BrowseListEntry(
    entry: BrowseEntry<K>,
    ordinal: Int,
    focusRequester: FocusRequester,
    callbacks: BrowseCallbacks<K>,
) {
    val selectionActionLabel = when (entry) {
        is BrowseEntry.Media -> stringResource(
            if (entry.selected) R.string.browse_deselect_media else R.string.browse_select_media,
        )
        is BrowseEntry.Collection -> null
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MjSizes.preferredTouchTarget)
            .browseEntryInteraction(entry, ordinal, focusRequester, callbacks, selectionActionLabel)
            .padding(horizontal = MjSpacing.md, vertical = MjSpacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
    ) {
        Preview(entry, Modifier.size(MjSizes.preferredTouchTarget).clip(MaterialTheme.shapes.small))
        EntryText(entry, Modifier.weight(1f))
        if (entry is BrowseEntry.Media) {
            Checkbox(
                checked = entry.selected,
                onCheckedChange = { callbacks.onToggleMediaSelection(entry.mediaKey) },
                modifier = Modifier
                    .size(MjSizes.minimumTouchTarget)
                    .clearAndSetSemantics {},
            )
        }
    }
}

private fun <K : Any> Modifier.browseEntryInteraction(
    entry: BrowseEntry<K>,
    ordinal: Int,
    focusRequester: FocusRequester,
    callbacks: BrowseCallbacks<K>,
    selectionActionLabel: String?,
): Modifier = this
    .focusRequester(focusRequester)
    .onFocusChanged { state ->
        if (state.isFocused) callbacks.onFocusChanged(BrowseFocusAnchor(entry.stableId, ordinal))
    }
    .onPreviewKeyEvent { event ->
        if (entry is BrowseEntry.Media && event.key == Key.Spacebar) {
            if (event.type == KeyEventType.KeyUp) {
                callbacks.onToggleMediaSelection(entry.mediaKey)
            }
            true
        } else {
            false
        }
    }
    .clickable(role = Role.Button, onClick = { open(entry, callbacks) })
    .semantics(mergeDescendants = true) {
        if (entry is BrowseEntry.Media && selectionActionLabel != null) {
            selected = entry.selected
            contentDescription = entry.accessibilityDescription
            customActions = listOf(
                CustomAccessibilityAction(selectionActionLabel) {
                    callbacks.onToggleMediaSelection(entry.mediaKey)
                    true
                },
            )
        }
    }

@Composable
private fun <K : Any> Preview(entry: BrowseEntry<K>, modifier: Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        val preview = entry.preview
        if (preview != null) {
            Image(bitmap = preview, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        } else {
            Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surfaceContainerHighest) {}
            Icon(
                imageVector = Icons.Outlined.Image,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(MjSizes.icon),
            )
        }
    }
}

@Composable
private fun <K : Any> EntryText(entry: BrowseEntry<K>, modifier: Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs)) {
        Text(isolate(entry.title), style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        entry.subtitle?.let {
            Text(isolate(it), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (entry is BrowseEntry.Collection) {
            Text(isolate(entry.itemCount), style = MaterialTheme.typography.labelMedium)
            entry.marker?.let {
                Text(
                    stringResource(if (it == BrowseCollectionMarker.PINNED) R.string.browse_pinned else R.string.browse_smart),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

private fun <K : Any> open(entry: BrowseEntry<K>, callbacks: BrowseCallbacks<K>) {
    when (entry) {
        is BrowseEntry.Media -> callbacks.onOpenMedia(entry.mediaKey)
        is BrowseEntry.Collection -> callbacks.onOpenCollection(entry.collection)
    }
}

@Composable
private fun <K : Any> BrowseEmpty(reason: BrowseEmptyReason, callbacks: BrowseCallbacks<K>, modifier: Modifier) {
    val title: String
    val message: String
    val action: String?
    val callback: (() -> Unit)?
    when (reason) {
        BrowseEmptyReason.NO_ACCESSIBLE_MEDIA -> {
            title = stringResource(R.string.browse_empty_library_title)
            message = stringResource(R.string.browse_empty_library_message)
            action = stringResource(R.string.browse_review_access)
            callback = callbacks.onRequestPermission
        }
        BrowseEmptyReason.SELECTED_SET_EMPTY -> {
            title = stringResource(R.string.browse_empty_selection_title)
            message = stringResource(R.string.browse_empty_selection_message)
            action = stringResource(R.string.browse_review_access)
            callback = callbacks.onRequestPermission
        }
        BrowseEmptyReason.NO_SEARCH_RESULTS -> {
            title = stringResource(R.string.browse_empty_search_title)
            message = stringResource(R.string.browse_empty_search_message)
            action = stringResource(R.string.browse_clear_search)
            callback = callbacks.onSearch
        }
        BrowseEmptyReason.TRASH_EMPTY -> {
            title = stringResource(R.string.browse_empty_trash_title)
            message = stringResource(R.string.browse_empty_trash_message)
            action = null
            callback = null
        }
    }
    MjEmptyState(title, message, modifier, action, callback)
}

private fun isolate(value: String): String = BidiFormatter.getInstance().unicodeWrap(value)
