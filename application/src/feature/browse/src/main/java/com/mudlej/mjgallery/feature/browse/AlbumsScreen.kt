package com.mudlej.mjgallery.feature.browse

import androidx.compose.ui.unit.sp
import androidx.compose.foundation.text.TextAutoSize
import com.mudlej.mjgallery.design.MjOverlayPill
import com.mudlej.mjgallery.design.MjMediaOverlay
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.Icons
import android.text.BidiFormatter
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjHeaderScroll
import com.mudlej.mjgallery.design.MjLargeHeader
import com.mudlej.mjgallery.design.mjLargeHeaderHeight
import com.mudlej.mjgallery.design.rememberMjHeaderScroll
import com.mudlej.mjgallery.design.MjAnchoredMenu
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjOverflowItem
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.MjPermissionState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.library.AlbumCatalogItem
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.PinnedMarker
import java.text.NumberFormat
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import com.mudlej.mjgallery.design.MjCorners
import com.mudlej.mjgallery.design.MjSizes
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.LocalIndication
import androidx.compose.animation.core.animateFloatAsState
import com.mudlej.mjgallery.design.mjUnderHeader
import com.mudlej.mjgallery.design.MjHeaderSettle
import kotlin.math.roundToInt

@Composable
internal fun AlbumsScreen(
    state: AlbumsScreenState,
    items: LazyPagingItems<AlbumCatalogPagingItem>,
    pagingIdentity: AlbumCatalogIdentity?,
    preview: TimelinePreview,
    onOpenAlbum: (AlbumId) -> Unit,
    onOpenSettings: () -> Unit,
    onRequestAccess: () -> Unit,
    onRetry: () -> Unit,
    onAnchorChanged: (AlbumLandingAnchor) -> Unit,
    layoutRegions: List<MjRootLayoutRegion>,
    layout: CollectionLayout = CollectionLayout.GRID,
    onLayoutChanged: () -> Unit = {},
    gridConfiguration: MediaGridConfiguration = MediaGridConfiguration(MediaGridDensity.AUTOMATIC),
    onGridDensityChanged: suspend (MediaGridDensity) -> TimelineGridPreferenceWriteResult =
        { TimelineGridPreferenceWriteResult.SAVED },
    coverPreview: CollectionCoverPreview? = null,
    prefetch: com.mudlej.mjgallery.media.PreviewPrefetchLifecycle? = null,
    onWarmupAlbumPage: (suspend (AlbumId, Long) -> List<com.mudlej.mjgallery.domain.media.MediaTile>)? = null,
    onAlbumDetails: (AlbumId, String) -> Unit = { _, _ -> },
    onHideAlbum: ((AlbumId, String, Int) -> Unit)? = null,
    onLockAlbum: ((AlbumId) -> Unit)? = null,
    onOpenSearch: (() -> Unit)? = null,
    pick: MediaPick? = null,
    onTogglePin: ((AlbumId, Boolean) -> Unit)? = null,
) {
    val content = state as? AlbumsScreenState.Content
    val pageRefreshFailed = content != null && !content.catalogOutdated && pagingIdentity == content.identity &&
        items.loadState.refresh is LoadState.Error
    val retry = if (pageRefreshFailed) items::retry else onRetry
    val headerScroll = rememberMjHeaderScroll()
    val headerHeight = mjLargeHeaderHeight()
    val title = pick?.title ?: stringResource(R.string.browse_title_albums)
    MjRegionAwareRootLayout(
        layoutRegions = layoutRegions,
        ready = false,
        header = {
            Column {
                MjTopAppBar(
                    title = title,
                    collapsed = headerScroll::collapsed,
                    navigation = pick?.let {
                        { MjTopAppBarIconButton(MjIconGlyph.CLEAR, stringResource(R.string.browse_pick_close), it.onClose) }
                    },
                    actions = {
                        onOpenSearch?.let { SearchOpenButton(it) }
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
                                stringResource(R.string.browse_albums_retry),
                                retry,
                            )
                        }
                        if (pick == null) MjTopAppBarIconButton(
                            glyph = if (layout == CollectionLayout.GRID) MjIconGlyph.LIST else MjIconGlyph.GRID,
                            contentDescription = stringResource(
                                if (layout == CollectionLayout.GRID) R.string.browse_show_list else R.string.browse_show_grid,
                            ),
                            onClick = onLayoutChanged,
                        )
                        if (pick == null) MjTopAppBarIconButton(
                            MjIconGlyph.SETTINGS,
                            stringResource(com.mudlej.mjgallery.design.R.string.design_settings),
                            onOpenSettings,
                        )
                    },
                )
                if (content?.refreshFailed == true || pageRefreshFailed) {
                    Text(stringResource(R.string.browse_saved_refresh_failed),
                        style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp))
                }
            }
        },
    ) { _, _, bottomClearance, regionModifier ->
        BrowseRefreshOverlay(content?.refreshing == true && !pageRefreshFailed, regionModifier) { modifier ->
            MjLargeHeader(title, content?.let {
                pluralStringResource(R.plurals.browse_albums_count, it.itemCount,
                    NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(it.itemCount))
            }, headerScroll)
            val below = modifier.padding(top = headerHeight)
            when (state) {
                AlbumsScreenState.Opening -> Box(modifier)
                AlbumsScreenState.Bootstrapping -> MjLoadingState(
                    stringResource(R.string.browse_albums_loading),
                    modifier = below,
                )
                is AlbumsScreenState.PermissionRequired -> MjPermissionState(
                    MjPermissionScope.IMAGES_AND_VIDEOS,
                    onRequestAccess,
                    below,
                )
                is AlbumsScreenState.Empty -> MjEmptyState(
                    stringResource(R.string.browse_albums_empty_title),
                    stringResource(R.string.browse_albums_empty_message),
                    below,
                )
                AlbumsScreenState.Unavailable -> MjErrorState(
                    message = stringResource(R.string.browse_albums_unavailable),
                    onRetry = onRetry,
                    modifier = below,
                )
                is AlbumsScreenState.Content -> if (pageRefreshFailed && items.itemCount == 0 && state.initialItems.isEmpty()) {
                    MjErrorState(
                        message = stringResource(R.string.browse_albums_page_unavailable),
                        onRetry = items::retry,
                        modifier = below,
                    )
                } else {
                    AlbumsGrid(
                        state,
                        items,
                        pagingIdentity,
                        preview,
                        onOpenAlbum,
                        onAnchorChanged,
                        bottomClearance,
                        modifier,
                        layout,
                        gridConfiguration,
                        onGridDensityChanged,
                        coverPreview,
                        prefetch,
                        onWarmupAlbumPage,
                        onAlbumDetails,
                        onHideAlbum,
                        onLockAlbum,
                        headerScroll,
                        onTogglePin,
                    )
                }
            }
        }
    }
}

@Composable
private fun AlbumsGrid(
    content: AlbumsScreenState.Content,
    items: LazyPagingItems<AlbumCatalogPagingItem>,
    pagingIdentity: AlbumCatalogIdentity?,
    preview: TimelinePreview,
    onOpenAlbum: (AlbumId) -> Unit,
    onAnchorChanged: (AlbumLandingAnchor) -> Unit,
    bottomClearanceDp: Float,
    modifier: Modifier,
    layout: CollectionLayout,
    gridConfiguration: MediaGridConfiguration,
    onGridDensityChanged: suspend (MediaGridDensity) -> TimelineGridPreferenceWriteResult,
    coverPreview: CollectionCoverPreview?,
    prefetch: com.mudlej.mjgallery.media.PreviewPrefetchLifecycle?,
    onWarmupAlbumPage: (suspend (AlbumId, Long) -> List<com.mudlej.mjgallery.domain.media.MediaTile>)?,
    onAlbumDetails: (AlbumId, String) -> Unit,
    onHideAlbum: ((AlbumId, String, Int) -> Unit)?,
    onLockAlbum: ((AlbumId) -> Unit)?,
    headerScroll: MjHeaderScroll,
    onTogglePin: ((AlbumId, Boolean) -> Unit)?,
) {
    val pagedValues = items.itemSnapshotList.items
    val usingSeed = pagingIdentity != content.identity || pagedValues.isEmpty()
    val pageValues = if (usingSeed) content.initialItems else pagedValues
    val gridState = rememberLazyGridState(
        initialFirstVisibleItemIndex = content.initialItems.indexOfFirst {
            it.item.summary.id == content.resolvedAnchor.album
        }.coerceAtLeast(0),
        initialFirstVisibleItemScrollOffset = content.resolvedAnchor.pixelOffset.toScrollOffset(),
    )
    MjHeaderSettle(headerScroll, gridState)
    var placementAcknowledged by remember(content.identity) { mutableStateOf(false) }
    LaunchedEffect(content.identity, pagingIdentity, pageValues) {
        if (placementAcknowledged || pagingIdentity != content.identity) return@LaunchedEffect
        val values = snapshotFlow { pageValues }
            .first { values ->
                values.any { it.identity == content.identity && it.item.summary.id == content.resolvedAnchor.album }
            }
        val index = values.indexOfFirst {
            it.identity == content.identity && it.item.summary.id == content.resolvedAnchor.album
        }
        val targetKey = content.resolvedAnchor.album.stableKey()
        val beforePlacement = gridState.layoutInfo
        gridState.requestScrollToItem(index, content.resolvedAnchor.pixelOffset.toScrollOffset())
        snapshotFlow {
            val layout = gridState.layoutInfo
            layout !== beforePlacement && layout.visibleItemsInfo.any { it.key == targetKey }
        }.first { it }
        val visible = gridState.layoutInfo.visibleItemsInfo.firstOrNull() ?: return@LaunchedEffect
        val measured = pageValues.getOrNull(visible.index)
            ?.takeIf { it.identity == content.identity }
            ?: return@LaunchedEffect
        placementAcknowledged = true
        onAnchorChanged(
            AlbumLandingAnchor(
                measured.item.summary.id,
                measured.item.globalOrdinal,
                visible.offset.y,
                content.identity,
                measured.item.catalogPosition,
            ),
        )
    }
    LaunchedEffect(gridState, content.identity, pagingIdentity, placementAcknowledged, pageValues) {
        snapshotFlow {
            if (
                !placementAcknowledged || gridState.isScrollInProgress ||
                pagingIdentity != content.identity
            ) return@snapshotFlow null
            val visible = gridState.layoutInfo.visibleItemsInfo.firstOrNull() ?: return@snapshotFlow null
            val value = pageValues.getOrNull(visible.index) ?: return@snapshotFlow null
            value.takeIf { it.identity == content.identity }?.let {
                AlbumLandingAnchor(
                    it.item.summary.id,
                    it.item.globalOrdinal,
                    visible.offset.y,
                    content.identity,
                    it.item.catalogPosition,
                )
            }
        }.filterNotNull().distinctUntilChanged().collect(onAnchorChanged)
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val densityLayout = rememberMediaGridDensityLayout(
            configuration = albumsGridConfiguration(gridConfiguration, maxWidth.value),
            horizontalPaddingDp = ALBUM_GRID_SIDE_PADDING_DP.toFloat(),
            itemGapDp = ALBUM_GRID_GAP_DP.toFloat(),
            contentGeneration = content.identity,
            availableWidthDp = maxWidth.value,
            anchorAt = { centroid ->
                gridState.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                    pageValues.getOrNull(info.index)?.takeIf { it.item.summary.id.stableKey() == info.key }?.let {
                        val dx = info.offset.x + info.size.width / 2f - centroid.x
                        val dy = info.offset.y + info.size.height / 2f - centroid.y
                        GridDensityAnchor(info.key as String, info.index,
                            info.offset.y + (headerScroll.heightPx - headerScroll.collapsedPx).roundToInt()) to (dx * dx + dy * dy)
                    }
                }.minByOrNull { it.second }?.first
            },
            gestureAllowed = { layout == CollectionLayout.GRID && placementAcknowledged && !content.catalogOutdated },
            onReflow = { anchor ->
                if (pageValues.getOrNull(anchor.index)?.item?.summary?.id?.stableKey() == anchor.key) {
                    gridState.requestScrollToItem(anchor.index, anchor.pixelOffset.toScrollOffset())
                }
            },
            onPersist = onGridDensityChanged,
        )
        val columns = if (layout == CollectionLayout.GRID) {
            densityLayout.columns
        } else {
            1
        }
        val density = LocalDensity.current
        val tileEdgePx = collectionTileEdgePx(constraints.maxWidth, columns, density.density, layout)
        CollectionViewportDemandEffect(gridState, pageValues.map { value ->
            val summary = value.item.summary
            val source = coverPreview?.cachedSource(com.mudlej.mjgallery.library.CoverCollection.Album(summary.id), summary.cover) ?: summary.cover
            PreviewCell(summary.id.stableKey(), source.toPreviewSource(tileEdgePx, cover = true))
        }, content.identity.generationId, "albums", columns,
            placementAcknowledged && !content.catalogOutdated && !densityLayout.interacting, prefetch)
        if (prefetch != null && onWarmupAlbumPage != null) {
            AlbumEntryWarmupEffect(gridState, pageValues, content.identity,
                placementAcknowledged && !content.catalogOutdated, prefetch, onWarmupAlbumPage)
        }
        val names = resolvedAlbumDisplayNames(content.nameCollisions)
        val glowNeedsTopPadding = LocalPinnedMarker.current == PinnedMarker.GLOW && pageValues.any { it.item.summary.marked }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            modifier = Modifier.fillMaxSize().mjUnderHeader(headerScroll).then(densityLayout.inputModifier).testTag("albums-grid"),
            contentPadding = PaddingValues(
                start = ALBUM_GRID_SIDE_PADDING_DP.dp,
                top = if (glowNeedsTopPadding) 12.dp else 4.dp,
                end = ALBUM_GRID_SIDE_PADDING_DP.dp,
                bottom = if (bottomClearanceDp > 0f) bottomClearanceDp.dp else 16.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(ALBUM_GRID_GAP_DP.dp),
            verticalArrangement = Arrangement.spacedBy(if (layout == CollectionLayout.GRID) ALBUM_GRID_ROW_GAP_DP.dp else 4.dp),
        ) {
            items(
                count = pageValues.size,
                key = { index -> pageValues.getOrNull(index)?.item?.summary?.id?.stableKey() ?: "album:$index" },
            ) { index ->
                val value = if (usingSeed || content.catalogOutdated || items.loadState.refresh is LoadState.Error) pageValues.getOrNull(index)
                    else pageValues.getOrNull(index).let { seed ->
                        items.liveOr(index, seed) { it.item.summary.id == seed?.item?.summary?.id }
                    }
                if (value != null && value.identity == content.identity) {
                    AlbumCard(
                        value.item,
                        names[value.item.summary.id] ?: value.item.summary.id.isolatedDisplayName(),
                        tileEdgePx,
                        preview,
                        onOpenAlbum,
                        layout,
                        coverPreview,
                        content.visibility,
                        listPosition = groupPosition(index, pageValues.size),
                        onDetails = onAlbumDetails,
                        onHide = onHideAlbum,
                        onLock = onLockAlbum,
                        onTogglePin = onTogglePin,
                    )
                } else if (layout == CollectionLayout.GRID) {
                    Box(Modifier.fillMaxWidth().aspectRatio(ALBUM_COVER_ASPECT_RATIO).clip(albumCoverShape(tileEdgePx))
                        .background(MaterialTheme.colorScheme.surfaceContainerLow))
                } else {
                    Box(Modifier.fillMaxWidth().height(80.dp))
                }
            }
        }
    }
}

@Composable
private fun AlbumCard(
    item: AlbumCatalogItem,
    name: String,
    tileEdgePx: Int,
    preview: TimelinePreview,
    onOpenAlbum: (AlbumId) -> Unit,
    layout: CollectionLayout,
    coverPreview: CollectionCoverPreview?,
    authority: com.mudlej.mjgallery.library.LibraryVisibility?,
    listPosition: GroupPosition,
    onDetails: (AlbumId, String) -> Unit,
    onHide: ((AlbumId, String, Int) -> Unit)?,
    onLock: ((AlbumId) -> Unit)?,
    onTogglePin: ((AlbumId, Boolean) -> Unit)?,
) {
    val locale = LocalConfiguration.current.locales[0]
    val optionsLabel = stringResource(R.string.browse_album_options)
    var options by remember { mutableStateOf(false) }
    val showOptions = { options = true }
    val optionItems = listOfNotNull(
        onTogglePin?.let { toggle ->
            MjOverflowItem(
                stringResource(if (item.summary.pinned) R.string.browse_unpin_album else R.string.browse_pin_album),
                icon = if (item.summary.pinned) Icons.Outlined.PushPin else Icons.Rounded.PushPin,
            ) { toggle(item.summary.id, !item.summary.pinned) }
        },
        MjOverflowItem(stringResource(R.string.browse_details), icon = Icons.Rounded.Info) { onDetails(item.summary.id, name) },
        onHide?.let { hide ->
            MjOverflowItem(stringResource(R.string.browse_hide_album), icon = Icons.Rounded.VisibilityOff) { hide(item.summary.id, name, item.summary.itemCount) }
        },
        onLock?.let { lock -> lockItem(R.string.browse_lock_album) { lock(item.summary.id) } },
    )
    val count = NumberFormat.getIntegerInstance(locale).format(item.summary.itemCount)
    val countText = pluralStringResource(
        R.plurals.browse_album_item_count,
        item.summary.itemCount,
        count,
    )
    val context = item.summary.id.displayContext()
    val description = stringResource(R.string.browse_album_description, name, countText, context)
    val stablePreview = rememberMovableCollectionPreview(TimelinePreview { tile, label, failure, edge, modifier ->
        if (coverPreview == null) preview(tile, label, failure, edge, modifier)
        else coverPreview(com.mudlej.mjgallery.library.CoverCollection.Album(item.summary.id), item.presentationRevision, authority,
            item.summary.itemCount, tile, label, failure, edge, modifier)
    })
    if (layout == CollectionLayout.LIST) {
        MjAnchoredMenu(options, { options = false }, optionItems) {
            CollectionRow(name, countText, description, item.summary.cover, stablePreview,
                onOpen = { onOpenAlbum(item.summary.id) },
                path = BidiFormatter.getInstance(locale).unicodeWrap(item.summary.id.relativePath.ifEmpty { "/" }),
                position = listPosition, onLongClick = showOptions, onLongClickLabel = optionsLabel,
                marked = item.summary.marked)
        }
        return
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val focused by interaction.collectIsFocusedAsState()
    val press by animateFloatAsState(if (pressed) 0.96f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "press")
    val coverShape = albumCoverShape(tileEdgePx)
    val focusRing = if (focused) Modifier.border(MjSizes.focusStroke, MaterialTheme.colorScheme.primary, coverShape) else Modifier
    val tileWidth = with(LocalDensity.current) { (tileEdgePx * ALBUM_COVER_ASPECT_RATIO).toDp() }
    val roomy = tileWidth >= 150.dp
    val pillText = if (roomy) countText else count
    val inset = if (roomy) 16.dp else if (tileWidth >= 96.dp) 10.dp else 6.dp
    val nameStyle = if (roomy) MaterialTheme.typography.titleMediumEmphasized
        else if (tileWidth >= 96.dp) MaterialTheme.typography.titleSmallEmphasized
        else MaterialTheme.typography.labelMediumEmphasized
    var captionHeight by remember { mutableIntStateOf(0) }
    MjAnchoredMenu(options, { options = false }, optionItems) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(ALBUM_COVER_ASPECT_RATIO)
                .graphicsLayer {
                    scaleX = press
                    scaleY = press
                }
                .pinnedMarker(item.summary.marked, coverShape)
                .clip(coverShape)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .then(focusRing)
                .combinedClickable(interaction, LocalIndication.current, role = Role.Button, onLongClickLabel = optionsLabel,
                    onLongClick = showOptions) {
                    onOpenAlbum(item.summary.id)
                }
                .focusable()
                .semantics(mergeDescendants = true) { contentDescription = description },
        ) {
            stablePreview(
                item.summary.cover,
                description,
                stringResource(R.string.browse_timeline_preview_unavailable),
                tileEdgePx,
                Modifier.fillMaxSize(),
            )
            if (tileWidth >= 64.dp) Box(Modifier.matchParentSize().drawWithCache {
                val scrimFade = ScrimFade.toPx()
                val solidTop = if (captionHeight > 0) {
                    (size.height - captionHeight).coerceIn(0f, size.height)
                } else {
                    size.height
                }
                val scrimTop = (solidTop - scrimFade).coerceAtLeast(0f)
                val scrim = Brush.verticalGradient(listOf(Color.Transparent, ScrimColor), startY = scrimTop, endY = solidTop)
                onDrawBehind { drawRect(scrim, topLeft = Offset(0f, scrimTop), size = Size(size.width, size.height - scrimTop)) }
            })
            if (tileWidth >= 96.dp) MjOverlayPill(pillText, Modifier.align(Alignment.TopEnd).padding(if (roomy) 12.dp else 8.dp))
            if (tileWidth >= 64.dp) PinnedName(
                item.summary.marked,
                nameStyle.fontSize,
                MjMediaOverlay.content,
                Modifier.align(Alignment.BottomStart).onSizeChanged { captionHeight = it.height }
                    .padding(start = inset, end = inset, bottom = inset),
            ) { textModifier ->
                Text(
                    name,
                    style = nameStyle,
                    color = MjMediaOverlay.content,
                    maxLines = if (roomy) 2 else 1,
                    softWrap = roomy,
                    overflow = TextOverflow.Ellipsis,
                    autoSize = if (roomy) null else TextAutoSize.StepBased(10.sp, nameStyle.fontSize, 0.5.sp),
                    modifier = textModifier,
                )
            }
        }
    }
}

@Composable
private fun albumCoverShape(tileEdgePx: Int): RoundedCornerShape {
    val density = LocalDensity.current
    return remember(tileEdgePx, density) {
        RoundedCornerShape(with(density) { minOf(MjCorners.cover, (tileEdgePx * ALBUM_COVER_ASPECT_RATIO * 0.2f).toDp()) })
    }
}
private val ScrimColor = Color.Black.copy(alpha = 0.62f)
private val ScrimFade = 24.dp

internal fun AlbumId.displayName(): String = ordinaryDisplayName()

@Composable
internal fun AlbumId.displayContext(): String {
    val bidi = BidiFormatter.getInstance(LocalConfiguration.current.locales[0])
    val path = if (relativePath.isEmpty()) "/" else relativePath
        .split('/')
        .filter(String::isNotEmpty)
        .joinToString("/") { bidi.unicodeWrap(it) }
    return stringResource(R.string.browse_folder_context, volumeLabel(volumeName), path)
}

internal fun AlbumId.stableKey() = "${volumeName.length}:$volumeName:${relativePath.length}:$relativePath"

private fun Int.toScrollOffset() = if (this == Int.MIN_VALUE) Int.MAX_VALUE else -this

internal fun resolveCollectionGridColumnCount(availableWidthDp: Float): Int =
    if (availableWidthDp < 600f) 2 else (availableWidthDp / 240f).toInt().coerceIn(3, 6)
