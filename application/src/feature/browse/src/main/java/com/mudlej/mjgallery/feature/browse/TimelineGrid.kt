package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridLayoutInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.zIndex
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

@Composable
internal fun TimelineGrid(
    items: LazyPagingItems<TimelinePagingItem>,
    content: TimelineScreenState.Content,
    windowLayout: TimelineLocalLayout,
    pagingGenerationIdentity: TimelineGenerationIdentity?,
    gridConfiguration: TimelineGridConfiguration,
    callbacks: TimelineCallbacks,
    preview: TimelinePreview,
    previewPrefetchLifecycle: PreviewPrefetchLifecycle,
    renderIdentityMarkers: Boolean,
    bottomOverlayClearanceDp: Float,
    modifier: Modifier,
) {
    var navigation by remember { mutableStateOf<TimelineNavigation?>(null) }
    val localLayout = remember(windowLayout, navigation, content.generationIdentity) {
        windowLayout.forGeneration(content.generationIdentity).aligned(navigation)
    }
    val gridState = rememberLazyGridState()
    val coroutineScope = rememberCoroutineScope()
    val currentCallbacks = rememberUpdatedState(callbacks)
    val locale = LocalConfiguration.current.locales[0]
    var provisionalColumns by remember { mutableStateOf<Int?>(null) }
    var densityGeneration by remember { mutableLongStateOf(0L) }
    var viewportInputEpoch by remember { mutableLongStateOf(0L) }
    var placedPlacementId by remember(content.presentationRevision) { mutableStateOf<Long?>(null) }
    var navigationSequence by remember { mutableLongStateOf(content.acceptedRequestCursor) }
    val prefetchEligibility = remember { TimelinePrefetchEligibility() }
    val placement = content.settledPlacement
    val mediaSlot = placement?.position?.position?.key?.let(localLayout::mediaSlot)
    val placementSlot = mediaSlot?.let {
        if (placement.header && localLayout.slots.getOrNull(it - 1) is TimelineLocalSlot.Header) it - 1 else it
    }
    var gridCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var laidOutPlacement by remember { mutableStateOf<TimelineLaidOutPlacement?>(null) }
    val placementPending = placement != null && placedPlacementId != placement.placementId

    LaunchedEffect(gridConfiguration) {
        if (gridConfiguration.choice.columns == provisionalColumns) provisionalColumns = null
    }
    val placementRefresh = items.loadState.refresh
    LaunchedEffect(
        placement,
        localLayout,
        localLayout.generationMatches,
        pagingGenerationIdentity,
        placementRefresh,
    ) {
        val requested = placement ?: return@LaunchedEffect
        if (pagingGenerationIdentity != content.generationIdentity) return@LaunchedEffect
        val presented = items.itemSnapshotList.items
        val entriesMatchGeneration = presented.isNotEmpty() && presented.all { entry ->
            entry.generationIdentity == content.generationIdentity
        }
        val targetPresented = presented.any { entry ->
            entry.generationIdentity == content.generationIdentity &&
                entry.item.media.key == requested.position.position.key
        }
        val terminalMissingTarget = when (placementRefresh) {
            is LoadState.Error -> presented.isEmpty() || entriesMatchGeneration
            is LoadState.NotLoading -> presented.isEmpty() || entriesMatchGeneration
            LoadState.Loading -> false
        } && !targetPresented
        if (!localLayout.generationMatches || placementSlot == null) {
            if (terminalMissingTarget) callbacks.onPlacementRejected(requested.placementId)
            return@LaunchedEffect
        }
        val slotIndex = placementSlot
        val targetKey = localLayout.slots[slotIndex].key
        snapshotFlow { gridState.layoutInfo }.first { info ->
            info.visibleItemsInfo.isNotEmpty() && info.visibleItemsInfo.all { item ->
                item.key == "append-error" || localLayout.slots.getOrNull(item.index)?.key == item.key
            }
        }
        val beforeScroll = gridState.layoutInfo
        gridState.requestScrollToItem(slotIndex, requested.pixelOffset.toLazyGridScrollOffset())
        snapshotFlow {
            val info = gridState.layoutInfo
            val visibleTarget = info.visibleItemsInfo.firstOrNull { it.key == targetKey && it.index == slotIndex }
            val actualMedia = info.visibleItemsInfo.any { it.key == timelineTileSaveableKey(requested.position.position.key) }
            val actual = laidOutPlacement
            val last = localLayout.slots.lastOrNull() as? TimelineLocalSlot.Media
            val atLibraryEnd = !gridState.canScrollForward && last?.item?.globalOrdinal == content.itemCount - 1 &&
                info.visibleItemsInfo.any { it.key == last.key }
            info !== beforeScroll && actualMedia && visibleTarget != null &&
                actual?.placementId == requested.placementId && actual.key == targetKey && actual.layout === info &&
                actual.offset == visibleTarget.offset.y && (visibleTarget.offset.y == requested.pixelOffset || atLibraryEnd)
        }.first { it }
        val measuredAnchor = gridState.viewportAnchor(localLayout, content.generationIdentity)
            ?: return@LaunchedEffect
        placedPlacementId = requested.placementId
        callbacks.onPlacementAcknowledged(requested.placementId, measuredAnchor)
    }
    LaunchedEffect(gridState, localLayout, content.generationIdentity) {
        if (!localLayout.generationMatches) return@LaunchedEffect
        snapshotFlow {
            if (gridState.isScrollInProgress) null
            else gridState.viewportAnchor(localLayout, content.generationIdentity)
        }.filterNotNull().distinctUntilChanged().collect(callbacks.onViewportAnchorChanged)
    }
    DisposableEffect(gridState, localLayout, content.generationIdentity) {
        onDispose {
            if (localLayout.generationMatches) {
                gridState.viewportAnchor(localLayout, content.generationIdentity)
                    ?.let(currentCallbacks.value.onViewportAnchorChanged)
            }
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val configuredColumns = resolveTimelineColumnCount(maxWidth.value, gridConfiguration)
        val maximumColumns = resolveTimelineMaximumColumnCount(maxWidth.value, gridConfiguration.profile)
        val renderedColumns = provisionalColumns?.coerceAtMost(maximumColumns) ?: configuredColumns
        val density = LocalDensity.current
        val horizontalPaddingPx = with(density) { TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp.roundToPx() }
        val itemGapPx = with(density) { TIMELINE_GRID_ITEM_GAP_DP.dp.roundToPx() }
        val settledTileEdgePx = resolveTimelineTileEdgePx(
            constraints.maxWidth,
            renderedColumns,
            horizontalPaddingPx,
            itemGapPx,
        )
        val index = content.navigationIndex
        LaunchedEffect(index, renderedColumns, settledTileEdgePx, constraints.maxHeight, density, bottomOverlayClearanceDp) {
            navigation = if (index == null || index.size == 0) null else withContext(Dispatchers.Default) {
                TimelineNavigation(
                    index,
                    content.generationIdentity.query.direction,
                    renderedColumns,
                    (constraints.maxWidth - 2f * horizontalPaddingPx - (renderedColumns - 1) * itemGapPx) / renderedColumns,
                    constraints.maxHeight.toFloat(),
                    itemGapPx.toFloat(),
                    with(density) { (if (bottomOverlayClearanceDp > 0) bottomOverlayClearanceDp else 4f).dp.toPx() },
                    with(density) { 40.dp.toPx() },
                    itemGapPx.toFloat(),
                )
            }
        }
        val currentConfiguration = rememberUpdatedState(gridConfiguration)
        val currentRenderedColumns = rememberUpdatedState(renderedColumns)
        val currentMaximumColumns = rememberUpdatedState(maximumColumns)
        val currentLayout = rememberUpdatedState(localLayout)

        TimelineViewportDemandEffect(
            gridState,
            localLayout,
            content.generationIdentity,
            settledTileEdgePx,
            renderedColumns,
            localLayout.generationMatches,
            !placementPending,
            prefetchEligibility,
            previewPrefetchLifecycle,
        )

        if (localLayout.slots.isEmpty()) {
            TimelineSkeletonGrid(gridConfiguration, bottomOverlayClearanceDp, Modifier.fillMaxSize())
        }
        LazyVerticalGrid(
            columns = GridCells.Fixed(renderedColumns),
            state = gridState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("timeline-grid")
                .onGloballyPositioned { gridCoordinates = it }
                .pointerInput(gridState, content.generationIdentity) {
                    try {
                        detectTimelineGridZoom(
                            configuration = { currentConfiguration.value },
                            renderedColumns = { currentRenderedColumns.value },
                            maximumColumns = { currentMaximumColumns.value },
                            layout = { currentLayout.value },
                            gridState = gridState,
                            generationIdentity = content.generationIdentity,
                            onScrollGestureStarted = {
                                viewportInputEpoch += 1L
                                prefetchEligibility.begin(TimelinePrefetchInput.GRID)
                            },
                            onPointerGestureFinished = { prefetchEligibility.finish(TimelinePrefetchInput.GRID) },
                            onStep = { columns, anchor ->
                                prefetchEligibility.begin(TimelinePrefetchInput.GRID)
                                viewportInputEpoch += 1L
                                densityGeneration += 1L
                                provisionalColumns = columns
                                if (anchor != null) currentCallbacks.value.onReflowRequested(anchor)
                                densityGeneration
                            },
                            onFinished = { profile, columns, anchor, generation ->
                                coroutineScope.launch {
                                    val choice = TimelineGridColumnChoice.fixed(columns) ?: return@launch
                                    val result = currentCallbacks.value.onGridColumnsChanged(profile, choice)
                                    if (densityGeneration != generation) return@launch
                                    if (result == TimelineGridPreferenceWriteResult.FAILED) provisionalColumns = null
                                    if (anchor != null) currentCallbacks.value.onReflowRequested(anchor)
                                }
                            },
                        )
                    } finally {
                        prefetchEligibility.finish(TimelinePrefetchInput.GRID)
                    }
                },
            contentPadding = timelineContentPadding(bottomOverlayClearanceDp),
            horizontalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
            verticalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
        ) {
            items(
                count = localLayout.slots.size,
                key = { localLayout.slots[it].key },
                span = { slotIndex ->
                    when (val slot = localLayout.slots[slotIndex]) {
                        is TimelineLocalSlot.Header -> GridItemSpan(maxLineSpan)
                        is TimelineLocalSlot.LeadingCells -> GridItemSpan(slot.count.coerceAtMost(maxLineSpan))
                        else -> GridItemSpan(1)
                    }
                },
            ) { slotIndex ->
                val placementModifier = if (slotIndex == placementSlot) {
                    val requestedPlacement = requireNotNull(placement)
                    Modifier.onGloballyPositioned { coordinates ->
                        val grid = gridCoordinates?.takeIf { it.isAttached } ?: return@onGloballyPositioned
                        val info = gridState.layoutInfo
                        laidOutPlacement = TimelineLaidOutPlacement(
                            requestedPlacement.placementId,
                            localLayout.slots[slotIndex].key,
                            (grid.localPositionOf(coordinates, Offset.Zero).y - info.beforeContentPadding).roundToInt(),
                            info,
                        )
                    }
                } else Modifier
                when (val slot = localLayout.slots[slotIndex]) {
                    is TimelineLocalSlot.LeadingCells -> Box(Modifier)
                    is TimelineLocalSlot.Header -> TimelineDayHeader(slot.epochDay, locale, placementModifier)
                    is TimelineLocalSlot.Media -> {
                        val rendered = items.checkedItem(slot.pageIndex, content.generationIdentity, slot)?.item
                            ?: slot.item
                        TimelineTile(
                            rendered,
                            content.itemCount,
                            preview,
                            settledTileEdgePx,
                            renderIdentityMarkers,
                            placementModifier,
                        )
                    }
                }
            }
            if (items.loadState.append is LoadState.Error) {
                item(key = "append-error", span = { GridItemSpan(maxLineSpan) }) {
                    Button(
                        onClick = items::retry,
                        modifier = Modifier.fillMaxWidth().heightIn(min = MjSizes.minimumTouchTarget),
                    ) {
                        Text(stringResource(R.string.browse_timeline_retry_more))
                    }
                }
            }
        }

        val currentNavigationModel = navigation?.takeIf {
            it.days === index && it.direction == content.generationIdentity.query.direction
        }
        val handleNavigationModel = currentNavigationModel ?: navigation?.takeIf {
            it.direction == content.generationIdentity.query.direction
        }
        if (handleNavigationModel != null) {
            val activeFraction by remember(gridState, localLayout, handleNavigationModel) {
                derivedStateOf {
                    if (handleNavigationModel.maxScrollOffset > 0f && !gridState.canScrollForward &&
                        (localLayout.slots.lastOrNull() as? TimelineLocalSlot.Media)?.item?.globalOrdinal == content.itemCount - 1 &&
                        gridState.layoutInfo.visibleItemsInfo.any { it.key == localLayout.slots.last().key }) {
                        return@derivedStateOf 1f
                    }
                    val visible = gridState.layoutInfo.visibleItemsInfo.firstOrNull { info ->
                        localLayout.slots.getOrNull(info.index)?.key == info.key
                    }
                    val slot = visible?.let { localLayout.slots[it.index] }
                    val ordinal = when (slot) {
                        is TimelineLocalSlot.Header -> slot.globalOrdinal
                        is TimelineLocalSlot.Media -> slot.item.globalOrdinal
                        else -> 0
                    }
                    handleNavigationModel.viewportFraction(
                        ordinal,
                        slot is TimelineLocalSlot.Header,
                        visible?.let { -it.offset.y.toFloat() } ?: 0f,
                    )
                }
            }
            TimelineScrollHandle(
                activeFraction = activeFraction.toMillionths(),
                navigation = handleNavigationModel,
                navigationRequest = content.navigationRequest.takeIf { currentNavigationModel != null },
                viewportInputEpoch = viewportInputEpoch,
                bottomOverlayClearanceDp = bottomOverlayClearanceDp,
                onInteractionStarted = { prefetchEligibility.begin(TimelinePrefetchInput.HANDLE) },
                onInteractionFinished = { prefetchEligibility.finish(TimelinePrefetchInput.HANDLE) },
                onPositionSelected = { position, contentFraction, handleFraction ->
                    if (currentNavigationModel == null) return@TimelineScrollHandle null
                    val acceptedCursor = maxOf(
                        navigationSequence,
                        content.acceptedRequestCursor,
                        content.navigationRequest?.requestId ?: 0,
                    )
                    check(acceptedCursor < Long.MAX_VALUE) { "Timeline navigation request identity exhausted" }
                    navigationSequence = acceptedCursor + 1
                    val mediaSlotIndex = localLayout.mediaSlot(position.globalOrdinal)?.takeIf {
                        localLayout.generationMatches && localLayout.mediaAtSlot(it)?.epochDay == position.epochDay
                    }
                    val localItem = mediaSlotIndex?.let(localLayout::mediaAtSlot)
                    callbacks.onNavigationRequested(
                        TimelineNavigationRequest(
                            navigationSequence,
                            content.generationIdentity,
                            content.presentationRevision,
                            position,
                            localItem?.let {
                                TimelineViewportAnchor(
                                    it.position,
                                    it.presentationRevision,
                                    -position.scrollOffset,
                                    content.generationIdentity,
                                )
                            },
                            contentFraction,
                            handleFraction,
                        ),
                    )
                },
                modifier = Modifier.align(Alignment.CenterEnd).zIndex(1f),
            )
        }
        if (content.navigationFailed || content.navigationUnavailable ||
            content.navigationRequest?.status == TimelineNavigationStatus.PENDING || !localLayout.generationMatches) {
            val failed = content.navigationFailed || content.navigationUnavailable || items.loadState.refresh is LoadState.Error
            Text(
                stringResource(
                    when {
                        content.navigationUnavailable -> R.string.browse_timeline_navigation_unavailable
                        failed -> R.string.browse_timeline_page_unavailable
                        localLayout.slots.isEmpty() -> R.string.browse_timeline_loading
                        else -> R.string.browse_timeline_target_loading
                    },
                ),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .width((maxWidth - 56.dp).coerceAtLeast(48.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer)
                    .padding(8.dp)
                    .testTag(if (failed) "timeline-target-error" else "timeline-target-loading"),
                style = MaterialTheme.typography.labelLarge,
            )
        }
    }
}

private fun LazyPagingItems<TimelinePagingItem>.checkedItem(
    index: Int,
    generationIdentity: TimelineGenerationIdentity,
    expected: TimelineLocalSlot.Media,
): TimelinePagingItem? {
    if (expected.generationIdentity != generationIdentity || index !in 0 until itemCount) return null
    val snapshot = itemSnapshotList[index] ?: return null
    if (snapshot.generationIdentity != generationIdentity || snapshot.item.media.key != expected.item.media.key) return null
    return this[index]?.takeIf { item ->
        item.generationIdentity == generationIdentity && item.item.media.key == expected.item.media.key
    }
}

private data class TimelineLaidOutPlacement(
    val placementId: Long,
    val key: String,
    val offset: Int,
    val layout: LazyGridLayoutInfo,
)

private fun LazyGridState.viewportAnchor(
    layout: TimelineLocalLayout,
    generationIdentity: TimelineGenerationIdentity,
): TimelineViewportAnchor? {
    val visible = layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
        layout.mediaAtSlot(info.index)
            ?.takeIf { timelineTileSaveableKey(it.media.key) == info.key }
            ?.let { item -> info to item }
    } ?: return null
    return TimelineViewportAnchor(
        visible.second.position,
        visible.second.presentationRevision,
        visible.first.offset.y,
        generationIdentity,
    )
}

private fun Int.toLazyGridScrollOffset(): Int = when {
    this >= 0 -> -this
    this == Int.MIN_VALUE -> Int.MAX_VALUE
    else -> -this
}
