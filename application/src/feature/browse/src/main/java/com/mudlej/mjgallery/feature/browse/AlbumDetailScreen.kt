package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.MjPermissionState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.preferences.MediaGridDensity
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

@Composable
internal fun AlbumDetailScreen(
    album: AlbumId,
    state: AlbumDetailScreenState,
    items: LazyPagingItems<AlbumMediaPagingItem>,
    pagingIdentity: AlbumContentIdentity?,
    preview: TimelinePreview,
    onBack: () -> Unit,
    onRequestAccess: () -> Unit,
    onRetry: () -> Unit,
    onAnchorChanged: (AlbumMediaAnchor) -> Unit,
    gridConfiguration: MediaGridConfiguration = MediaGridConfiguration(MediaGridDensity.AUTOMATIC),
    onGridDensityChanged:
        suspend (MediaGridDensity) -> TimelineGridPreferenceWriteResult =
        { TimelineGridPreferenceWriteResult.SAVED },
    onPlacement: (AlbumContentIdentity, MediaKey) -> Unit = { _, _ -> },
    prefetch: com.mudlej.mjgallery.media.PreviewPrefetchLifecycle? = null,
    neighborLookup: PreviewNeighborLookup? = null,
    returning: Boolean = false,
    returnedKey: MediaKey? = null,
) {
    val content = state as? AlbumDetailScreenState.Content
    val title = album.isolatedDisplayName()
    val titleDescription = stringResource(
        R.string.browse_album_title_description,
        title,
        album.displayContext(),
    )
    val pageRefreshFailed = content != null && !content.outdated && pagingIdentity == content.identity &&
        items.loadState.refresh is LoadState.Error
    val retry = if (pageRefreshFailed) items::retry else onRetry
    MjRegionAwareRootLayout(
        layoutRegions = emptyList(),
        ready = content != null,
        header = {
            Column {
                MjTopAppBar(
                    title = title,
                    titleContentDescription = titleDescription,
                    navigation = {
                        MjTopAppBarIconButton(
                            MjIconGlyph.BACK,
                            stringResource(R.string.browse_back_to_albums),
                            onBack,
                        )
                    },
                    actions = {
                        if (content?.scope?.isPartial == true) {
                            MjTopAppBarIconButton(
                                MjIconGlyph.MANAGE_ACCESS,
                                stringResource(R.string.browse_albums_change_access),
                                onRequestAccess,
                            )
                        }
                        if (content?.refreshFailed == true || pageRefreshFailed) {
                            MjTopAppBarIconButton(
                                MjIconGlyph.REFRESH,
                                stringResource(R.string.browse_album_retry),
                                retry,
                            )
                        }
                    },
                )
                if (content?.refreshFailed == true || pageRefreshFailed) {
                    Text(stringResource(R.string.browse_saved_refresh_failed),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                }
            }
        },
    ) { _, _, _, regionModifier ->
        BrowseRefreshOverlay(content?.refreshing == true && !pageRefreshFailed, regionModifier) { modifier ->
            when (state) {
                AlbumDetailScreenState.Bootstrapping -> MjLoadingState(
                    stringResource(R.string.browse_album_loading),
                    modifier = modifier,
                )
                is AlbumDetailScreenState.PermissionRequired -> MjPermissionState(
                    MjPermissionScope.IMAGES_AND_VIDEOS,
                    onRequestAccess,
                    modifier,
                )
                is AlbumDetailScreenState.Empty -> MjEmptyState(
                    stringResource(R.string.browse_album_empty_title),
                    stringResource(R.string.browse_album_empty_message),
                    modifier,
                )
                is AlbumDetailScreenState.Unavailable -> MjErrorState(
                    message = stringResource(R.string.browse_album_unavailable),
                    onRetry = onRetry,
                    modifier = modifier,
                )
                is AlbumDetailScreenState.Content -> if (pageRefreshFailed && items.itemCount == 0 && state.initialItems.isEmpty()) {
                    MjErrorState(
                        message = stringResource(R.string.browse_album_page_unavailable),
                        onRetry = items::retry,
                        modifier = modifier,
                    )
                } else {
                    AlbumMediaGrid(
                        state,
                        items,
                        pagingIdentity,
                        preview,
                        onAnchorChanged,
                        modifier,
                        gridConfiguration,
                        onGridDensityChanged,
                        onPlacement,
                        prefetch,
                        neighborLookup,
                        returning,
                        returnedKey,
                    )
                }
            }
        }
    }
}

@Composable
private fun AlbumMediaGrid(
    content: AlbumDetailScreenState.Content,
    items: LazyPagingItems<AlbumMediaPagingItem>,
    pagingIdentity: AlbumContentIdentity?,
    preview: TimelinePreview,
    onAnchorChanged: (AlbumMediaAnchor) -> Unit,
    modifier: Modifier,
    gridConfiguration: MediaGridConfiguration,
    onGridDensityChanged: suspend (MediaGridDensity) -> TimelineGridPreferenceWriteResult,
    onPlacement: (AlbumContentIdentity, MediaKey) -> Unit,
    prefetch: com.mudlej.mjgallery.media.PreviewPrefetchLifecycle?,
    neighborLookup: PreviewNeighborLookup?,
    returning: Boolean,
    returnedKey: MediaKey?,
) {
    val usingSeed = pagingIdentity != content.identity || items.itemSnapshotList.items.isEmpty()
    val pageValues = if (usingSeed) content.initialItems else items.itemSnapshotList.items
    val slots = remember(pageValues, content.identity) {
        buildList(pageValues.size * 2) {
            pageValues.forEachIndexed { index, value ->
                if (value.identity != content.identity) return@forEachIndexed
                val item = value.item
                if (item.startsEpochDay) {
                    add(MediaGridSlot.Header(
                        item.epochDay,
                        "album-day:${item.epochDay}",
                    ))
                }
                add(MediaGridSlot.Media(index, item))
            }
        }
    }
    val origin = content.previousViewport?.let { saved ->
        slots.indexOfFirst { it is MediaGridSlot.Media && it.fallback.media.key == saved.position.key }
            .takeIf { it >= 0 }?.let { it to saved.pixelOffset }
    }
    val initial = origin ?: slots.indexOfFirst {
        it is MediaGridSlot.Media && it.fallback.media.key == content.resolvedAnchor.position.key
    }.coerceAtLeast(0).let { media ->
        if (content.placement == AlbumDetailPlacement.START_GROUP_HEADER && slots.getOrNull(media - 1) is MediaGridSlot.Header) {
            media - 1 to 0
        } else media to content.resolvedAnchor.pixelOffset
    }
    val gridState = rememberLazyGridState(initial.first, initial.second.toAlbumScrollOffset())
    var placementAcknowledged by remember(content.identity) { mutableStateOf(false) }
    LaunchedEffect(content.identity, pagingIdentity, slots) {
        if (placementAcknowledged || pagingIdentity != content.identity) return@LaunchedEffect
        val values = pageValues
        val pageIndex = values.indexOfFirst {
            it.identity == content.identity && it.item.media.key == content.resolvedAnchor.position.key
        }
        val mediaSlot = slots.indexOfFirst {
            it is MediaGridSlot.Media && it.pageIndex == pageIndex
        }
        if (mediaSlot < 0) return@LaunchedEffect
        val targetSlot = when (content.placement) {
            AlbumDetailPlacement.START_GROUP_HEADER -> (mediaSlot - 1).takeIf {
                slots.getOrNull(it) is MediaGridSlot.Header
            } ?: mediaSlot
            AlbumDetailPlacement.RESTORED_MEDIA -> mediaSlot
        }
        val targetKey = slots[targetSlot].key
        val targetOffset = when (content.placement) {
            AlbumDetailPlacement.START_GROUP_HEADER -> 0
            AlbumDetailPlacement.RESTORED_MEDIA -> content.resolvedAnchor.pixelOffset
        }
        val beforePlacement = gridState.layoutInfo
        val layout = gridState.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull { it.key == targetKey }
        val centered = if (returning) viewerReturnScrollOffset(row?.offset?.y, row?.let { it.offset.y + it.size.height },
            layout.viewportStartOffset, layout.viewportEndOffset, row?.size?.height ?: gridState.layoutInfo.visibleItemsInfo
                .firstOrNull { slots.getOrNull(it.index) is MediaGridSlot.Media }?.size?.height ?: 0) else null
        if (!returning || centered != null) {
            gridState.requestScrollToItem(targetSlot, centered ?: targetOffset.toAlbumScrollOffset())
            snapshotFlow {
                val updated = gridState.layoutInfo
                updated !== beforePlacement && updated.visibleItemsInfo.any { it.key == targetKey }
            }.first { it }
        }
        snapshotFlow {
            val updated = gridState.layoutInfo
            updated.visibleItemsInfo.firstOrNull { it.key == targetKey }?.let {
                it.offset.y >= updated.viewportStartOffset &&
                    (it.offset.y + it.size.height <= updated.viewportEndOffset ||
                        it.size.height > updated.viewportEndOffset - updated.viewportStartOffset)
            } == true
        }.first { it }
        val visible = gridState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
            (slots.getOrNull(info.index) as? MediaGridSlot.Media)?.let { info to it }
        } ?: return@LaunchedEffect
        placementAcknowledged = true
        onPlacement(content.identity, content.resolvedAnchor.position.key)
        onAnchorChanged(
            AlbumMediaAnchor(
                visible.second.fallback.position,
                visible.second.fallback.globalOrdinal,
                visible.first.offset.y,
                content.identity,
            ),
        )
    }
    LaunchedEffect(gridState, slots, content.identity, pagingIdentity, placementAcknowledged) {
        snapshotFlow {
            if (
                !placementAcknowledged || gridState.isScrollInProgress ||
                pagingIdentity != content.identity
            ) return@snapshotFlow null
            val visible = gridState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
                (slots.getOrNull(info.index) as? MediaGridSlot.Media)?.let { info to it }
            } ?: return@snapshotFlow null
            AlbumMediaAnchor(
                visible.second.fallback.position,
                visible.second.fallback.globalOrdinal,
                visible.first.offset.y,
                content.identity,
            )
        }.filterNotNull().distinctUntilChanged().collect(onAnchorChanged)
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val densityLayout = rememberMediaGridDensityLayout(
            configuration = gridConfiguration,
            contentGeneration = content.identity,
            availableWidthDp = maxWidth.value,
            anchorAt = { centroid ->
                gridState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                    val slot = slots.getOrNull(info.index) as? MediaGridSlot.Media
                    slot?.takeIf { it.key == info.key }?.let {
                        val dx = info.offset.x + info.size.width / 2f - centroid.x
                        val dy = info.offset.y + info.size.height / 2f - centroid.y
                        GridDensityAnchor(it.key, info.index, info.offset.y) to (dx * dx + dy * dy)
                    }
                }.minByOrNull { it.second }?.first
            },
            gestureAllowed = { placementAcknowledged && pagingIdentity == content.identity },
            onReflow = { anchor ->
                if (slots.getOrNull(anchor.index)?.key == anchor.key) {
                    gridState.requestScrollToItem(anchor.index, anchor.pixelOffset.toAlbumScrollOffset())
                }
            },
            onPersist = onGridDensityChanged,
        )
        val columns = densityLayout.columns
        val density = LocalDensity.current
        val edge = resolveTimelineTileEdgePx(
            constraints.maxWidth,
            columns,
            with(density) { 8.dp.roundToPx() },
            with(density) { TIMELINE_GRID_ITEM_GAP_DP.dp.roundToPx() },
        )
        val locale = LocalConfiguration.current.locales[0]
        CollectionViewportDemandEffect(gridState, slots.map { slot ->
            PreviewCell(slot.key, (slot as? MediaGridSlot.Media)?.fallback?.media?.toPreviewSource(edge), slot !is MediaGridSlot.Media,
                (slot as? MediaGridSlot.Media)?.fallback?.position)
        }, content.identity.generationId, "album:${content.album}", columns,
            placementAcknowledged && !content.outdated && !densityLayout.interacting, prefetch, neighborLookup)
        SharedMediaGrid(
            slots = slots,
            columns = columns,
            state = gridState,
            itemCount = content.itemCount,
            settledTileEdgePx = edge,
            preview = preview,
            locale = locale,
            contentPadding = timelineContentPadding(0f),
            mediaAt = { slot ->
                (if (usingSeed || content.outdated || items.loadState.refresh is LoadState.Error) null
                    else if (slot.pageIndex in 0 until items.itemCount) items[slot.pageIndex] else null)?.takeIf {
                    it.identity == content.identity && it.item.media.key == slot.fallback.media.key
                }?.item ?: slot.fallback
            },
            itemModifier = { _, _ -> Modifier },
            appendFailed = items.loadState.append is LoadState.Error,
            onRetryAppend = items::retry,
            modifier = Modifier.fillMaxSize().then(densityLayout.inputModifier),
            testTag = "album-media-grid",
            returnedKey = returnedKey,
        )
    }
}

private fun Int.toAlbumScrollOffset() =
    if (this == Int.MIN_VALUE) Int.MAX_VALUE else -this
