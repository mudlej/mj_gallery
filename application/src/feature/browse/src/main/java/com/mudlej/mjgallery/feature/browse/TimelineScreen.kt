package com.mudlej.mjgallery.feature.browse

import android.text.BidiFormatter
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.MjPermissionState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import java.text.DateFormat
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

    MjRegionAwareRootLayout(
        layoutRegions = layoutRegions,
        ready = false,
        modifier = modifier,
        header = {
            if (selectionBar != null) selectionBar() else MjTopAppBar(
                title = chrome.title ?: stringResource(R.string.browse_title_timeline),
                titleContentDescription = chrome.titleDescription,
                navigation = chrome.onBack?.let { back ->
                    { MjTopAppBarIconButton(MjIconGlyph.BACK, chrome.backDescription.orEmpty(), back) }
                },
                actions = {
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
                    if (chrome.onBack == null) MjTopAppBarIconButton(
                        glyph = MjIconGlyph.SETTINGS,
                        contentDescription = stringResource(com.mudlej.mjgallery.design.R.string.design_settings),
                        onClick = callbacks.onOpenSettings,
                    )
                },
            )
        },
    ) { _, _, bottomOverlayClearanceDp, regionModifier ->
        BrowseRefreshOverlay(contentState?.refreshing == true && !pagingRefreshFailed, regionModifier) { bodyModifier ->
            TimelineBody(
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
            )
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
) {
    when (state) {
        TimelineScreenState.Opening -> Box(modifier.fillMaxSize())
        TimelineScreenState.Bootstrapping -> TimelineSkeletonGrid(
            gridConfiguration,
            bottomOverlayClearanceDp,
            modifier,
        )
        is TimelineScreenState.PermissionRequired -> MjPermissionState(
            scope = MjPermissionScope.IMAGES_AND_VIDEOS,
            onRequestAccess = callbacks.onRequestAccess,
            modifier = modifier,
        )
        is TimelineScreenState.Empty -> MjEmptyState(
            title = stringResource(R.string.browse_timeline_empty_title),
            message = stringResource(
                when (state.reason) {
                    TimelineEmptyReason.NO_ACCESSIBLE_MEDIA -> R.string.browse_empty_library_message
                    TimelineEmptyReason.SELECTED_SET_EMPTY -> R.string.browse_timeline_selected_empty
                },
            ),
            modifier = modifier,
        )
        TimelineScreenState.Unavailable -> MjErrorState(
            title = stringResource(R.string.browse_timeline_unavailable_title),
            message = stringResource(R.string.browse_timeline_unavailable_message),
            onRetry = callbacks.onRetry,
            modifier = modifier,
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
            )
        }
    }
}

@Composable
internal fun TimelineSkeletonGrid(
    gridConfiguration: TimelineGridConfiguration,
    bottomOverlayClearanceDp: Float,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(resolveTimelineColumnCount(maxWidth.value, gridConfiguration)),
            modifier = Modifier.fillMaxSize().testTag("timeline-skeleton-grid"),
            contentPadding = timelineContentPadding(bottomOverlayClearanceDp),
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
                        .clip(MaterialTheme.shapes.small)
                        .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .timelineInnerEdgeScrim(
                            MaterialTheme.shapes.small,
                            MaterialTheme.colorScheme.onSurface,
                        ),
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
            .heightIn(min = 40.dp)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            text = dayLabel(
                epochDay,
                locale,
                stringResource(R.string.browse_timeline_today),
                stringResource(R.string.browse_timeline_yesterday),
            ),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() },
        )
    }
}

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
    val mediaDescription = if (tile.key.kind == MediaKind.VIDEO) {
        stringResource(R.string.browse_timeline_video_description, isolatedName)
    } else {
        isolatedName
    }
    val positionedDescription = stringResource(
        R.string.browse_timeline_item_position,
        mediaDescription,
        item.globalOrdinal + 1,
        itemCount,
    )
    val viewedDescription = if (lastViewed) stringResource(R.string.browse_last_viewed_item_description, positionedDescription)
        else positionedDescription
    val returnedDescription = if (glowing) stringResource(R.string.browse_returned_item_description, viewedDescription)
        else viewedDescription
    val badge = when {
        tile.key.kind == MediaKind.VIDEO ->
            DateUtils.formatElapsedTime((tile.durationMillis / 1_000L).coerceAtLeast(0L))
        tile.mimeType == "image/gif" -> "GIF"
        else -> null
    }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .timelineInnerEdgeScrim(MaterialTheme.shapes.small, MaterialTheme.colorScheme.onSurface)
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
        if (badge != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(32.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(Color.Transparent, MaterialTheme.colorScheme.scrim.copy(alpha = 0.68f)),
                        ),
                    ),
            )
            Text(
                text = badge,
                color = MaterialTheme.colorScheme.inverseOnSurface,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .testTag(if (tile.key.kind == MediaKind.VIDEO) "timeline-duration" else "timeline-gif"),
            )
        }
    }
}

internal fun timelineContentPadding(bottomOverlayClearanceDp: Float) = PaddingValues(
    start = TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp,
    top = TIMELINE_GRID_ITEM_GAP_DP.dp,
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
)
