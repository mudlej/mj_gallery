package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.SideEffect
import android.text.BidiFormatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjCorners
import com.mudlej.mjgallery.design.MjHeaderScroll
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLargeHeader
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjOverflowItem
import com.mudlej.mjgallery.design.MjOverflowMenu
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.MjPermissionState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjScrollingHeader
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.design.mjLargeHeaderHeight
import com.mudlej.mjgallery.design.rememberMjHeaderScroll
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import java.text.DateFormat
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun TimelineScreen(
    state: TimelineScreenState,
    items: LazyPagingItems<TimelinePagingItem>,
    pagingGenerationIdentity: TimelineGenerationIdentity?,
    gridConfiguration: TimelineGridConfiguration,
    callbacks: TimelineCallbacks,
    preview: TimelinePreview,
    previewPrefetchLifecycle: PreviewPrefetchLifecycle,
    modifier: Modifier = Modifier,
    layoutRegions: List<MjRootLayoutRegion> = emptyList(),
    renderIdentityMarkers: Boolean = false,
    neighborLookup: PreviewNeighborLookup? = null,
    returnedKey: MediaKey? = null,
    chrome: TimelineChrome = TimelineChrome(),
    selectionBar: (@Composable () -> Unit)? = null,
    pinnedStrip: (@Composable () -> Unit)? = null,
    pinnedReturn: PinnedReturnTarget? = null,
) {
    val contentState = state as? TimelineScreenState.Content
    val pagingRefreshFailed = contentState != null &&
        !contentState.contentOutdated &&
        pagingGenerationIdentity == contentState.generationIdentity &&
        (items.loadState.refresh is LoadState.Error || items.loadState.append is LoadState.Error ||
            items.loadState.prepend is LoadState.Error)
    val partialScope = when (state) {
        is TimelineScreenState.Content -> state.scope
        is TimelineScreenState.Empty -> state.scope
        else -> null
    }?.takeIf { it.isPartial }
    val title = chrome.title ?: stringResource(R.string.browse_title_timeline)
    val rootHeader = chrome.onBack == null
    val scrollingHeader = rememberMjHeaderScroll()
    val headerScroll = scrollingHeader.takeIf { rootHeader || pinnedStrip != null }
    val largeHeader: ((Float) -> @Composable () -> Unit)? = headerScroll?.let { scroll ->
        { bottomDp ->
            {
                val count = contentState?.itemCount
                val supporting = count?.let {
                    pluralStringResource(R.plurals.browse_album_item_count, it,
                        NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(it))
                }
                if (pinnedStrip == null) {
                    SideEffect { scroll.resize(0f) }
                    MjLargeHeader(title, supporting, scroll)
                } else MjScrollingHeader(scroll, with(LocalDensity.current) { bottomDp.dp.toPx() }) {
                    if (rootHeader) MjLargeHeader(title, supporting, scroll, travels = false)
                    val pinnedColumns = remember(gridConfiguration) { { width: Float -> resolveTimelineColumnCount(width, gridConfiguration) } }
                    CompositionLocalProvider(LocalPinnedColumns provides pinnedColumns) { pinnedStrip() }
                }
            }
        }
    }

    MjRegionAwareRootLayout(
        layoutRegions = layoutRegions,
        ready = false,
        modifier = modifier,
        flowAcrossVerticalHinge = true,
        header = {
            if (selectionBar != null) selectionBar() else MjTopAppBar(
                title = title,
                titleContentDescription = chrome.titleDescription,
                collapsed = headerScroll?.takeIf { rootHeader }?.let { it::collapsed },
                navigation = chrome.onBack?.let { back ->
                    { MjTopAppBarIconButton(MjIconGlyph.BACK, chrome.backDescription.orEmpty(), back) }
                } ?: chrome.onClose?.let { close ->
                    { MjTopAppBarIconButton(MjIconGlyph.CLEAR, stringResource(R.string.browse_pick_close), close) }
                },
                actions = {
                    chrome.onSearch?.let { SearchOpenButton(it) }
                    if (partialScope != null) {
                        MjTopAppBarIconButton(
                            glyph = MjIconGlyph.MANAGE_ACCESS,
                            contentDescription = stringResource(R.string.browse_timeline_change_access),
                            onClick = callbacks.onChangeAccess,
                        )
                    }
                    if (contentState?.refreshFailed == true || contentState?.navigationFailed == true ||
                        contentState?.navigationUnavailable == true || pagingRefreshFailed) {
                        MjTopAppBarIconButton(
                            glyph = MjIconGlyph.REFRESH,
                            contentDescription = stringResource(R.string.browse_timeline_retry),
                            onClick = { items.retry(); callbacks.onRetry() },
                        )
                    }
                    chrome.sort?.let { MediaSortMenu(it) }
                    if (chrome.onBack == null && chrome.onClose == null) MjTopAppBarIconButton(
                        glyph = MjIconGlyph.SETTINGS,
                        contentDescription = stringResource(com.mudlej.mjgallery.design.R.string.design_settings),
                        onClick = callbacks.onOpenSettings,
                    )
                    MjOverflowMenu(chrome.overflow, inTopAppBar = true)
                },
            )
        },
    ) { _, _, bottomOverlayClearanceDp, regionModifier ->
        BrowseRefreshOverlay(contentState?.refreshing == true && !pagingRefreshFailed, regionModifier) { overlaid ->
            TimelineBeforeHinge(overlaid, active = state !is TimelineScreenState.Content) { bodyModifier -> TimelineBody(
                state,
                items,
                pagingGenerationIdentity,
                gridConfiguration,
                callbacks,
                preview,
                previewPrefetchLifecycle,
                renderIdentityMarkers,
                bottomOverlayClearanceDp,
                bodyModifier,
                neighborLookup,
                returnedKey,
                headerScroll,
                remember(largeHeader, bottomOverlayClearanceDp) { largeHeader?.invoke(bottomOverlayClearanceDp) },
                pinnedReturn,
            ) }
        }
    }
}

@Composable
private fun TimelineBody(
    state: TimelineScreenState,
    items: LazyPagingItems<TimelinePagingItem>,
    pagingGenerationIdentity: TimelineGenerationIdentity?,
    gridConfiguration: TimelineGridConfiguration,
    callbacks: TimelineCallbacks,
    preview: TimelinePreview,
    previewPrefetchLifecycle: PreviewPrefetchLifecycle,
    renderIdentityMarkers: Boolean,
    bottomOverlayClearanceDp: Float,
    modifier: Modifier,
    neighborLookup: PreviewNeighborLookup?,
    returnedKey: MediaKey?,
    headerScroll: MjHeaderScroll?,
    largeHeader: (@Composable () -> Unit)?,
    pinnedReturn: PinnedReturnTarget?,
) {
    val headerHeight = if (largeHeader == null) 0.dp else mjLargeHeaderHeight()
    val below = modifier.padding(top = headerHeight)
    if (state !is TimelineScreenState.Content) largeHeader?.invoke()
    when (state) {
        TimelineScreenState.Opening -> Box(modifier.fillMaxSize())
        TimelineScreenState.Loading -> MjLoadingState(stringResource(R.string.browse_timeline_loading), modifier = below)
        TimelineScreenState.Bootstrapping -> TimelineSkeletonGrid(
            gridConfiguration,
            bottomOverlayClearanceDp,
            modifier,
            headerHeight,
        )
        is TimelineScreenState.PermissionRequired -> MjPermissionState(
            scope = MjPermissionScope.IMAGES_AND_VIDEOS,
            onRequestAccess = callbacks.onRequestAccess,
            modifier = below,
        )
        is TimelineScreenState.Empty -> MjEmptyState(
            title = stringResource(R.string.browse_timeline_empty_title),
            message = stringResource(
                when (state.reason) {
                    TimelineEmptyReason.NO_ACCESSIBLE_MEDIA -> R.string.browse_empty_library_message
                    TimelineEmptyReason.SELECTED_SET_EMPTY -> R.string.browse_timeline_selected_empty
                },
            ),
            modifier = below,
        )
        TimelineScreenState.Unavailable -> MjErrorState(
            title = stringResource(R.string.browse_timeline_unavailable_title),
            message = stringResource(R.string.browse_timeline_unavailable_message),
            onRetry = callbacks.onRetry,
            modifier = below,
        )
        is TimelineScreenState.Content -> {
            val pageValues = items.itemSnapshotList.items.ifEmpty { state.initialItems }
            val candidateLayout = remember(
                pageValues,
                items.itemCount,
                state.presentationRevision,
                state.generationIdentity,
                state.itemCount,
            ) {
                TimelineLocalLayout(
                    pageValues,
                    state.presentationRevision,
                    state.generationIdentity,
                    state.itemCount,
                )
            }
            var retainedLayout by remember(
                state.presentationRevision,
                state.itemCount,
                state.generationIdentity.query,
            ) { mutableStateOf<TimelineLocalLayout?>(null) }
            LaunchedEffect(candidateLayout) {
                if (candidateLayout.revisionMatches && candidateLayout.slots.isNotEmpty()) {
                    retainedLayout = candidateLayout
                }
            }
            val localLayout = when {
                candidateLayout.revisionMatches && candidateLayout.slots.isNotEmpty() -> candidateLayout
                retainedLayout?.revisionMatches == true -> requireNotNull(retainedLayout)
                else -> candidateLayout
            }
            TimelineGrid(
                items,
                state,
                localLayout,
                pagingGenerationIdentity,
                gridConfiguration,
                callbacks,
                preview,
                previewPrefetchLifecycle,
                renderIdentityMarkers,
                bottomOverlayClearanceDp,
                modifier,
                neighborLookup,
                returnedKey,
                headerScroll,
                largeHeader,
                pinnedReturn,
            )
        }
    }
}

@Composable
internal fun TimelineSkeletonGrid(
    gridConfiguration: TimelineGridConfiguration,
    bottomOverlayClearanceDp: Float,
    modifier: Modifier,
    top: Dp = 0.dp,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(resolveTimelineColumnCount(maxWidth.value, gridConfiguration)),
            modifier = Modifier.fillMaxSize().testTag("timeline-skeleton-grid"),
            contentPadding = timelineContentPadding(bottomOverlayClearanceDp, top),
            horizontalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
            verticalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
            userScrollEnabled = false,
        ) {
            items(12) {
                Box(
                    Modifier
                        .testTag("timeline-skeleton-tile")
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(TimelineTileShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .timelineInnerEdgeScrim(TimelineTileShape, MaterialTheme.colorScheme.onSurface),
                )
            }
        }
    }
}

@Composable
internal fun TimelineDayHeader(epochDay: Long, locale: Locale, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = TIMELINE_DAY_HEADER_HEIGHT)
            .padding(horizontal = TIMELINE_DAY_HEADER_INSET),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = dayLabel(
                epochDay,
                locale,
                stringResource(R.string.browse_timeline_today),
                stringResource(R.string.browse_timeline_yesterday),
            ),
            style = timelineDayHeaderStyle(),
            modifier = Modifier.semantics { heading() },
        )
    }
}

internal val TIMELINE_DAY_HEADER_HEIGHT = 44.dp
internal val TIMELINE_DAY_HEADER_INSET = 12.dp
internal val TimelineTileShape = RoundedCornerShape(MjCorners.tile)

@Composable
internal fun timelineDayHeaderStyle(): TextStyle = MaterialTheme.typography.titleMediumEmphasized

@Composable
internal fun TimelineTile(
    item: TimelinePageItem,
    itemCount: Int,
    preview: TimelinePreview,
    settledTileEdgePx: Int,
    renderIdentityMarker: Boolean,
    modifier: Modifier = Modifier,
    glowing: Boolean = false,
    lastViewed: Boolean = false,
) {
    val tile = item.media
    val isolatedName = BidiFormatter.getInstance().unicodeWrap(tile.displayName)
    val mediaDescription = mediaTypeDescription(tile, isolatedName)
    val positionedDescription = withMediaDetails(tile, stringResource(
        R.string.browse_timeline_item_position,
        mediaDescription,
        item.globalOrdinal + 1,
        itemCount,
    ))
    val viewedDescription = if (lastViewed) stringResource(R.string.browse_last_viewed_item_description, positionedDescription)
        else positionedDescription
    val returnedDescription = if (glowing) stringResource(R.string.browse_returned_item_description, viewedDescription)
        else viewedDescription
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(TimelineTileShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .timelineInnerEdgeScrim(TimelineTileShape, MaterialTheme.colorScheme.onSurface)
            .viewerReturnGlow(glowing, MaterialTheme.colorScheme.primary)
            .then(if (preview.ownsSemantics) Modifier else Modifier.semantics { contentDescription = returnedDescription }),
    ) {
        preview(
            tile,
            returnedDescription,
            stringResource(R.string.browse_timeline_preview_unavailable),
            settledTileEdgePx,
            Modifier.fillMaxSize(),
        )
        if (lastViewed) LastViewedLabel(Modifier.align(Alignment.TopStart))
        if (renderIdentityMarker) {
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .size(24.dp)
                    .background(renderIdentityColor(tile.key.mediaStoreId)),
            )
        }
        MediaTypeBadge(tile, Modifier.align(Alignment.BottomEnd))
    }
}

internal fun timelineContentPadding(bottomOverlayClearanceDp: Float, top: Dp = 0.dp) = PaddingValues(
    start = TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp,
    top = TIMELINE_GRID_ITEM_GAP_DP.dp + top,
    end = TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp,
    bottom = if (bottomOverlayClearanceDp > 0f) {
        bottomOverlayClearanceDp.dp
    } else {
        TIMELINE_GRID_ITEM_GAP_DP.dp
    },
)

internal fun Float.toMillionths(): TimelineFractionMillionths = TimelineFractionMillionths(
    (coerceIn(0f, 1f) * TimelineFractionMillionths.MAX_VALUE).roundToInt(),
)

internal fun dayLabel(
    epochDay: Long,
    locale: Locale,
    todayLabel: String,
    yesterdayLabel: String,
): String {
    val date = LocalDate.ofEpochDay(epochDay)
    val today = LocalDate.now(ZoneId.systemDefault())
    return when (date) {
        today -> todayLabel
        today.minusDays(1) -> yesterdayLabel
        else -> DateFormat.getDateInstance(DateFormat.LONG, locale).format(
            Date.from(date.atStartOfDay(ZoneId.systemDefault()).toInstant()),
        )
    }
}

private fun renderIdentityColor(mediaStoreId: Long): Color {
    val token = (mediaStoreId and 0x3ffL).toInt()
    val red = 32 + ((token shr 8) and 0x03) * 64
    val green = 32 + ((token shr 4) and 0x0f) * 12
    val blue = 32 + (token and 0x0f) * 12
    return Color(red, green, blue)
}

private fun Modifier.timelineInnerEdgeScrim(shape: Shape, edgeColor: Color): Modifier =
    drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        val outlinePath = when (outline) {
            is Outline.Generic -> outline.path
            is Outline.Rectangle -> Path().apply { addRect(outline.rect) }
            is Outline.Rounded -> Path().apply { addRoundRect(outline.roundRect) }
        }
        val outerEdge = Stroke(width = 6.dp.toPx())
        val middleEdge = Stroke(width = 4.dp.toPx())
        val innerEdge = Stroke(width = 2.dp.toPx())
        onDrawWithContent {
            drawContent()
            drawPath(outlinePath, edgeColor, alpha = 0.035f, style = outerEdge)
            drawPath(outlinePath, edgeColor, alpha = 0.045f, style = middleEdge)
            drawPath(outlinePath, edgeColor, alpha = 0.06f, style = innerEdge)
        }
    }

data class TimelineChrome(
    val title: String? = null,
    val titleDescription: String? = null,
    val onBack: (() -> Unit)? = null,
    val backDescription: String? = null,
    val overflow: List<MjOverflowItem> = emptyList(),
    val sort: MediaSortControl? = null,
    val onSearch: (() -> Unit)? = null,
    val onClose: (() -> Unit)? = null,
)
