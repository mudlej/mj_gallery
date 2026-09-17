package com.mudlej.mjgallery.feature.browse

import android.text.BidiFormatter
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjIcon
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.MjPermissionState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.library.FolderEntry
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.MediaGridDensity
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

@Composable
internal fun FoldersScreen(
    folder: FolderId?,
    state: FoldersState,
    items: LazyPagingItems<FolderPagingItem>,
    pagingIdentity: FolderIdentity?,
    preview: TimelinePreview,
    onOpenFolder: (FolderId) -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onRequestAccess: () -> Unit,
    onRetry: () -> Unit,
    onAnchorChanged: (FolderIdentity, FolderViewport) -> Unit,
    layoutRegions: List<MjRootLayoutRegion>,
    layout: CollectionLayout = CollectionLayout.LIST,
    mediaGridConfiguration: MediaGridConfiguration = MediaGridConfiguration(MediaGridDensity.AUTOMATIC),
    onLayoutChanged: () -> Unit = {},
    onMediaGridDensityChanged:
        suspend (MediaGridDensity) -> TimelineGridPreferenceWriteResult =
        { TimelineGridPreferenceWriteResult.SAVED },
    onPlacement: (FolderIdentity, com.mudlej.mjgallery.domain.media.MediaKey?) -> Unit = { _, _ -> },
) {
    val content = state as? FoldersState.Content
    val pageRefreshFailed = content != null && !content.outdated && pagingIdentity == content.identity &&
        items.loadState.refresh is LoadState.Error
    val retry = if (pageRefreshFailed) items::retry else onRetry
    val bidi = BidiFormatter.getInstance(LocalConfiguration.current.locales[0])
    MjRegionAwareRootLayout(layoutRegions, ready = false, header = {
        Column {
            MjTopAppBar(title = folder?.let { bidi.unicodeWrap(it.name) }
                ?: stringResource(R.string.browse_title_folders), navigation = {
                if (folder != null) MjTopAppBarIconButton(MjIconGlyph.BACK,
                    stringResource(R.string.browse_folder_back), onBack)
            }, actions = {
                if (content?.scope?.isPartial == true || state is FoldersState.Empty && state.scope.isPartial) {
                    MjTopAppBarIconButton(MjIconGlyph.MANAGE_ACCESS, stringResource(R.string.browse_albums_change_access), onRequestAccess)
                }
                if (content?.refreshFailed == true || pageRefreshFailed) MjTopAppBarIconButton(MjIconGlyph.REFRESH,
                    stringResource(R.string.browse_folder_retry), retry)
                MjTopAppBarIconButton(
                    if (layout == CollectionLayout.GRID) MjIconGlyph.LIST else MjIconGlyph.GRID,
                    stringResource(if (layout == CollectionLayout.GRID) R.string.browse_show_list else R.string.browse_show_grid),
                    onLayoutChanged,
                )
                if (folder == null) MjTopAppBarIconButton(MjIconGlyph.SETTINGS,
                    stringResource(com.mudlej.mjgallery.design.R.string.design_settings), onOpenSettings)
            })
            if (folder != null) Text(folderContext(folder), style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), maxLines = 2,
                overflow = TextOverflow.Ellipsis)
            if (content?.refreshFailed == true || pageRefreshFailed) {
                val status = stringResource(R.string.browse_folder_stale_refresh_failed)
                Text(status, style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
                        .semantics { stateDescription = status })
            }
        }
    }) { _, _, bottom, regionModifier ->
        BrowseRefreshOverlay(content?.refreshing == true, regionModifier) { modifier ->
            when (state) {
                FoldersState.Opening -> Box(modifier)
                is FoldersState.Redirect -> MjLoadingState(stringResource(R.string.browse_folders_loading), modifier = modifier)
                FoldersState.Loading -> MjLoadingState(stringResource(R.string.browse_folders_loading), modifier = modifier)
                is FoldersState.PermissionRequired -> MjPermissionState(MjPermissionScope.IMAGES_AND_VIDEOS, onRequestAccess, modifier)
                is FoldersState.Empty -> MjEmptyState(stringResource(if (state.scope.isPartial)
                    R.string.browse_empty_selection_title else R.string.browse_folders_empty),
                    stringResource(R.string.browse_folders_empty_message), modifier)
                FoldersState.Unavailable -> MjErrorState(stringResource(R.string.browse_folders_unavailable), onRetry, modifier)
                is FoldersState.Content -> key(state.identity) {
                    FolderGrid(state, items, pagingIdentity, preview, onOpenFolder, onAnchorChanged,
                        bottom, pageRefreshFailed, modifier, layout, mediaGridConfiguration,
                        onMediaGridDensityChanged, onPlacement)
                }
            }
        }
    }
}

private data class FolderSlot(val value: FolderPagingItem, val pageIndex: Int, val dayHeader: Boolean = false) {
    val key get() = if (dayHeader) {
        val media = value.item.entry as FolderEntry.Media
        folderDayKey(media.item.media.key.volumeName, media.item.epochDay)
    } else value.item.entry.stableKey
}

private fun folderDayKey(volume: String, epochDay: Long) = "day:${volume.length}:$volume:$epochDay"

@Composable
private fun FolderGrid(
    content: FoldersState.Content,
    items: LazyPagingItems<FolderPagingItem>,
    pagingIdentity: FolderIdentity?,
    preview: TimelinePreview,
    onOpenFolder: (FolderId) -> Unit,
    onAnchorChanged: (FolderIdentity, FolderViewport) -> Unit,
    bottom: Float,
    pageRefreshFailed: Boolean,
    modifier: Modifier,
    layout: CollectionLayout,
    mediaGridConfiguration: MediaGridConfiguration,
    onMediaGridDensityChanged: suspend (MediaGridDensity) -> TimelineGridPreferenceWriteResult,
    onPlacement: (FolderIdentity, com.mudlej.mjgallery.domain.media.MediaKey?) -> Unit,
) {
    val usingSeed = pagingIdentity != content.identity || items.itemSnapshotList.items.isEmpty()
    val values = if (usingSeed) content.initialItems else items.itemSnapshotList.items
    val computedSlots = remember(values, content.identity) {
        buildList {
            values.forEachIndexed { index, value ->
                if (value.identity != content.identity) return@forEachIndexed
                if ((value.item.entry as? FolderEntry.Media)?.item?.startsEpochDay == true) add(FolderSlot(value, index, true))
                add(FolderSlot(value, index))
            }
        }
    }
    val slots by rememberUpdatedState(computedSlots)
    val headerPosition = content.anchor.target.mediaPosition?.takeIf { content.anchor.dayHeader }
    val targetKey = if (headerPosition != null) folderDayKey(headerPosition.key.volumeName,
        Instant.ofEpochMilli(headerPosition.timelineInstant).atZone(ZoneId.of(content.identity.query.timeZoneId)).toLocalDate().toEpochDay())
        else content.anchor.target.stableKey
    val initialIndex = slots.indexOfFirst { it.key == targetKey }.coerceAtLeast(0)
    val grid = rememberLazyGridState(initialIndex, content.anchor.pixelOffset.folderScrollOffset())
    var placed by remember(content.identity) { mutableStateOf(false) }
    LaunchedEffect(content.identity, pagingIdentity) {
        if (placed) return@LaunchedEffect
        val index = slots.indexOfFirst { it.key == targetKey }
            .takeIf { it >= 0 } ?: slots.indexOfFirst { it.value.item.entry.stableKey == content.anchor.target.stableKey }
        if (index < 0) return@LaunchedEffect
        val key = slots[index].key
        grid.scrollToItem(index, content.anchor.pixelOffset.folderScrollOffset())
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.any { it.key == key } }.first { it }
        placed = true
        onPlacement(content.identity, content.anchor.target.mediaPosition?.key)
    }
    LaunchedEffect(grid, content.identity, placed) {
        snapshotFlow {
            if (!placed) return@snapshotFlow null
            val visible = grid.layoutInfo.visibleItemsInfo.firstOrNull() ?: return@snapshotFlow null
            val slot = slots.firstOrNull { it.key == visible.key } ?: return@snapshotFlow null
            FolderViewport(slot.value.item.target(), visible.offset.y, slot.dayHeader)
        }.filterNotNull().distinctUntilChanged().collect { onAnchorChanged(content.identity, it) }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val locale = LocalConfiguration.current.locales[0]
        val density = LocalDensity.current
        val densityLayout = rememberMediaGridDensityLayout(
            configuration = mediaGridConfiguration,
            contentGeneration = content.identity,
            availableWidthDp = maxWidth.value,
            anchorAt = { centroid ->
                grid.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                    val slot = slots.getOrNull(info.index)
                    slot?.takeIf {
                        !it.dayHeader && it.value.item.entry is FolderEntry.Media && it.key == info.key
                    }?.let {
                        val dx = info.offset.x + info.size.width / 2f - centroid.x
                        val dy = info.offset.y + info.size.height / 2f - centroid.y
                        GridDensityAnchor(it.key, info.index, info.offset.y) to (dx * dx + dy * dy)
                    }
                }.minByOrNull { it.second }?.first
            },
            gestureAllowed = { placed && pagingIdentity == content.identity },
            onReflow = { anchor ->
                if (slots.getOrNull(anchor.index)?.key == anchor.key) {
                    grid.requestScrollToItem(anchor.index, anchor.pixelOffset.folderScrollOffset())
                }
            },
            onPersist = onMediaGridDensityChanged,
        )
        val mediaColumns = densityLayout.columns
        val folderColumns = resolveCollectionGridColumnCount(maxWidth.value)
        val columns = leastCommonMultiple(mediaColumns, folderColumns)
        val mediaSpan = columns / mediaColumns
        val folderSpan = columns / folderColumns
        val edge = resolveTimelineTileEdgePx(constraints.maxWidth, mediaColumns, with(density) { 8.dp.roundToPx() },
            with(density) { 4.dp.roundToPx() })
        LazyVerticalGrid(columns = GridCells.Fixed(columns), state = grid,
            modifier = Modifier.fillMaxSize().then(densityLayout.inputModifier)
                .testTag(if (layout == CollectionLayout.GRID) "folders-grid" else "folders-list"),
            contentPadding = PaddingValues(start = 4.dp, top = 4.dp, end = 4.dp, bottom = maxOf(4f, bottom).dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(slots.size, key = { slots[it].key }, span = {
                val slot = slots[it]
                GridItemSpan(when {
                    slot.dayHeader || slot.value.item.entry is FolderEntry.Volume -> maxLineSpan
                    slot.value.item.entry is FolderEntry.Directory && layout == CollectionLayout.LIST -> maxLineSpan
                    slot.value.item.entry is FolderEntry.Directory -> folderSpan
                    else -> mediaSpan
                })
            }) { index ->
                val slot = slots[index]
                val value = if (usingSeed || content.outdated || pageRefreshFailed) slot.value else items[slot.pageIndex] ?: slot.value
                if (value.identity == content.identity) when (val entry = value.item.entry) {
                    is FolderEntry.Volume -> Text(volumeLabel(entry.volumeName), style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.fillMaxWidth().padding(12.dp).semantics { heading() })
                    is FolderEntry.Directory -> if (layout == CollectionLayout.GRID) {
                        FolderCard(entry, preview, onOpenFolder)
                    } else {
                        FolderRow(entry, preview, onOpenFolder)
                    }
                    is FolderEntry.Media -> if (slot.dayHeader) TimelineDayHeader(entry.item.epochDay, locale)
                        else TimelineTile(entry.item, entry.directItemCount, preview, edge, false)
                }
            }
            if (pageRefreshFailed) {
                item(key = "folder-refresh-error", span = { GridItemSpan(maxLineSpan) }) {
                    Button(onClick = items::retry, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.browse_folder_retry_refresh))
                    }
                }
            }
            if (!content.outdated && !pageRefreshFailed && items.loadState.append is LoadState.Error) {
                item(key = "folder-append-error", span = { GridItemSpan(maxLineSpan) }) {
                    Button(onClick = items::retry, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.browse_timeline_retry_more))
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderCard(entry: FolderEntry.Directory, preview: TimelinePreview, onOpen: (FolderId) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val name = BidiFormatter.getInstance(locale).unicodeWrap(entry.id.name)
    val count = pluralStringResource(R.plurals.browse_album_item_count, entry.itemCount,
        NumberFormat.getIntegerInstance(locale).format(entry.itemCount))
    val description = stringResource(R.string.browse_folder_description, name, count, folderContext(entry.id))
    val edge = with(LocalDensity.current) { 160.dp.roundToPx() }
    Column(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button, onClickLabel = stringResource(R.string.browse_folder_open)) { onOpen(entry.id) }
            .semantics(mergeDescendants = true) { contentDescription = description },
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.medium).clearAndSetSemantics {}) {
            preview(entry.cover, description, stringResource(R.string.browse_preview_unavailable), edge, Modifier.fillMaxSize())
            MjIcon(
                glyph = MjIconGlyph.FOLDER,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.extraSmall)
                    .padding(4.dp).size(16.dp),
            )
        }
        Text(name, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp))
        Text(count, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp))
    }
}

@Composable
private fun FolderRow(entry: FolderEntry.Directory, preview: TimelinePreview, onOpen: (FolderId) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val name = BidiFormatter.getInstance(locale).unicodeWrap(entry.id.name)
    val count = pluralStringResource(R.plurals.browse_album_item_count, entry.itemCount,
        NumberFormat.getIntegerInstance(locale).format(entry.itemCount))
    val description = stringResource(R.string.browse_folder_description, name, count, folderContext(entry.id))
    val edge = with(LocalDensity.current) { 64.dp.roundToPx() }
    Row(Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.browse_folder_open)) { onOpen(entry.id) }
        .semantics(mergeDescendants = true) { contentDescription = description }
        .heightIn(min = 80.dp).padding(8.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Box(Modifier.size(64.dp).clip(MaterialTheme.shapes.small).clearAndSetSemantics {}) {
            preview(entry.cover, description, stringResource(R.string.browse_preview_unavailable), edge, Modifier.fillMaxSize())
            MjIcon(
                glyph = MjIconGlyph.FOLDER,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.extraSmall)
                    .padding(4.dp).size(16.dp),
            )
        }
        Column(Modifier.weight(1f).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(count, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun volumeLabel(volume: String): String = if (volume == "external_primary")
    stringResource(R.string.browse_album_volume_internal) else stringResource(R.string.browse_folder_external_volume,
        BidiFormatter.getInstance(LocalConfiguration.current.locales[0]).unicodeWrap(volume))

@Composable
private fun folderContext(folder: FolderId): String {
    val bidi = BidiFormatter.getInstance(LocalConfiguration.current.locales[0])
    val path = folder.relativePath.split('/').joinToString("/") { bidi.unicodeWrap(it) }
    return stringResource(R.string.browse_folder_context, volumeLabel(folder.volumeName), path)
}

private fun Int.folderScrollOffset() = if (this == Int.MIN_VALUE) Int.MAX_VALUE else -this

private fun leastCommonMultiple(first: Int, second: Int): Int = first / greatestCommonDivisor(first, second) * second

private tailrec fun greatestCommonDivisor(first: Int, second: Int): Int =
    if (second == 0) first else greatestCommonDivisor(second, first % second)
