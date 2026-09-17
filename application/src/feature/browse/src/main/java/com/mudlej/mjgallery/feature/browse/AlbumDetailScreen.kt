package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.BoxWithConstraints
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
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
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
    gridConfiguration: TimelineGridConfiguration = TimelineGridConfiguration(
        TimelineGridProfile.COMPACT,
        TimelineGridColumnChoice.AUTOMATIC,
    ),
    onGridColumnsChanged:
        suspend (TimelineGridProfile, TimelineGridColumnChoice) -> TimelineGridPreferenceWriteResult =
        { _, _ -> TimelineGridPreferenceWriteResult.SAVED },
    onPlacement: (AlbumContentIdentity, MediaKey) -> Unit = { _, _ -> },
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
                is AlbumDetailScreenState.Content -> if (pageRefreshFailed) {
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
                        onGridColumnsChanged,
                        onPlacement,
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
    gridConfiguration: TimelineGridConfiguration,
    onGridColumnsChanged:
        suspend (TimelineGridProfile, TimelineGridColumnChoice) -> TimelineGridPreferenceWriteResult,
    onPlacement: (AlbumContentIdentity, MediaKey) -> Unit,
) {
    val gridState = rememberLazyGridState()
    val pageValues = items.itemSnapshotList.items
    val slots = remember(pageValues, content.identity) {
        buildList(pageValues.size * 2) {
            pageValues.forEachIndexed { index, value ->
                if (value.identity != content.identity) return@forEachIndexed
                val item = value.item
                if (item.startsEpochDay) {
                    add(MediaGridSlot.Header(
                        item.epochDay,
                        "album-day:${content.identity.presentationRevision}:${item.globalOrdinal}:${item.epochDay}",
                    ))
                }
                add(MediaGridSlot.Media(index, item))
            }
        }
    }
    var placementAcknowledged by remember(content.identity) { mutableStateOf(false) }
    LaunchedEffect(content.identity, pagingIdentity, slots) {
        if (placementAcknowledged || pagingIdentity != content.identity) return@LaunchedEffect
        val values = snapshotFlow { items.itemSnapshotList.items }
            .first { values ->
                values.any { it.identity == content.identity && it.item.media.key == content.resolvedAnchor.position.key }
            }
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
        gridState.scrollToItem(
            targetSlot,
            targetOffset.toAlbumScrollOffset(),
        )
        snapshotFlow {
            val layout = gridState.layoutInfo
            layout.visibleItemsInfo.any { it.key == targetKey }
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
        val densityLayout = rememberGridDensityLayout(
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
            onPersist = onGridColumnsChanged,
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
                items[slot.pageIndex]?.takeIf {
                    it.identity == content.identity && it.item.media.key == slot.fallback.media.key
                }?.item ?: slot.fallback
            },
            itemModifier = { _, _ -> Modifier },
            appendFailed = items.loadState.append is LoadState.Error,
            onRetryAppend = items::retry,
            modifier = Modifier.fillMaxSize().then(densityLayout.inputModifier),
            testTag = "album-media-grid",
        )
    }
}

private fun Int.toAlbumScrollOffset() =
    if (this == Int.MIN_VALUE) Int.MAX_VALUE else -this
