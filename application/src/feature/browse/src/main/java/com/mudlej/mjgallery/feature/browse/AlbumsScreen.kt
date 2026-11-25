package com.mudlej.mjgallery.feature.browse

import android.text.BidiFormatter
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
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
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
import java.text.NumberFormat
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import com.mudlej.mjgallery.design.MjCorners
import androidx.compose.ui.graphics.graphicsLayer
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
    onOpenSearch: (() -> Unit)? = null,
) {
    val content = state as? AlbumsScreenState.Content
    val pageRefreshFailed = content != null && !content.catalogOutdated && pagingIdentity == content.identity &&
        items.loadState.refresh is LoadState.Error
    val retry = if (pageRefreshFailed) items::retry else onRetry
    val headerScroll = rememberMjHeaderScroll()
    val headerHeight = mjLargeHeaderHeight()
    val title = stringResource(R.string.browse_title_albums)
    MjRegionAwareRootLayout(
        layoutRegions = layoutRegions,
        ready = false,
        header = {
            Column {
                MjTopAppBar(
                    title = title,
                    collapsed = headerScroll::collapsed,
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
                        MjTopAppBarIconButton(
                            glyph = if (layout == CollectionLayout.GRID) MjIconGlyph.LIST else MjIconGlyph.GRID,
                            contentDescription = stringResource(
                                if (layout == CollectionLayout.GRID) R.string.browse_show_list else R.string.browse_show_grid,
                            ),
                            onClick = onLayoutChanged,
                        )
                        MjTopAppBarIconButton(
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
                        headerScroll,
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
    headerScroll: MjHeaderScroll,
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
        val nameStyle = albumNameStyle()
        val textMeasurer = rememberTextMeasurer()
        val bidi = BidiFormatter.getInstance(LocalConfiguration.current.locales[0])
        val labelWidthPx = with(density) {
            (constraints.maxWidth - ALBUM_GRID_SIDE_PADDING_DP.dp.roundToPx() * 2 -
                ALBUM_GRID_GAP_DP.dp.roundToPx() * (columns - 1)) / columns - 2 * AlbumLabelInset.roundToPx()
        }.coerceAtLeast(1)
        val laidOutLines = remember(labelWidthPx, nameStyle) { mutableStateMapOf<AlbumId, Int>() }
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            modifier = Modifier.fillMaxSize().mjUnderHeader(headerScroll).then(densityLayout.inputModifier).testTag("albums-grid"),
            contentPadding = PaddingValues(
                start = ALBUM_GRID_SIDE_PADDING_DP.dp,
                top = 4.dp,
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
                val rowNames = (index - index % columns).let { start ->
                    pageValues.subList(start.coerceAtMost(pageValues.size), (start + columns).coerceAtMost(pageValues.size))
                }.map { it.item.summary.id.let { id -> id to (names[id] ?: bidi.unicodeWrap(id.ordinaryDisplayName())) } }
                val measuredLines = remember(rowNames, labelWidthPx, nameStyle, textMeasurer) {
                    rowNames.map { (_, name) ->
                        textMeasurer.measure(name, nameStyle, maxLines = 2,
                            constraints = Constraints(maxWidth = labelWidthPx)).lineCount
                    }
                }
                val nameLines = rowNames.indices.maxOfOrNull { i ->
                    laidOutLines[rowNames[i].first] ?: measuredLines[i]
                } ?: 1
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
                        nameLines,
                        onNameLines = { laidOutLines[value.item.summary.id] = it },
                        listPosition = groupPosition(index, pageValues.size),
                        onDetails = onAlbumDetails,
                        onHide = onHideAlbum,
                    )
                } else if (layout == CollectionLayout.GRID) {
                    Column(verticalArrangement = Arrangement.spacedBy(AlbumLabelGap)) {
                        Box(Modifier.fillMaxWidth().aspectRatio(ALBUM_COVER_ASPECT_RATIO).clip(AlbumCoverShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerLow))
                        AlbumCardLabel("", "", nameLines)
                    }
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
    nameLines: Int,
    onNameLines: (Int) -> Unit,
    listPosition: GroupPosition,
    onDetails: (AlbumId, String) -> Unit,
    onHide: ((AlbumId, String, Int) -> Unit)?,
) {
    val locale = LocalConfiguration.current.locales[0]
    val haptics = LocalHapticFeedback.current
    val optionsLabel = stringResource(R.string.browse_album_options)
    var options by remember { mutableStateOf(false) }
    val showOptions = {
        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
        options = true
    }
    val optionItems = listOfNotNull(
        MjOverflowItem(stringResource(R.string.browse_details)) { onDetails(item.summary.id, name) },
        onHide?.let { hide ->
            MjOverflowItem(stringResource(R.string.browse_hide_album)) { hide(item.summary.id, name, item.summary.itemCount) }
        },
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
                position = listPosition, onLongClick = showOptions, onLongClickLabel = optionsLabel)
        }
        return
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) 0.96f else 1f, MaterialTheme.motionScheme.fastSpatialSpec(), label = "press")
    MjAnchoredMenu(options, { options = false }, optionItems) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = press
                    scaleY = press
                }
                .clip(AlbumCoverShape)
                .combinedClickable(interaction, LocalIndication.current, role = Role.Button, onLongClickLabel = optionsLabel,
                    onLongClick = showOptions) {
                    onOpenAlbum(item.summary.id)
                }
                .focusable()
                .semantics(mergeDescendants = true) { contentDescription = description },
            verticalArrangement = Arrangement.spacedBy(AlbumLabelGap),
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(ALBUM_COVER_ASPECT_RATIO).clip(AlbumCoverShape)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)) {
                stablePreview(
                    item.summary.cover,
                    description,
                    stringResource(R.string.browse_timeline_preview_unavailable),
                    tileEdgePx,
                    Modifier.fillMaxSize(),
                )
            }
            AlbumCardLabel(name, countText, nameLines, onNameLines)
        }
    }
}

private val AlbumCoverShape = RoundedCornerShape(MjCorners.cover)
private val AlbumLabelGap = 10.dp
private val AlbumLabelInset = 6.dp

@Composable
private fun albumNameStyle() = MaterialTheme.typography.titleMediumEmphasized

@Composable
private fun AlbumCardLabel(name: String, countText: String, nameLines: Int, onNameLines: (Int) -> Unit = {}) {
    Column(Modifier.padding(start = AlbumLabelInset, end = AlbumLabelInset, bottom = 4.dp)) {
        Text(name, style = albumNameStyle(), minLines = nameLines, maxLines = 2,
            overflow = TextOverflow.Ellipsis, onTextLayout = { onNameLines(it.lineCount) })
        Text(countText, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal fun AlbumId.displayName(): String = ordinaryDisplayName()

@Composable
internal fun AlbumId.displayContext(): String {
    val bidi = BidiFormatter.getInstance(LocalConfiguration.current.locales[0])
    val path = if (relativePath.isEmpty()) "/" else relativePath
        .split('/')
        .filter(String::isNotEmpty)
        .joinToString("/") { bidi.unicodeWrap(it) }
    return "$path - ${bidi.unicodeWrap(volumeName)}"
}

internal fun AlbumId.stableKey() = "${volumeName.length}:$volumeName:${relativePath.length}:$relativePath"

private fun Int.toScrollOffset() = if (this == Int.MIN_VALUE) Int.MAX_VALUE else -this

internal fun resolveCollectionGridColumnCount(availableWidthDp: Float): Int =
    if (availableWidthDp < 600f) 2 else (availableWidthDp / 240f).toInt().coerceIn(3, 6)
