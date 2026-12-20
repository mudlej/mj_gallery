package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Remeasurement
import androidx.compose.ui.layout.RemeasurementModifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjHeaderScroll
import com.mudlej.mjgallery.design.mjLargeHeaderHeight
import com.mudlej.mjgallery.design.LocalMjVerticalHinge
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.mudlej.mjgallery.design.mjUnderHeader
import com.mudlej.mjgallery.design.MjHeaderSettle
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
    neighborLookup: PreviewNeighborLookup? = null,
    returnedKey: MediaKey? = null,
    headerScroll: MjHeaderScroll? = null,
    largeHeader: (@Composable () -> Unit)? = null,
    pinnedReturn: PinnedReturnTarget? = null,
) {
    val localLayout = windowLayout.forGeneration(content.generationIdentity)
    val gridState = rememberLazyListState()
    MjHeaderSettle(headerScroll, gridState)
    val headerHeight = if (largeHeader == null) 0.dp else mjLargeHeaderHeight()
    fun headerOffsetPx(): Int = headerScroll?.let { (it.heightPx - it.collapsedPx).roundToInt() } ?: 0
    val scope = rememberCoroutineScope()
    val currentCallbacks by rememberUpdatedState(callbacks)
    val currentContent by rememberUpdatedState(content)
    val currentLayout by rememberUpdatedState(localLayout)
    val locale = LocalConfiguration.current.locales[0]
    val layoutDirection = LocalLayoutDirection.current
    var provisionalColumns by remember { mutableStateOf<Int?>(null) }
    var densityGeneration by remember { mutableLongStateOf(0L) }
    var viewportInputEpoch by remember { mutableLongStateOf(0L) }
    var navigationSequence by remember { mutableLongStateOf(content.acceptedRequestCursor) }
    var appliedGeometry by remember { mutableStateOf<TimelineNavigation?>(null) }
    var placedPlacementId by remember { mutableStateOf<Long?>(null) }
    var initialPlacement by remember { mutableStateOf<Long?>(null) }
    var initialRequest by remember { mutableStateOf<Long?>(null) }
    val laidOutGeometry = remember { arrayOfNulls<TimelineNavigation>(1) }
    var reflowAnchor by remember { mutableStateOf<TimelineReflowTarget?>(null) }
    val prefetchEligibility = remember { TimelinePrefetchEligibility() }
    val framePlacement = remember {
        object : RemeasurementModifier {
            var measurement: Remeasurement? = null
            override fun onRemeasurementAvailable(remeasurement: Remeasurement) { measurement = remeasurement }
        }
    }

    LaunchedEffect(gridConfiguration) {
        if (gridConfiguration.choice.columns == provisionalColumns) provisionalColumns = null
    }
    BoxWithConstraints(modifier = modifier.fillMaxSize()
        .then(rememberPinnedReturnAnchor(pinnedReturn) { target, placed -> target.body = placed })) {
        val configuredColumns = resolveTimelineColumnCount(maxWidth.value, gridConfiguration)
        val maximumColumns = resolveTimelineMaximumColumnCount(maxWidth.value, gridConfiguration.profile)
        val columns = provisionalColumns?.coerceAtMost(maximumColumns) ?: configuredColumns
        val density = LocalDensity.current
        val padding = with(density) { TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp.roundToPx() }
        val gap = with(density) { TIMELINE_GRID_ITEM_GAP_DP.dp.roundToPx() }
        val gutter = resolveTimelineGutter(LocalMjVerticalHinge.current, constraints.maxWidth, columns, padding, gap,
            density.density, layoutDirection)
        val edge = gutter?.tileEdgePx ?: resolveTimelineTileEdgePx(constraints.maxWidth, columns, padding, gap)
        val bottom = with(density) { (if (bottomOverlayClearanceDp > 0) bottomOverlayClearanceDp else TIMELINE_GRID_ITEM_GAP_DP).dp.roundToPx() }
        val top = gap
        val header = with(density) { TIMELINE_DAY_HEADER_HEIGHT.roundToPx() }
        val index = content.navigationIndex
        val direction = content.generationIdentity.query.direction
        val grouped = content.generationIdentity.query.field.grouped
        val textMeasurer = rememberTextMeasurer(cacheSize = 0)
        val headerStyle = timelineDayHeaderStyle()
        val today = stringResource(R.string.browse_timeline_today)
        val yesterday = stringResource(R.string.browse_timeline_yesterday)
        val width = ((gutter?.startWidthPx ?: (constraints.maxWidth - 2 * padding)) - with(density) { (TIMELINE_DAY_HEADER_INSET * 2).roundToPx() })
            .coerceAtLeast(1)
        val headerHeightCache = remember(width, density.density, density.fontScale, headerStyle, locale, layoutDirection, textMeasurer) {
            TimelineDayHeaderHeightCache { label, widthPx ->
                textMeasurer.measure(
                    AnnotatedString(label),
                    style = headerStyle, constraints = Constraints(maxWidth = widthPx),
                ).size.height
            }
        }
        var prepared by remember { mutableStateOf<TimelineNavigation?>(null) }
        LaunchedEffect(index, direction, columns, edge, constraints.maxHeight, density, bottom, top, locale, headerStyle, grouped, gutter, width, headerHeightCache) {
            if (index == null || index.size == 0) return@LaunchedEffect
            prepared = withContext(Dispatchers.Default) {
                val heights = if (!grouped) null else IntArray(index.size) { displayDay ->
                    ensureActive()
                    val day = if (direction == TimelineDirection.NEWEST_FIRST) index.size - 1 - displayDay else displayDay
                    headerHeightCache.height(
                        dayLabel(index.epochDay(day), locale, today, yesterday),
                        width, density.density, density.fontScale, header,
                    )
                }
                TimelineNavigation(index, direction, columns, edge.toFloat(), constraints.maxHeight.toFloat(),
                    top.toFloat(), bottom.toFloat(), header.toFloat(), gap.toFloat(), headerHeightsPx = heights, grouped = grouped)
            }
        }
        val fullGeometry = prepared?.takeIf {
            it.days.presentationRevision == content.presentationRevision && it.direction == direction && it.grouped == grouped &&
                it.columns == columns && it.tileEdgePx == edge.toFloat() && it.viewportHeightPx == constraints.maxHeight.toFloat() &&
                it.bottomPaddingPx == bottom.toFloat() && it.topPaddingPx == top.toFloat()
        }
        val fallback = remember(localLayout, columns, edge, constraints.maxHeight, bottom, top, header, direction, grouped) {
            val values = localLayout.slots.filterIsInstance<TimelineLocalSlot.Media>().map { it.item }
            if (values.isEmpty()) null else {
                val builder = TimelineDayIndex.Builder(content.presentationRevision, content.generationIdentity.query.dayZoneId)
                values.groupingBy { it.epochDay }.eachCount().toSortedMap().forEach { (day, count) -> builder.append(day, count) }
                TimelineNavigation(builder.build(), direction, columns, edge.toFloat(), constraints.maxHeight.toFloat(),
                    top.toFloat(), bottom.toFloat(), header.toFloat(), gap.toFloat(), values.first().globalOrdinal, grouped = grouped)
            }
        }
        val navigation = fullGeometry ?: fallback
        largeHeader?.invoke()
        if (navigation == null) {
            TimelineSkeletonGrid(gridConfiguration, bottomOverlayClearanceDp, Modifier.fillMaxSize(), headerHeight)
            return@BoxWithConstraints
        }
        val currentNavigation by rememberUpdatedState(navigation)
        val currentColumns by rememberUpdatedState(columns)
        val currentMaximum by rememberUpdatedState(maximumColumns)
        val currentConfiguration by rememberUpdatedState(gridConfiguration)
        val visibleMedia = callbacks.visibleMedia
        DisposableEffect(visibleMedia, gridState) {
            val visible = { if (currentContent.settledPlacement != null) null
                else gridState.visibleMediaKeys(currentNavigation, currentLayout) }
            visibleMedia?.attach(visible)
            onDispose { visibleMedia?.detach(visible) }
        }
        val placement = content.settledPlacement
        val pendingRequest = content.navigationRequest?.takeIf { placement == null &&
            it.status == TimelineNavigationStatus.PENDING && it.presentationRevision == content.presentationRevision }
        val firstBeforeGeometryChange = remember(navigation) { gridState.layoutInfo.visibleItemsInfo.firstOrNull() }
        val laidOut = laidOutGeometry[0]
        if (appliedGeometry == null && placement != null && !placement.viewerReturn && initialPlacement != placement.placementId) {
            val ordinal = placement.position.globalOrdinal.coerceIn(navigation.firstOrdinal, navigation.ordinal(navigation.days.size) - 1)
            val line = navigation.lineAt(ordinal, placement.header && ordinal == navigation.ordinal(navigation.dayAtOrdinal(ordinal)))
            SideEffect {
                initialPlacement = placement.placementId
                gridState.requestScrollToItem(line, -placement.pixelOffset)
            }
        } else if (appliedGeometry == null && pendingRequest != null && initialRequest != pendingRequest.requestId) {
            val (line, offset) = navigation.carriedLine(pendingRequest.position.globalOrdinal, pendingRequest.position.header,
                -pendingRequest.position.scrollOffset)
            SideEffect {
                initialRequest = pendingRequest.requestId
                gridState.requestScrollToItem(line, offset)
            }
        } else if (laidOut != null && laidOut !== navigation) {
            val carried = remember(navigation) {
                carriedViewport(laidOut, navigation, firstBeforeGeometryChange,
                    placement?.takeUnless { it.placementId == placedPlacementId || it.viewerReturn }, reflowAnchor,
                    pendingRequest?.position)
            }
            SideEffect {
                if (laidOutGeometry[0] === laidOut) carried?.let { (line, offset) -> gridState.requestScrollToItem(line, offset) }
            }
        }
        SideEffect { laidOutGeometry[0] = navigation }

        LaunchedEffect(navigation, placement) {
            val previous = appliedGeometry
            val requested = placement?.takeUnless { it.placementId == placedPlacementId }
            val oldFirst = if (previous !== navigation) firstBeforeGeometryChange
                else gridState.layoutInfo.visibleItemsInfo.firstOrNull()
            val oldOrdinal = if (previous != null && oldFirst != null && oldFirst.index < previous.lineCount)
                previous.ordinalAtLine(oldFirst.index) else
                localLayout.slots.filterIsInstance<TimelineLocalSlot.Media>().firstOrNull()?.item?.globalOrdinal ?: navigation.firstOrdinal
            val semanticAnchor = reflowAnchor
            val pending = pendingRequest?.position?.takeIf { requested == null && semanticAnchor == null }
            val ordinal = requested?.position?.globalOrdinal ?: semanticAnchor?.globalOrdinal ?: pending?.globalOrdinal ?: oldOrdinal
            val isHeader = requested?.header ?: pending?.header ?: (semanticAnchor == null &&
                (if (previous == null) localLayout.slots.filterIsInstance<TimelineLocalSlot.Media>().firstOrNull()?.item?.startsEpochDay == true
                else oldFirst?.let { previous.isHeader(it.index) } == true))
            val offset = requested?.pixelOffset ?: semanticAnchor?.anchor?.pixelOffset ?: pending?.let { -it.scrollOffset }
                ?: oldFirst?.offset ?: 0
            val bounded = ordinal.coerceIn(navigation.firstOrdinal, navigation.ordinal(navigation.days.size) - 1)
            if (requested?.viewerReturn == true) {
                val origin = requested.previousViewport?.takeIf {
                    it.globalOrdinal != null && localLayout.mediaSlot(it.position.key) != null
                }
                if (previous == null && origin != null) {
                    gridState.scrollToItem(navigation.lineAt(requireNotNull(origin.globalOrdinal)), -origin.pixelOffset)
                    framePlacement.measurement?.forceRemeasure()
                } else if (previous !== navigation && previous != null) {
                    val prior = oldOrdinal.coerceIn(navigation.firstOrdinal, navigation.ordinal(navigation.days.size) - 1)
                    val priorHeader = oldFirst?.let { previous.isHeader(it.index) } == true &&
                        prior == navigation.ordinal(navigation.dayAtOrdinal(prior))
                    gridState.scrollToItem(navigation.lineAt(prior, priorHeader), -(oldFirst?.offset ?: 0))
                    framePlacement.measurement?.forceRemeasure()
                }
                val targetLine = navigation.lineAt(requested.position.globalOrdinal)
                val info = gridState.layoutInfo
                val row = info.visibleItemsInfo.firstOrNull { it.index == targetLine }
                viewerReturnScrollOffset(row?.offset, row?.let { it.offset + it.size },
                    info.viewportStartOffset, info.viewportEndOffset, edge, headerOffsetPx())?.let { centered ->
                    gridState.scrollToItem(targetLine, centered)
                    framePlacement.measurement?.forceRemeasure()
                }
                appliedGeometry = navigation
                reflowAnchor = null
            } else if (previous !== navigation || requested != null || semanticAnchor != null) {
                val completeHeader = isHeader && bounded == navigation.ordinal(navigation.dayAtOrdinal(bounded))
                gridState.scrollToItem(navigation.lineAt(bounded, completeHeader), -offset)
                framePlacement.measurement?.forceRemeasure()
                appliedGeometry = navigation
                reflowAnchor = null
            }
        }
        val terminalMiss = pagingGenerationIdentity == content.generationIdentity && !localLayout.generationMatches &&
            items.loadState.refresh.let { refresh -> refresh is LoadState.Error || refresh is LoadState.NotLoading &&
                items.itemCount == 0 && items.loadState.append.endOfPaginationReached && items.loadState.prepend.endOfPaginationReached }
        LaunchedEffect(placement, navigation, localLayout, pagingGenerationIdentity, terminalMiss) {
            val requested = placement?.takeUnless { it.placementId == placedPlacementId } ?: return@LaunchedEffect
            if (terminalMiss) callbacks.onPlacementRejected(requested.placementId)
            if (!localLayout.generationMatches || pagingGenerationIdentity != content.generationIdentity) return@LaunchedEffect
            val slot = localLayout.mediaSlot(requested.position.position.key)
            val placedItem = slot?.let(localLayout::mediaAtSlot)?.takeIf {
                it.globalOrdinal == requested.position.globalOrdinal &&
                    it.media.key == requested.position.position.key
            }
            if (placedItem == null) {
                if (items.loadState.refresh is LoadState.NotLoading) callbacks.onPlacementRejected(requested.placementId)
                return@LaunchedEffect
            }
            val ordinal = requested.position.globalOrdinal
            val placementLine = navigation.lineAt(ordinal, requested.header)
            val mediaLine = navigation.lineAt(ordinal)
            val measuredRow = snapshotFlow {
                val info = gridState.layoutInfo
                val shown = headerOffsetPx()
                val placementRow = info.visibleItemsInfo.firstOrNull { it.index == placementLine }
                val mediaRow = info.visibleItemsInfo.firstOrNull { it.index == mediaLine }
                mediaRow?.takeIf {
                    placementRow != null &&
                        (if (requested.viewerReturn) {
                            viewerReturnScrollOffset(it.offset, it.offset + it.size,
                                info.viewportStartOffset, info.viewportEndOffset, it.size, shown) == null ||
                                it.size > info.viewportEndOffset - shown - info.viewportStartOffset
                        } else placementRow.offset == requested.pixelOffset || !gridState.canScrollForward)
                } to (requested.viewerReturn || gridState.isScrollInProgress)
            }.onEach { (row, busy) ->
                if (row == null && !busy) {
                    gridState.scrollToItem(placementLine, -requested.pixelOffset)
                    framePlacement.measurement?.forceRemeasure()
                }
            }.mapNotNull { it.first }.first()
            val anchor = TimelineViewportAnchor(
                placedItem.position,
                placedItem.presentationRevision,
                measuredRow.offset,
                content.generationIdentity,
                placedItem.globalOrdinal,
            )
            placedPlacementId = requested.placementId
            callbacks.onPlacementAcknowledged(requested.placementId, anchor)
            if (requested.viewerReturn) gridState.timelineAnchor(navigation, localLayout, content.generationIdentity)
                ?.let(callbacks.onViewerReturnViewportPlaced)
        }
        LaunchedEffect(navigation, localLayout, content.generationIdentity) {
            snapshotFlow {
                if (!localLayout.generationMatches || gridState.isScrollInProgress) null else
                    gridState.timelineAnchor(navigation, localLayout, content.generationIdentity)
            }.filterNotNull().distinctUntilChanged().collect { currentCallbacks.onViewportAnchorChanged(it) }
        }
        DisposableEffect(gridState) {
            onDispose {
                if (currentLayout.generationMatches) gridState.timelineAnchor(currentNavigation, currentLayout,
                    currentContent.generationIdentity)?.let(currentCallbacks.onViewportAnchorChanged)
            }
        }
        LaunchedEffect(fullGeometry, localLayout, content.generationIdentity, content.contentOutdated) {
            if (fullGeometry == null || content.contentOutdated) return@LaunchedEffect
            val loaded = localLayout.loadedOrdinals()
            snapshotFlow {
                var lowest = Int.MAX_VALUE
                var highestLine = -1
                gridState.layoutInfo.visibleItemsInfo.forEach {
                    if (it.index < navigation.lineCount && !navigation.isHeader(it.index)) {
                        lowest = minOf(lowest, navigation.ordinalAtLine(it.index))
                        highestLine = maxOf(highestLine, it.index)
                    }
                }
                if (highestLine < 0) null else timelineViewportDemand(lowest, navigation.lastOrdinalAtLine(highestLine), loaded) {
                    items.loadState.let { it.refresh is LoadState.Error || it.append is LoadState.Error || it.prepend is LoadState.Error }
                }
            }.distinctUntilChanged().filterNotNull().collect { ordinal ->
                currentCallbacks.onViewportDemand(ordinal, content.generationIdentity, content.presentationRevision, loaded)
            }
        }
        if (pinnedReturn != null) PinnedReturnEffect(pinnedReturn, gridState, headerScroll, constraints.maxHeight - bottom, gap,
            ready = {
                val shown = currentContent
                appliedGeometry != null && shown.settledPlacement.let { it == null || it.placementId == placedPlacementId } &&
                    shown.navigationRequest?.takeIf { it.status == TimelineNavigationStatus.PENDING &&
                        it.presentationRevision == shown.presentationRevision } == null
            },
        ) {
            framePlacement.measurement?.forceRemeasure()
            if (currentLayout.generationMatches) gridState.timelineAnchor(currentNavigation, currentLayout,
                currentContent.generationIdentity)?.let(currentCallbacks.onViewerReturnViewportPlaced)
        }
        TimelineViewportDemandEffect(gridState, navigation, localLayout, content.generationIdentity,
            edge, columns, localLayout.generationMatches, placement == null, prefetchEligibility, previewPrefetchLifecycle,
            neighborLookup)

        fun beginInput() {
            viewportInputEpoch++
            currentCallbacks.onScrollStarted()
        }
        fun densityAnchor(centroid: Offset): TimelineReflowTarget? {
            val model = currentNavigation
            val row = gridState.layoutInfo.visibleItemsInfo.filter { it.index < model.lineCount && !model.isHeader(it.index) }
                .minByOrNull { kotlin.math.abs(it.offset + it.size / 2f - centroid.y) } ?: return null
            val contentWidth = constraints.maxWidth - 2 * padding
            val x = if (layoutDirection == LayoutDirection.Ltr) centroid.x - padding else constraints.maxWidth - padding - centroid.x
            val column = gutter?.columnAt(x, contentWidth)
                ?: (x / (contentWidth.toFloat() / model.columns)).toInt().coerceIn(0, model.columns - 1)
            val first = model.ordinalAtLine(row.index)
            val ordinal = (first + column).coerceAtMost(model.ordinal(model.dayAtLine(row.index) + 1) - 1)
            val item = currentLayout.mediaSlot(ordinal)?.let(currentLayout::mediaAtSlot) ?: return null
            val shown = headerOffsetPx()
            return TimelineReflowTarget(TimelineViewportAnchor(item.position, item.presentationRevision, row.offset + shown,
                currentContent.generationIdentity, ordinal), ordinal)
        }
        TimelineRows(navigation, gridState, content.itemCount,
            mediaAt = { ordinal ->
                localLayout.mediaSlot(ordinal)?.let { slotIndex ->
                    val slot = localLayout.slots[slotIndex] as TimelineLocalSlot.Media
                    items.takeUnless { content.contentOutdated }?.checkedItem(slot.pageIndex, content.generationIdentity, slot.item)?.item
                        ?: slot.item
                }
            }, preview, locale, timelineContentPadding(bottomOverlayClearanceDp),
            Modifier.fillMaxSize().mjUnderHeader(headerScroll).then(framePlacement).pointerInput(gridState, constraints.maxWidth, layoutDirection) {
                try {
                    detectDiscreteGridZoom(
                        profileAtStart = { currentConfiguration.profile }, renderedColumns = { currentColumns },
                        maximumColumns = { currentMaximum }, anchorAt = ::densityAnchor,
                        gestureAllowed = { currentLayout.generationMatches },
                        onScrollGestureStarted = { beginInput(); prefetchEligibility.begin(TimelinePrefetchInput.GRID) },
                        onPointerGestureFinished = { prefetchEligibility.finish(TimelinePrefetchInput.GRID) },
                        onStep = { count, anchor ->
                            beginInput()
                            densityGeneration++
                            provisionalColumns = count
                            reflowAnchor = anchor
                            anchor?.let { currentCallbacks.onReflowRequested(it) }
                            densityGeneration
                        },
                        onFinished = { profile, count, anchor, generation ->
                            scope.launch {
                                val choice = TimelineGridColumnChoice.fixed(count) ?: return@launch
                                val result = currentCallbacks.onGridColumnsChanged(profile, choice)
                                if (densityGeneration != generation) return@launch
                                if (result == TimelineGridPreferenceWriteResult.FAILED) {
                                    reflowAnchor = anchor
                                    provisionalColumns = null
                                } else if (currentConfiguration.choice.columns == count) {
                                    provisionalColumns = null
                                }
                            }
                        },
                    )
                } finally { prefetchEligibility.finish(TimelinePrefetchInput.GRID) }
            }, renderIdentityMarkers, returnedKey, gutter)

        if (fullGeometry != null) {
            val activeFraction by remember(navigation) { derivedStateOf { gridState.timelineFraction(navigation) } }
            val activeDay by remember(navigation) { derivedStateOf { gridState.timelineDay(navigation) } }
            TimelineScrollHandle(
                activeFraction.toMillionths(), navigation, bottomOverlayClearanceDp,
                activeDay = activeDay,
                navigationRequest = content.navigationRequest,
                viewportFraction = { gridState.timelineFraction(currentNavigation) },
                viewportInputEpoch = viewportInputEpoch,
                onInteractionStarted = {
                    prefetchEligibility.begin(TimelinePrefetchInput.HANDLE)
                },
                onInteractionFinished = {
                    prefetchEligibility.finish(TimelinePrefetchInput.HANDLE)
                },
                onPositionSelected = { position, fraction, handle ->
                    val model = currentNavigation
                    val local = currentLayout.mediaSlot(position.globalOrdinal)
                        ?.let(currentLayout::mediaAtSlot)
                        ?.takeIf { item ->
                            item.globalOrdinal == position.globalOrdinal && item.epochDay == position.epochDay
                        }
                        ?.let { item ->
                            TimelineViewportAnchor(
                                item.position,
                                item.presentationRevision,
                                -position.scrollOffset,
                                currentContent.generationIdentity,
                                item.globalOrdinal,
                            )
                        }
                    navigationSequence = maxOf(navigationSequence, currentContent.acceptedRequestCursor) + 1
                    val pending = TimelineNavigationRequest(
                        navigationSequence,
                        currentContent.generationIdentity,
                        currentContent.presentationRevision,
                        position,
                        localAnchor = local,
                        contentFraction = fraction,
                        handleFraction = handle,
                    )
                    val accepted = currentCallbacks.onNavigationRequested(pending)
                    if (accepted != null) {
                        val line = model.lineAt(position.globalOrdinal, position.header)
                        gridState.requestScrollToItem(line, position.scrollOffset)
                        framePlacement.measurement?.forceRemeasure()
                        if (handle != null && local != null) {
                            val placementRow = gridState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == line }
                            val mediaRow = gridState.layoutInfo.visibleItemsInfo.firstOrNull {
                                it.index == model.lineAt(position.globalOrdinal)
                            }
                            if (placementRow != null && mediaRow != null &&
                                (placementRow.offset == -position.scrollOffset || !gridState.canScrollForward)) {
                                currentCallbacks.onLocalNavigationPlaced(
                                    accepted.requestId,
                                    local.copy(pixelOffset = mediaRow.offset),
                                )
                            }
                        }
                    }
                    accepted
                },
                modifier = Modifier.align(Alignment.CenterEnd).zIndex(1f)
                    .then(gutter?.let { Modifier.width(with(density) { (it.endWidthPx + padding).toDp() }) } ?: Modifier),
            )
        }
        val failed = content.navigationFailed || content.navigationUnavailable ||
            items.loadState.refresh is LoadState.Error || items.loadState.append is LoadState.Error || items.loadState.prepend is LoadState.Error
        if (failed) {
            Text(stringResource(if (content.navigationUnavailable) R.string.browse_timeline_navigation_unavailable else R.string.browse_timeline_page_unavailable),
                modifier = Modifier.align(Alignment.TopStart).width(gutter?.let { with(density) { it.startWidthPx.toDp() } }
                    ?: (maxWidth - 56.dp).coerceAtLeast(48.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainer).padding(8.dp).testTag("timeline-target-error"),
                style = MaterialTheme.typography.labelLarge)
        }
    }
}

private fun LazyPagingItems<TimelinePagingItem>.checkedItem(
    index: Int,
    generationIdentity: TimelineGenerationIdentity,
    expected: TimelinePageItem,
): TimelinePagingItem? {
    if (index !in 0 until itemCount) return null
    val snapshot = itemSnapshotList[index] ?: return null
    if (snapshot.generationIdentity != generationIdentity || snapshot.item.media.key != expected.media.key) return null
    return this[index]?.takeIf { it.generationIdentity == generationIdentity && it.item.media.key == expected.media.key }
}

private fun carriedViewport(
    previous: TimelineNavigation,
    next: TimelineNavigation,
    oldFirst: LazyListItemInfo?,
    requested: TimelineSettledPlacement?,
    reflow: TimelineReflowTarget?,
    pending: TimelineNavigationPosition?,
): Pair<Int, Int>? {
    val (ordinal, header, offset) = when {
        requested != null -> Triple(requested.position.globalOrdinal, requested.header, requested.pixelOffset)
        reflow != null -> Triple(reflow.globalOrdinal, false, reflow.anchor.pixelOffset)
        pending != null -> Triple(pending.globalOrdinal, pending.header, -pending.scrollOffset)
        oldFirst != null && oldFirst.index < previous.lineCount ->
            Triple(previous.ordinalAtLine(oldFirst.index), previous.isHeader(oldFirst.index), oldFirst.offset)
        else -> return null
    }
    return next.carriedLine(ordinal, header, offset)
}

private fun TimelineNavigation.carriedLine(ordinal: Int, header: Boolean, pixelOffset: Int): Pair<Int, Int> {
    val bounded = ordinal.coerceIn(firstOrdinal, ordinal(days.size) - 1)
    return lineAt(bounded, header && bounded == ordinal(dayAtOrdinal(bounded))) to -pixelOffset
}

internal class TimelineDayHeaderHeightCache(
    private val measure: (label: String, widthPx: Int) -> Int,
) {
    private data class Configuration(
        val widthPx: Int,
        val density: Float,
        val fontScale: Float,
        val minimumHeightPx: Int,
    )

    private var configuration: Configuration? = null
    private val heights = HashMap<String, Int>()

    @Synchronized
    fun height(label: String, widthPx: Int, density: Float, fontScale: Float, minimumHeightPx: Int): Int {
        val next = Configuration(widthPx, density, fontScale, minimumHeightPx)
        if (next != configuration) {
            heights.clear()
            configuration = next
        }
        return heights.getOrPut(label) { maxOf(minimumHeightPx, measure(label, widthPx)) }
    }
}
