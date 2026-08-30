package com.mudlej.mjgallery.feature.browse

import android.text.format.DateUtils
import android.text.BidiFormatter
import android.text.format.DateFormat as AndroidDateFormat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.paging.ItemSnapshotList
import androidx.paging.LoadState
import com.mudlej.mjgallery.domain.media.TimelineIndex
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.MjPermissionState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import java.text.SimpleDateFormat
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import java.text.DateFormat
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

@Composable
fun TimelineScreen(
    state: TimelineScreenState,
    items: LazyPagingItems<MediaTile>,
    gridConfiguration: TimelineGridConfiguration,
    callbacks: TimelineCallbacks,
    preview: TimelinePreview,
    modifier: Modifier = Modifier,
    layoutRegions: List<MjRootLayoutRegion> = emptyList(),
) {
    val contentState = state as? TimelineScreenState.Content
    val pagingRefreshFailed =
        contentState != null &&
            items.itemSnapshotList.items.isNotEmpty() &&
            items.loadState.refresh is LoadState.Error
    val partialScope = when (state) {
        is TimelineScreenState.Content -> state.scope
        is TimelineScreenState.Empty -> state.scope
        else -> null
    }?.takeIf { it.isPartial }

    MjRegionAwareRootLayout(
        layoutRegions = layoutRegions,
        ready = state is TimelineScreenState.Content,
        modifier = modifier,
        header = {
            MjTopAppBar(
                title = stringResource(R.string.browse_title_timeline),
                actions = {
                    if (partialScope != null) {
                        MjTopAppBarIconButton(
                            glyph = MjIconGlyph.MANAGE_ACCESS,
                            contentDescription = stringResource(R.string.browse_timeline_change_access),
                            onClick = callbacks.onChangeAccess,
                        )
                    }
                    if (contentState?.refreshFailed == true || pagingRefreshFailed) {
                        MjTopAppBarIconButton(
                            glyph = MjIconGlyph.REFRESH,
                            contentDescription = stringResource(R.string.browse_timeline_retry),
                            onClick = if (pagingRefreshFailed) items::retry else callbacks.onRetry,
                        )
                    }
                    MjTopAppBarIconButton(
                        glyph = MjIconGlyph.SETTINGS,
                        contentDescription = stringResource(com.mudlej.mjgallery.design.R.string.design_settings),
                        onClick = callbacks.onOpenSettings,
                    )
                },
            )
        },
    ) { regionIndex, regionCount, bottomOverlayClearanceDp, regionModifier ->
        TimelineBody(
            state = state,
            items = items,
            gridConfiguration = gridConfiguration,
            callbacks = callbacks,
            preview = preview,
            regionIndex = regionIndex,
            regionCount = regionCount,
            bottomOverlayClearanceDp = bottomOverlayClearanceDp,
            modifier = regionModifier,
        )
    }
}

@Composable
private fun TimelineBody(
    state: TimelineScreenState,
    items: LazyPagingItems<MediaTile>,
    gridConfiguration: TimelineGridConfiguration,
    callbacks: TimelineCallbacks,
    preview: TimelinePreview,
    regionIndex: Int,
    regionCount: Int,
    bottomOverlayClearanceDp: Float,
    modifier: Modifier,
) {
    when (state) {
        TimelineScreenState.Bootstrapping ->
            TimelineSkeletonGrid(
                gridConfiguration = gridConfiguration,
                bottomOverlayClearanceDp = bottomOverlayClearanceDp,
                modifier = modifier,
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
            val hasRetainedItems = items.itemSnapshotList.items.isNotEmpty()
            when {
                hasRetainedItems -> TimelineGrid(
                    items = items,
                    timelineIndex = state.timelineIndex,
                    gridConfiguration = gridConfiguration,
                    onGridColumnsChanged = callbacks.onGridColumnsChanged,
                    preview = preview,
                    regionIndex = regionIndex,
                    regionCount = regionCount,
                    bottomOverlayClearanceDp = bottomOverlayClearanceDp,
                    modifier = modifier,
                )
                items.loadState.refresh is LoadState.Error -> MjErrorState(
                    message = stringResource(R.string.browse_timeline_page_unavailable),
                    onRetry = items::retry,
                    modifier = modifier,
                )
                items.loadState.refresh is LoadState.Loading ->
                    TimelineSkeletonGrid(
                        gridConfiguration = gridConfiguration,
                        bottomOverlayClearanceDp = bottomOverlayClearanceDp,
                        modifier = modifier,
                    )
                else -> TimelineGrid(
                    items = items,
                    timelineIndex = state.timelineIndex,
                    gridConfiguration = gridConfiguration,
                    onGridColumnsChanged = callbacks.onGridColumnsChanged,
                    preview = preview,
                    regionIndex = regionIndex,
                    regionCount = regionCount,
                    modifier = modifier,
                    bottomOverlayClearanceDp = bottomOverlayClearanceDp,
                )
            }
        }
    }
}

@Composable
private fun TimelineSkeletonGrid(
    gridConfiguration: TimelineGridConfiguration,
    bottomOverlayClearanceDp: Float,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(
                resolveTimelineColumnCount(maxWidth.value, gridConfiguration),
            ),
            modifier = Modifier.fillMaxSize().testTag("timeline-skeleton-grid"),
            contentPadding = PaddingValues(
                start = TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp,
                top = TIMELINE_GRID_ITEM_GAP_DP.dp,
                end = TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp,
                bottom = if (bottomOverlayClearanceDp > 0f) {
                    bottomOverlayClearanceDp.dp
                } else {
                    TIMELINE_GRID_ITEM_GAP_DP.dp
                },
            ),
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
                            shape = MaterialTheme.shapes.small,
                            edgeColor = MaterialTheme.colorScheme.onSurface,
                        ),
                )
            }
        }
    }
}

@Composable
private fun TimelinePlaceholderTile() {
    Box(
        Modifier
            .testTag("timeline-content-placeholder")
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .timelineInnerEdgeScrim(
                shape = MaterialTheme.shapes.small,
                edgeColor = MaterialTheme.colorScheme.onSurface,
            ),
    )
}

@Composable
private fun TimelineGrid(
    items: LazyPagingItems<MediaTile>,
    timelineIndex: TimelineIndex,
    gridConfiguration: TimelineGridConfiguration,
    onGridColumnsChanged:
        suspend (TimelineGridProfile, TimelineGridColumnChoice) -> TimelineGridPreferenceWriteResult,
    preview: TimelinePreview,
    regionIndex: Int,
    regionCount: Int,
    modifier: Modifier,
    bottomOverlayClearanceDp: Float,
) {
    val gridState = rememberLazyGridState()
    val settlementScope = rememberCoroutineScope()
    val snapshot = items.itemSnapshotList
    val snapshotIdentity = remember { TimelineSnapshotIdentity(snapshot.items) }
    val snapshotToken = snapshotIdentity.tokenFor(snapshot.items)
    val timelineItemCount = minOf(timelineIndex.itemCount, snapshot.size)
    val countPerRegion = ceil(
        timelineItemCount.toDouble() / regionCount.coerceAtLeast(1),
    ).toInt()
    val start = regionIndex * countPerRegion
    val end = minOf(timelineItemCount, start + countPerRegion)
    val locale = LocalConfiguration.current.locales[0]
    val density = LocalDensity.current
    val scrollSteps = remember(timelineIndex, start, end) {
        resolveTimelineScrollSteps(timelineIndex, start, end)
    }
    val timelineDaysByStart = remember(timelineIndex) {
        timelineIndex.days.associateBy { day -> day.startIndex }
    }
    var latestGeneration by remember { mutableLongStateOf(0L) }
    var provisionalGrid by remember { mutableStateOf<ProvisionalTimelineGrid?>(null) }
    var pendingAnchor by remember { mutableStateOf<PendingTimelineGridAnchor?>(null) }

    LaunchedEffect(gridConfiguration) {
        val provisional = provisionalGrid ?: return@LaunchedEffect
        if (
            provisional.profile != gridConfiguration.profile ||
            gridConfiguration.choice.columns == provisional.columns
        ) {
            provisionalGrid = null
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val configuredColumns = resolveTimelineColumnCount(maxWidth.value, gridConfiguration)
        val maximumColumns = resolveTimelineMaximumColumnCount(
            availableWidthDp = maxWidth.value,
            profile = gridConfiguration.profile,
        )
        val renderedColumns = provisionalGrid
            ?.takeIf { it.profile == gridConfiguration.profile }
            ?.columns
            ?.coerceAtMost(maximumColumns)
            ?: configuredColumns
        val bottomPaddingDp = if (bottomOverlayClearanceDp > 0f) {
            bottomOverlayClearanceDp
        } else {
            TIMELINE_GRID_ITEM_GAP_DP
        }
        val scrollModel = remember(
            timelineIndex,
            start,
            end,
            renderedColumns,
            maxWidth,
            maxHeight,
            density.density,
            bottomPaddingDp,
        ) {
            with(density) {
                val gapPx = TIMELINE_GRID_ITEM_GAP_DP.dp.toPx()
                val horizontalPaddingPx = TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp.toPx()
                val tileEdgePx = (
                    maxWidth.toPx() -
                        horizontalPaddingPx * 2f -
                        gapPx * (renderedColumns - 1)
                    ) / renderedColumns
                resolveTimelineScrollModel(
                    timelineIndex = timelineIndex,
                    start = start,
                    end = end,
                    columns = renderedColumns,
                    tileEdgePx = tileEdgePx,
                    viewportHeightPx = maxHeight.toPx(),
                    topPaddingPx = gapPx,
                    bottomPaddingPx = bottomPaddingDp.dp.toPx(),
                    headerHeightPx = 40.dp.toPx(),
                    gapPx = gapPx,
                )
            }
        }
        val activeContentFraction by remember(gridState, scrollModel) {
            derivedStateOf {
                resolveTimelineScrollFraction(
                    model = scrollModel,
                    firstVisibleLazyIndex = gridState.firstVisibleItemIndex,
                    firstVisibleScrollOffset = gridState.firstVisibleItemScrollOffset,
                )
            }
        }
        val activeStepIndex by remember(gridState, scrollSteps) {
            derivedStateOf {
                if (scrollSteps.isEmpty()) {
                    0
                } else {
                    resolveTimelineScrollStepIndex(
                        steps = scrollSteps,
                        firstVisibleLazyIndex = gridState.firstVisibleItemIndex,
                    ).coerceIn(scrollSteps.indices)
                }
            }
        }
        val currentConfiguration = rememberUpdatedState(gridConfiguration)
        val currentRenderedColumns = rememberUpdatedState(renderedColumns)
        val currentAvailableWidthDp = rememberUpdatedState(maxWidth.value)
        val currentFinishedCallback = rememberUpdatedState(onGridColumnsChanged)
        val currentSnapshot = rememberUpdatedState(snapshot)
        val currentSnapshotToken = rememberUpdatedState(snapshotToken)
        val applyProvisional = rememberUpdatedState(
            newValue = {
                    profile: TimelineGridProfile,
                    columns: Int,
                    anchor: TimelineGridAnchor?,
                    generation: Long?,
                ->
                val resolvedGeneration = generation ?: latestGeneration.inc().also {
                    latestGeneration = it
                }
                val retainedAnchor = anchor ?: provisionalGrid
                    ?.takeIf { it.generation == resolvedGeneration }
                    ?.anchor
                provisionalGrid = ProvisionalTimelineGrid(
                    profile = profile,
                    columns = columns,
                    anchor = retainedAnchor,
                    generation = resolvedGeneration,
                )
                if (retainedAnchor != null) {
                    pendingAnchor = PendingTimelineGridAnchor(
                        anchor = retainedAnchor,
                        generation = resolvedGeneration,
                    )
                }
                resolvedGeneration
            },
        )

        LaunchedEffect(pendingAnchor, snapshotToken, timelineIndex, start, end, renderedColumns) {
            val pending = pendingAnchor ?: return@LaunchedEffect
            val anchor = pending.anchor
            val targetIndex = if (sameTimelineSnapshot(anchor.snapshot, snapshot)) {
                anchor.fallbackIndex
            } else {
                withContext(Dispatchers.Default) {
                    resolveTimelineReplacementLazyIndex(
                        snapshot = snapshot,
                        timelineIndex = timelineIndex,
                        start = start,
                        end = end,
                        key = anchor.key,
                    )
                } ?: anchor.fallbackIndex
            }
            val totalItems = snapshotFlow { gridState.layoutInfo.totalItemsCount }
                .first { it > 0 || snapshot.isEmpty() }
            if (
                pendingAnchor != pending ||
                latestGeneration != pending.generation ||
                currentSnapshotToken.value !== snapshotToken ||
                !sameTimelineSnapshot(currentSnapshot.value, snapshot)
            ) {
                return@LaunchedEffect
            }
            if (totalItems > 0) {
                gridState.requestScrollToItem(
                    index = targetIndex.coerceIn(0, totalItems - 1),
                    scrollOffset = anchor.scrollOffset,
                )
            }
            if (pendingAnchor == pending) pendingAnchor = null
        }

        LazyVerticalGrid(
            columns = GridCells.Fixed(renderedColumns),
            state = gridState,
            modifier = Modifier
                .fillMaxSize()
                .testTag("timeline-grid")
                .pointerInput(gridState) {
                    detectTimelineGridZoom(
                        configuration = { currentConfiguration.value },
                        renderedColumns = { currentRenderedColumns.value },
                        maximumColumns = { profile ->
                            resolveTimelineMaximumColumnCount(
                                availableWidthDp = currentAvailableWidthDp.value,
                                profile = profile,
                            )
                        },
                        snapshot = { currentSnapshot.value },
                        gridState = gridState,
                        onStep = { profile, columns, anchor, generation ->
                            applyProvisional.value(profile, columns, anchor, generation)
                        },
                        onFinished = { profile, choice, generation ->
                            settlementScope.launch {
                                val result = currentFinishedCallback.value(profile, choice)
                                val provisional = provisionalGrid
                                if (
                                    provisional?.profile != profile ||
                                    provisional.generation != generation
                                ) {
                                    return@launch
                                }
                                when (result) {
                                    TimelineGridPreferenceWriteResult.SAVED -> {
                                        val configured = currentConfiguration.value
                                        if (
                                            configured.profile == profile &&
                                            configured.choice == choice
                                        ) {
                                            provisionalGrid = null
                                        }
                                    }
                                    TimelineGridPreferenceWriteResult.FAILED -> {
                                        provisional.anchor?.let { anchor ->
                                            pendingAnchor = PendingTimelineGridAnchor(
                                                anchor = anchor,
                                                generation = generation,
                                            )
                                        }
                                        provisionalGrid = null
                                    }
                                }
                            }
                        },
                    )
                },
            contentPadding = PaddingValues(
                start = TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp,
                top = TIMELINE_GRID_ITEM_GAP_DP.dp,
                end = TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp,
                bottom = bottomPaddingDp.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
            verticalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
        ) {
            for (index in start until end) {
                timelineDaysByStart[index]?.let { day ->
                    item(
                        key = "day:${day.startIndex}:${day.timelineInstant}",
                        span = { GridItemSpan(maxLineSpan) },
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 40.dp)
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = dayLabel(
                                    timestamp = day.timelineInstant,
                                    locale = locale,
                                    today = stringResource(R.string.browse_timeline_today),
                                    yesterday = stringResource(R.string.browse_timeline_yesterday),
                                ),
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.semantics { heading() },
                            )
                        }
                    }
                }
                val loadedTile = snapshot[index]
                item(
                    key = loadedTile?.let(::timelineTileSaveableKey)
                        ?: "timeline-placeholder:$index",
                ) {
                    val tile = items[index]
                    if (tile != null) {
                        TimelineTile(tile, preview)
                    } else {
                        TimelinePlaceholderTile()
                    }
                }
            }
            if (items.loadState.append is LoadState.Error && regionIndex == regionCount - 1) {
                item(key = "append-error", span = { GridItemSpan(maxLineSpan) }) {
                    Button(
                        onClick = items::retry,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = MjSizes.minimumTouchTarget),
                    ) {
                        Text(stringResource(R.string.browse_timeline_retry_more))
                    }
                }
            }
        }
        TimelineScrollHandle(
            steps = scrollSteps,
            stepFractions = scrollModel.stepFractions,
            activeContentFraction = activeContentFraction,
            activeStepIndex = activeStepIndex,
            locale = locale,
            bottomOverlayClearanceDp = bottomOverlayClearanceDp,
            onContentFractionSelected = { fraction ->
                val target = resolveTimelineScrollTarget(scrollModel, fraction)
                gridState.requestScrollToItem(target.lazyIndex, target.scrollOffset)
            },
            onStepSelected = { stepIndex ->
                gridState.requestScrollToItem(scrollSteps[stepIndex].lazyIndex)
            },
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

internal data class TimelineScrollStep(
    val itemIndex: Int,
    val lazyIndex: Int,
    val timestamp: Long,
)

internal fun resolveTimelineScrollSteps(
    timelineIndex: TimelineIndex,
    start: Int,
    end: Int,
): List<TimelineScrollStep> {
    val safeStart = start.coerceIn(0, timelineIndex.itemCount)
    val safeEnd = end.coerceIn(safeStart, timelineIndex.itemCount)
    var lazyIndex = 0
    return buildList {
        timelineIndex.days.forEach { day ->
            val dayEnd = day.startIndex + day.itemCount
            val clippedStart = maxOf(safeStart, day.startIndex)
            val clippedEnd = minOf(safeEnd, dayEnd)
            if (clippedStart >= clippedEnd) return@forEach
            val includesHeader = clippedStart == day.startIndex
            add(
                TimelineScrollStep(
                    itemIndex = clippedStart,
                    lazyIndex = lazyIndex,
                    timestamp = day.timelineInstant,
                ),
            )
            if (includesHeader) lazyIndex += 1
            lazyIndex += clippedEnd - clippedStart
        }
    }
}

internal fun resolveTimelineScrollStepIndex(
    steps: List<TimelineScrollStep>,
    firstVisibleLazyIndex: Int,
): Int = steps.indexOfLast { it.lazyIndex <= firstVisibleLazyIndex }.coerceAtLeast(0)

private const val TIMELINE_SCROLL_EPSILON = 0.0001f

internal enum class TimelineScrollInteractionMode {
    HANDLE,
    YEAR,
    MONTH,
    DAY,
}

private val TimelineWheelStepDistance = 24.dp
private val TimelineDateLevelsGap = 16.dp
private val TimelineYearWheelWidth = 68.dp
private val TimelineMonthWheelWidth = 84.dp
private val TimelineDayWheelWidth = 52.dp
private val TimelineDateLevelsWidth =
    TimelineYearWheelWidth + TimelineMonthWheelWidth + TimelineDayWheelWidth
private val TimelineLaneHysteresis = 6.dp

internal data class TimelineDateWheelMove(
    val stepIndex: Int,
    val appliedStopDelta: Int,
)

internal enum class TimelineDateDirection {
    EARLIER,
    LATER,
}

internal data class TimelineDateWheelSelection(
    val values: List<Int>,
    val selectedIndex: Int,
)

private data class TimelineDateBucket(
    val value: Int,
    val firstStepIndex: Int,
    val lastStepIndex: Int,
) {
    operator fun contains(stepIndex: Int): Boolean = stepIndex in firstStepIndex..lastStepIndex
}

internal class TimelineDateWheelHierarchy private constructor(
    private val dates: List<LocalDate>,
    private val yearBuckets: List<TimelineDateBucket>,
    private val monthBucketsByYear: Map<Int, List<TimelineDateBucket>>,
) {
    fun selection(
        mode: TimelineScrollInteractionMode,
        selectedStepIndex: Int,
    ): TimelineDateWheelSelection {
        require(mode != TimelineScrollInteractionMode.HANDLE)
        val safeStepIndex = selectedStepIndex.coerceIn(dates.indices)
        val date = dates[safeStepIndex]
        val buckets = when (mode) {
            TimelineScrollInteractionMode.YEAR -> yearBuckets
            TimelineScrollInteractionMode.MONTH -> monthBucketsByYear.getValue(date.year)
            TimelineScrollInteractionMode.DAY -> {
                val monthBucket = monthBucketForStep(date.year, safeStepIndex)
                return TimelineDateWheelSelection(
                    values = (monthBucket.firstStepIndex..monthBucket.lastStepIndex)
                        .map { stepIndex -> dates[stepIndex].dayOfMonth },
                    selectedIndex = safeStepIndex - monthBucket.firstStepIndex,
                )
            }
            TimelineScrollInteractionMode.HANDLE -> error("Handle has no independent wheel")
        }
        return TimelineDateWheelSelection(
            values = buckets.map(TimelineDateBucket::value),
            selectedIndex = buckets.indexOfFirst { bucket -> safeStepIndex in bucket },
        )
    }

    fun move(
        mode: TimelineScrollInteractionMode,
        selectedStepIndex: Int,
        requestedStopDelta: Int,
    ): TimelineDateWheelMove {
        require(mode != TimelineScrollInteractionMode.HANDLE)
        val safeStepIndex = selectedStepIndex.coerceIn(dates.indices)
        if (requestedStopDelta == 0) return TimelineDateWheelMove(safeStepIndex, 0)
        val selection = selection(mode, safeStepIndex)
        val targetSelectionIndex = (selection.selectedIndex + requestedStopDelta)
            .coerceIn(selection.values.indices)
        val appliedStopDelta = targetSelectionIndex - selection.selectedIndex
        if (appliedStopDelta == 0) return TimelineDateWheelMove(safeStepIndex, 0)

        val selectedDate = dates[safeStepIndex]
        val targetStepIndex = when (mode) {
            TimelineScrollInteractionMode.YEAR -> {
                val targetBucket = yearBuckets[targetSelectionIndex]
                closestStepIndex(
                    bucket = targetBucket,
                    preferredDate = preferredDate(
                        year = targetBucket.value,
                        month = selectedDate.monthValue,
                        day = selectedDate.dayOfMonth,
                    ),
                )
            }
            TimelineScrollInteractionMode.MONTH -> {
                val targetBucket = monthBucketsByYear
                    .getValue(selectedDate.year)[targetSelectionIndex]
                closestStepIndex(
                    bucket = targetBucket,
                    preferredDate = preferredDate(
                        year = selectedDate.year,
                        month = targetBucket.value,
                        day = selectedDate.dayOfMonth,
                    ),
                )
            }
            TimelineScrollInteractionMode.DAY -> {
                val monthBucket = monthBucketForStep(selectedDate.year, safeStepIndex)
                monthBucket.firstStepIndex + targetSelectionIndex
            }
            TimelineScrollInteractionMode.HANDLE -> error("Handle has no independent wheel")
        }
        return TimelineDateWheelMove(targetStepIndex, appliedStopDelta)
    }

    fun moveChronologically(
        mode: TimelineScrollInteractionMode,
        selectedStepIndex: Int,
        direction: TimelineDateDirection,
    ): TimelineDateWheelMove {
        val safeStepIndex = selectedStepIndex.coerceIn(dates.indices)
        val selection = selection(mode, safeStepIndex)
        val selectedValue = selection.values[selection.selectedIndex]
        val targetIndex = selection.values.indices
            .filter { index ->
                when (direction) {
                    TimelineDateDirection.EARLIER -> selection.values[index] < selectedValue
                    TimelineDateDirection.LATER -> selection.values[index] > selectedValue
                }
            }
            .minByOrNull { index -> abs(selection.values[index] - selectedValue) }
            ?: return TimelineDateWheelMove(safeStepIndex, 0)
        return move(mode, safeStepIndex, targetIndex - selection.selectedIndex)
    }

    private fun monthBucketForStep(year: Int, stepIndex: Int): TimelineDateBucket =
        requireNotNull(monthBucketsByYear.getValue(year).firstOrNull { bucket -> stepIndex in bucket })

    private fun closestStepIndex(
        bucket: TimelineDateBucket,
        preferredDate: LocalDate,
    ): Int {
        var closestStepIndex = bucket.firstStepIndex
        var closestDistance = Long.MAX_VALUE
        for (stepIndex in bucket.firstStepIndex..bucket.lastStepIndex) {
            val distance = abs(dates[stepIndex].toEpochDay() - preferredDate.toEpochDay())
            if (distance < closestDistance) {
                closestStepIndex = stepIndex
                closestDistance = distance
            }
        }
        return closestStepIndex
    }

    companion object {
        fun create(
            steps: List<TimelineScrollStep>,
            zoneId: ZoneId,
        ): TimelineDateWheelHierarchy {
            require(steps.isNotEmpty())
            val dates = steps.map { step ->
                Instant.ofEpochMilli(step.timestamp).atZone(zoneId).toLocalDate()
            }
            val yearBuckets = timelineDateBuckets(0..dates.lastIndex) { stepIndex ->
                dates[stepIndex].year
            }
            val monthBucketsByYear = yearBuckets.associate { yearBucket ->
                yearBucket.value to timelineDateBuckets(
                    yearBucket.firstStepIndex..yearBucket.lastStepIndex,
                ) { stepIndex ->
                    dates[stepIndex].monthValue
                }
            }
            return TimelineDateWheelHierarchy(dates, yearBuckets, monthBucketsByYear)
        }

        private fun preferredDate(year: Int, month: Int, day: Int): LocalDate {
            val yearMonth = YearMonth.of(year, month)
            return LocalDate.of(year, month, day.coerceAtMost(yearMonth.lengthOfMonth()))
        }

        private fun timelineDateBuckets(
            stepIndices: IntRange,
            valueAt: (Int) -> Int,
        ): List<TimelineDateBucket> = buildList {
            var firstStepIndex = stepIndices.first
            var currentValue = valueAt(firstStepIndex)
            for (stepIndex in (firstStepIndex + 1)..stepIndices.last) {
                val value = valueAt(stepIndex)
                if (value != currentValue) {
                    add(TimelineDateBucket(currentValue, firstStepIndex, stepIndex - 1))
                    firstStepIndex = stepIndex
                    currentValue = value
                }
            }
            add(TimelineDateBucket(currentValue, firstStepIndex, stepIndices.last))
        }
    }
}

internal fun resolveTimelineScrollInteractionMode(
    currentMode: TimelineScrollInteractionMode,
    inwardDistancePx: Float,
    yearStartPx: Float,
    monthStartPx: Float,
    dayStartPx: Float,
    hysteresisPx: Float,
): TimelineScrollInteractionMode {
    val distance = inwardDistancePx.coerceAtLeast(0f)
    val candidate = when {
        distance < yearStartPx -> TimelineScrollInteractionMode.HANDLE
        distance < monthStartPx -> TimelineScrollInteractionMode.YEAR
        distance < dayStartPx -> TimelineScrollInteractionMode.MONTH
        else -> TimelineScrollInteractionMode.DAY
    }
    if (candidate == currentMode) return currentMode
    val crossingBoundary = if (candidate.ordinal > currentMode.ordinal) {
        when (candidate) {
            TimelineScrollInteractionMode.YEAR -> yearStartPx
            TimelineScrollInteractionMode.MONTH -> monthStartPx
            TimelineScrollInteractionMode.DAY -> dayStartPx
            TimelineScrollInteractionMode.HANDLE -> error("Cannot move inward to the handle")
        }
    } else {
        when (currentMode) {
            TimelineScrollInteractionMode.YEAR -> yearStartPx
            TimelineScrollInteractionMode.MONTH -> monthStartPx
            TimelineScrollInteractionMode.DAY -> dayStartPx
            TimelineScrollInteractionMode.HANDLE -> error("Cannot move outward from the handle")
        }
    }
    return when {
        candidate.ordinal > currentMode.ordinal &&
            distance >= crossingBoundary + hysteresisPx -> candidate
        candidate.ordinal < currentMode.ordinal &&
            distance <= crossingBoundary - hysteresisPx -> candidate
        else -> currentMode
    }
}

internal data class TimelineScrollSection(
    val itemIndex: Int,
    val itemCount: Int,
    val firstLazyIndex: Int,
    val headerLazyIndex: Int?,
    val firstTileLazyIndex: Int,
    val contentOffset: Float,
    val tileContentOffset: Float,
    val rowCount: Int,
)

internal data class TimelineScrollModel(
    val sections: List<TimelineScrollSection>,
    val stepFractions: List<Float>,
    val maxScrollOffset: Float,
    val columns: Int,
    val tileEdgePx: Float,
    val gapPx: Float,
)

internal data class TimelineScrollTarget(
    val lazyIndex: Int,
    val scrollOffset: Int,
)

internal data class TimelineDetentPosition(
    val contentFraction: Float,
    val stepIndex: Int?,
)

internal fun resolveTimelineScrollModel(
    timelineIndex: TimelineIndex,
    start: Int,
    end: Int,
    columns: Int,
    tileEdgePx: Float,
    viewportHeightPx: Float,
    topPaddingPx: Float,
    bottomPaddingPx: Float,
    headerHeightPx: Float,
    gapPx: Float,
): TimelineScrollModel {
    require(columns > 0)
    val safeStart = start.coerceIn(0, timelineIndex.itemCount)
    val safeEnd = end.coerceIn(safeStart, timelineIndex.itemCount)
    val sections = ArrayList<TimelineScrollSection>()
    val stepOffsets = ArrayList<Float>()
    var contentOffset = topPaddingPx
    var lazyIndex = 0

    timelineIndex.days.forEach { day ->
        val dayEnd = day.startIndex + day.itemCount
        val clippedStart = maxOf(safeStart, day.startIndex)
        val clippedEnd = minOf(safeEnd, dayEnd)
        if (clippedStart >= clippedEnd) return@forEach
        val clippedItemCount = clippedEnd - clippedStart
        val includesHeader = clippedStart == day.startIndex
        val relativeContentOffset = contentOffset - topPaddingPx
        stepOffsets += relativeContentOffset
        val headerLazyIndex = if (includesHeader) lazyIndex else null
        if (includesHeader) {
            contentOffset += headerHeightPx + gapPx
            lazyIndex += 1
        }
        val firstTileLazyIndex = lazyIndex
        val tileContentOffset = contentOffset - topPaddingPx
        val rowCount = ceil(clippedItemCount.toDouble() / columns).toInt()
        sections += TimelineScrollSection(
            itemIndex = clippedStart,
            itemCount = clippedItemCount,
            firstLazyIndex = headerLazyIndex ?: firstTileLazyIndex,
            headerLazyIndex = headerLazyIndex,
            firstTileLazyIndex = firstTileLazyIndex,
            contentOffset = relativeContentOffset,
            tileContentOffset = tileContentOffset,
            rowCount = rowCount,
        )
        contentOffset += rowCount * (tileEdgePx + gapPx)
        lazyIndex += clippedItemCount
    }

    val contentEnd = if (sections.isEmpty()) {
        topPaddingPx
    } else {
        (contentOffset - gapPx).coerceAtLeast(topPaddingPx)
    }
    val maxScrollOffset = (contentEnd + bottomPaddingPx - viewportHeightPx).coerceAtLeast(0f)
    val stepFractions = if (maxScrollOffset == 0f) {
        List(stepOffsets.size) { 0f }
    } else {
        stepOffsets.map { offset -> (offset / maxScrollOffset).coerceIn(0f, 1f) }
    }
    return TimelineScrollModel(
        sections = sections,
        stepFractions = stepFractions,
        maxScrollOffset = maxScrollOffset,
        columns = columns,
        tileEdgePx = tileEdgePx,
        gapPx = gapPx,
    )
}

internal fun resolveTimelineScrollFraction(
    model: TimelineScrollModel,
    firstVisibleLazyIndex: Int,
    firstVisibleScrollOffset: Int,
): Float {
    if (model.maxScrollOffset <= 0f || model.sections.isEmpty()) return 0f
    val section = model.sections.lastOrNull { it.firstLazyIndex <= firstVisibleLazyIndex }
        ?: model.sections.first()
    val lineContentOffset = if (
        section.headerLazyIndex != null &&
        firstVisibleLazyIndex == section.headerLazyIndex
    ) {
        section.contentOffset
    } else {
        val itemOffset = (firstVisibleLazyIndex - section.firstTileLazyIndex).coerceAtLeast(0)
        val row = (itemOffset / model.columns).coerceIn(0, section.rowCount - 1)
        section.tileContentOffset + row * (model.tileEdgePx + model.gapPx)
    }
    return (
        (lineContentOffset + firstVisibleScrollOffset.coerceAtLeast(0)) /
            model.maxScrollOffset
        ).coerceIn(0f, 1f)
}

internal fun resolveTimelineScrollTarget(
    model: TimelineScrollModel,
    fraction: Float,
): TimelineScrollTarget {
    if (model.sections.isEmpty()) return TimelineScrollTarget(lazyIndex = 0, scrollOffset = 0)
    val targetOffset = fraction.coerceIn(0f, 1f) * model.maxScrollOffset
    val section = model.sections.lastOrNull { it.contentOffset <= targetOffset }
        ?: model.sections.first()
    if (
        section.headerLazyIndex != null &&
        targetOffset < section.tileContentOffset
    ) {
        return TimelineScrollTarget(
            lazyIndex = section.headerLazyIndex,
            scrollOffset = (targetOffset - section.contentOffset)
                .coerceAtLeast(0f)
                .roundToInt(),
        )
    }
    val rowStride = model.tileEdgePx + model.gapPx
    val row = ((targetOffset - section.tileContentOffset) / rowStride)
        .toInt()
        .coerceIn(0, section.rowCount - 1)
    val rowContentOffset = section.tileContentOffset + row * rowStride
    return TimelineScrollTarget(
        lazyIndex = section.firstTileLazyIndex + row * model.columns,
        scrollOffset = (targetOffset - rowContentOffset).coerceAtLeast(0f).roundToInt(),
    )
}

internal fun resolveTimelineScrollStepIndexForContentFraction(
    stepFractions: List<Float>,
    contentFraction: Float,
): Int = stepFractions
    .indexOfLast { it <= contentFraction + TIMELINE_SCROLL_EPSILON }
    .coerceAtLeast(0)

internal fun resolveTimelineDetentedContentFraction(
    handleFraction: Float,
    stepFractions: List<Float>,
    trackLengthPx: Float,
    requestedDetentPx: Float,
): TimelineDetentPosition {
    val clampedHandleFraction = handleFraction.coerceIn(0f, 1f)
    if (trackLengthPx <= 0f) return TimelineDetentPosition(clampedHandleFraction, null)
    val detentCount = timelineInternalDetentCount(stepFractions)
    if (detentCount == 0) return TimelineDetentPosition(clampedHandleFraction, null)
    val detentPx = timelineEffectiveDetentSize(
        trackLengthPx = trackLengthPx,
        requestedDetentPx = requestedDetentPx,
        detentCount = detentCount,
    )
    val continuousTravelPx = trackLengthPx - detentPx * detentCount
    val pointerPx = clampedHandleFraction * trackLengthPx
    var pointerCursorPx = 0f
    var previousContentFraction = 0f
    var previousDetentFraction = -1f

    stepFractions.forEachIndexed { stepIndex, rawStepFraction ->
        val stepFraction = rawStepFraction.coerceIn(0f, 1f)
        if (
            stepFraction <= TIMELINE_SCROLL_EPSILON ||
            stepFraction >= 1f - TIMELINE_SCROLL_EPSILON ||
            abs(stepFraction - previousDetentFraction) <= TIMELINE_SCROLL_EPSILON
        ) {
            return@forEachIndexed
        }
        val segmentPx = (stepFraction - previousContentFraction) * continuousTravelPx
        if (pointerPx < pointerCursorPx + segmentPx) {
            val segmentProgress = (pointerPx - pointerCursorPx) / continuousTravelPx
            return TimelineDetentPosition(
                contentFraction = (previousContentFraction + segmentProgress).coerceIn(0f, 1f),
                stepIndex = null,
            )
        }
        pointerCursorPx += segmentPx
        if (pointerPx <= pointerCursorPx + detentPx) {
            return TimelineDetentPosition(
                contentFraction = stepFraction,
                stepIndex = stepIndex,
            )
        }
        pointerCursorPx += detentPx
        previousContentFraction = stepFraction
        previousDetentFraction = stepFraction
    }

    return TimelineDetentPosition(
        contentFraction = (
            previousContentFraction +
                (pointerPx - pointerCursorPx) / continuousTravelPx
            ).coerceIn(0f, 1f),
        stepIndex = null,
    )
}

internal fun resolveTimelineHandleFractionForContent(
    contentFraction: Float,
    stepFractions: List<Float>,
    trackLengthPx: Float,
    requestedDetentPx: Float,
): Float {
    val clampedContentFraction = contentFraction.coerceIn(0f, 1f)
    if (trackLengthPx <= 0f) return clampedContentFraction
    val detentCount = timelineInternalDetentCount(stepFractions)
    if (detentCount == 0) return clampedContentFraction
    val detentPx = timelineEffectiveDetentSize(
        trackLengthPx = trackLengthPx,
        requestedDetentPx = requestedDetentPx,
        detentCount = detentCount,
    )
    val continuousTravelPx = trackLengthPx - detentPx * detentCount
    var passedDetents = 0
    var centeredOnDetent = false
    var previousDetentFraction = -1f
    for (rawStepFraction in stepFractions) {
        val stepFraction = rawStepFraction.coerceIn(0f, 1f)
        if (
            stepFraction <= TIMELINE_SCROLL_EPSILON ||
            stepFraction >= 1f - TIMELINE_SCROLL_EPSILON ||
            abs(stepFraction - previousDetentFraction) <= TIMELINE_SCROLL_EPSILON
        ) {
            continue
        }
        when {
            clampedContentFraction > stepFraction + TIMELINE_SCROLL_EPSILON -> {
                passedDetents += 1
                previousDetentFraction = stepFraction
            }
            abs(clampedContentFraction - stepFraction) <= TIMELINE_SCROLL_EPSILON -> {
                centeredOnDetent = true
                break
            }
            else -> break
        }
    }
    val pointerPx =
        clampedContentFraction * continuousTravelPx +
            passedDetents * detentPx +
            if (centeredOnDetent) detentPx / 2f else 0f
    return (pointerPx / trackLengthPx).coerceIn(0f, 1f)
}

private fun timelineInternalDetentCount(stepFractions: List<Float>): Int {
    var count = 0
    var previousDetentFraction = -1f
    for (rawStepFraction in stepFractions) {
        val stepFraction = rawStepFraction.coerceIn(0f, 1f)
        if (
            stepFraction > TIMELINE_SCROLL_EPSILON &&
            stepFraction < 1f - TIMELINE_SCROLL_EPSILON &&
            abs(stepFraction - previousDetentFraction) > TIMELINE_SCROLL_EPSILON
        ) {
            count += 1
            previousDetentFraction = stepFraction
        }
    }
    return count
}

private fun timelineEffectiveDetentSize(
    trackLengthPx: Float,
    requestedDetentPx: Float,
    detentCount: Int,
): Float = minOf(
    requestedDetentPx.coerceAtLeast(0f),
    trackLengthPx / (detentCount * 2f),
)


private data class TimelineDateWheelLabels(
    val fullDates: List<String>,
    val years: Map<Int, String>,
    val months: Map<Int, String>,
    val days: Map<Int, String>,
)

private data class TimelineDateWheelColumnState(
    val labels: List<String>,
    val selectedIndex: Int,
)

private fun formatTimelineDateWheelLabels(
    steps: List<TimelineScrollStep>,
    locale: Locale,
    zoneId: ZoneId,
): TimelineDateWheelLabels {
    val fullDateFormatter = SimpleDateFormat(
        AndroidDateFormat.getBestDateTimePattern(locale, "MMM d yyyy"),
        locale,
    )
    val yearFormatter = SimpleDateFormat(
        AndroidDateFormat.getBestDateTimePattern(locale, "y"),
        locale,
    )
    val monthFormatter = SimpleDateFormat(
        AndroidDateFormat.getBestDateTimePattern(locale, "MMM"),
        locale,
    )
    val dayFormatter = SimpleDateFormat(
        AndroidDateFormat.getBestDateTimePattern(locale, "d"),
        locale,
    )
    val years = LinkedHashMap<Int, String>()
    val months = LinkedHashMap<Int, String>()
    val days = LinkedHashMap<Int, String>()
    val fullDates = steps.map { step ->
        val instant = Instant.ofEpochMilli(step.timestamp)
        val localDate = instant.atZone(zoneId).toLocalDate()
        val date = Date(step.timestamp)
        if (localDate.year !in years) years[localDate.year] = yearFormatter.format(date)
        if (localDate.monthValue !in months) {
            months[localDate.monthValue] = monthFormatter.format(date)
        }
        if (localDate.dayOfMonth !in days) {
            days[localDate.dayOfMonth] = dayFormatter.format(date)
        }
        fullDateFormatter.format(date)
    }
    return TimelineDateWheelLabels(fullDates, years, months, days)
}

private fun TimelineDateWheelHierarchy.column(
    mode: TimelineScrollInteractionMode,
    selectedStepIndex: Int,
    labels: TimelineDateWheelLabels,
): TimelineDateWheelColumnState {
    val selection = selection(mode, selectedStepIndex)
    val formattedLabels = selection.values.map { value ->
        when (mode) {
            TimelineScrollInteractionMode.YEAR -> labels.years.getValue(value)
            TimelineScrollInteractionMode.MONTH -> labels.months.getValue(value)
            TimelineScrollInteractionMode.DAY -> labels.days.getValue(value)
            TimelineScrollInteractionMode.HANDLE -> error("Handle has no independent wheel")
        }
    }
    return TimelineDateWheelColumnState(formattedLabels, selection.selectedIndex)
}

@Composable
private fun TimelineScrollHandle(
    steps: List<TimelineScrollStep>,
    stepFractions: List<Float>,
    activeContentFraction: Float,
    activeStepIndex: Int,
    locale: Locale,
    bottomOverlayClearanceDp: Float,
    onContentFractionSelected: (Float) -> Unit,
    onStepSelected: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (steps.isEmpty()) return
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val zoneId = ZoneId.systemDefault()
    val hierarchy = remember(steps, zoneId) {
        TimelineDateWheelHierarchy.create(steps, zoneId)
    }
    val dateLabels = remember(steps, locale, zoneId) {
        formatTimelineDateWheelLabels(steps, locale, zoneId)
    }
    val handleInteractionSource = remember { MutableInteractionSource() }
    val handleFocused by handleInteractionSource.collectIsFocusedAsState()
    val currentStepFractions = rememberUpdatedState(stepFractions)
    val currentOnContentFractionSelected = rememberUpdatedState(onContentFractionSelected)
    val currentOnStepSelected = rememberUpdatedState(onStepSelected)
    var draggedHandleFraction by remember { mutableStateOf<Float?>(null) }
    var draggedContentFraction by remember { mutableStateOf<Float?>(null) }
    var draggedMode by remember { mutableStateOf<TimelineScrollInteractionMode?>(null) }
    var draggedStepIndex by remember { mutableStateOf<Int?>(null) }
    var nonPointerStepIndex by remember(steps) { mutableStateOf<Int?>(null) }
    LaunchedEffect(activeContentFraction, activeStepIndex) {
        nonPointerStepIndex = null
    }
    val displayedContentFraction = draggedContentFraction ?: activeContentFraction
    val displayedStepIndex = draggedStepIndex
        ?: nonPointerStepIndex
        ?: resolveTimelineScrollStepIndexForContentFraction(
            stepFractions = stepFractions,
            contentFraction = displayedContentFraction,
        ).coerceIn(steps.indices)
    val settledStepIndex = if (
        draggedStepIndex == null && nonPointerStepIndex == null
    ) {
        activeStepIndex.coerceIn(steps.indices)
    } else {
        displayedStepIndex
    }
    val stateLabel = dateLabels.fullDates[settledStepIndex]
    val handleDescription = stringResource(R.string.browse_timeline_scroll_handle)
    val handleModeDescription = stringResource(R.string.browse_timeline_scroll_mode_handle)
    val yearModeDescription = stringResource(R.string.browse_timeline_scroll_mode_year)
    val monthModeDescription = stringResource(R.string.browse_timeline_scroll_mode_month)
    val dayModeDescription = stringResource(R.string.browse_timeline_scroll_mode_day)
    val earlierYearDescription = stringResource(R.string.browse_timeline_earlier_year)
    val laterYearDescription = stringResource(R.string.browse_timeline_later_year)
    val earlierMonthDescription = stringResource(R.string.browse_timeline_earlier_month)
    val laterMonthDescription = stringResource(R.string.browse_timeline_later_month)
    val earlierDayDescription = stringResource(R.string.browse_timeline_earlier_day)
    val laterDayDescription = stringResource(R.string.browse_timeline_later_day)
    val thumbHeight = 44.dp
    val detentSize = 12.dp
    val gripColor = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.55f)

    fun moveByStopDelta(
        mode: TimelineScrollInteractionMode,
        stopDelta: Int,
    ): Boolean {
        val move = hierarchy.move(mode, settledStepIndex, stopDelta)
        if (move.appliedStopDelta == 0) return false
        nonPointerStepIndex = move.stepIndex
        currentOnStepSelected.value(move.stepIndex)
        return true
    }

    fun moveChronologically(
        mode: TimelineScrollInteractionMode,
        direction: TimelineDateDirection,
    ): Boolean {
        val move = hierarchy.moveChronologically(mode, settledStepIndex, direction)
        if (move.appliedStopDelta == 0) return false
        nonPointerStepIndex = move.stepIndex
        currentOnStepSelected.value(move.stepIndex)
        return true
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .width(
                MjSizes.minimumTouchTarget + TimelineDateLevelsGap + TimelineDateLevelsWidth,
            )
            .padding(
                top = 8.dp,
                bottom = (bottomOverlayClearanceDp + 8f).dp,
            ),
    ) {
        val travel = (maxHeight - thumbHeight).coerceAtLeast(0.dp)
        val travelPx = with(density) { travel.toPx() }
        val detentSizePx = with(density) { detentSize.toPx() }
        val displayedHandleFraction = draggedHandleFraction
            ?: resolveTimelineHandleFractionForContent(
                contentFraction = activeContentFraction,
                stepFractions = stepFractions,
                trackLengthPx = travelPx,
                requestedDetentPx = detentSizePx,
            )
        val thumbOffset = travel * displayedHandleFraction
        if (draggedHandleFraction != null) {
            val wheelHeight = minOf(
                maxHeight,
                160.dp * maxOf(1f, density.fontScale),
            )
            val wheelOffset = (
                thumbOffset + thumbHeight / 2f - wheelHeight / 2f
                ).coerceIn(
                minimumValue = 0.dp,
                maximumValue = (maxHeight - wheelHeight).coerceAtLeast(0.dp),
            )
            TimelineDateWheel(
                year = hierarchy.column(
                    mode = TimelineScrollInteractionMode.YEAR,
                    selectedStepIndex = draggedStepIndex?.coerceIn(steps.indices)
                        ?: displayedStepIndex,
                    labels = dateLabels,
                ),
                month = hierarchy.column(
                    mode = TimelineScrollInteractionMode.MONTH,
                    selectedStepIndex = draggedStepIndex?.coerceIn(steps.indices)
                        ?: displayedStepIndex,
                    labels = dateLabels,
                ),
                day = hierarchy.column(
                    mode = TimelineScrollInteractionMode.DAY,
                    selectedStepIndex = draggedStepIndex?.coerceIn(steps.indices)
                        ?: displayedStepIndex,
                    labels = dateLabels,
                ),
                interactionMode = draggedMode ?: TimelineScrollInteractionMode.HANDLE,
                handleModeDescription = handleModeDescription,
                yearModeDescription = yearModeDescription,
                monthModeDescription = monthModeDescription,
                dayModeDescription = dayModeDescription,
                wheelHeight = wheelHeight,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(
                        x = -(MjSizes.minimumTouchTarget + TimelineDateLevelsGap),
                        y = wheelOffset,
                    ),
            )
        }

        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(y = thumbOffset)
                .width(32.dp)
                .height(thumbHeight)
                .border(
                    width = if (handleFocused) 2.dp else 0.dp,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    shape = RoundedCornerShape(
                        topStart = 22.dp,
                        bottomStart = 22.dp,
                    ),
                )
                .testTag("timeline-scroll-thumb"),
            shape = RoundedCornerShape(
                topStart = 22.dp,
                bottomStart = 22.dp,
            ),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            tonalElevation = 3.dp,
            shadowElevation = 3.dp,
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                repeat(3) {
                    Box(
                        Modifier
                            .width(10.dp)
                            .height(2.dp)
                            .clip(CircleShape)
                            .background(gripColor),
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .fillMaxHeight()
                .width(MjSizes.minimumTouchTarget)
                .testTag("timeline-scroll-handle")
                .semantics {
                    contentDescription = handleDescription
                    stateDescription = stateLabel
                    progressBarRangeInfo = ProgressBarRangeInfo(
                        current = displayedContentFraction,
                        range = 0f..1f,
                    )
                    setProgress { target ->
                        currentOnContentFractionSelected.value(target.coerceIn(0f, 1f))
                        true
                    }
                    customActions = listOf(
                        CustomAccessibilityAction(earlierYearDescription) {
                            moveChronologically(
                                TimelineScrollInteractionMode.YEAR,
                                TimelineDateDirection.EARLIER,
                            )
                        },
                        CustomAccessibilityAction(laterYearDescription) {
                            moveChronologically(
                                TimelineScrollInteractionMode.YEAR,
                                TimelineDateDirection.LATER,
                            )
                        },
                        CustomAccessibilityAction(earlierMonthDescription) {
                            moveChronologically(
                                TimelineScrollInteractionMode.MONTH,
                                TimelineDateDirection.EARLIER,
                            )
                        },
                        CustomAccessibilityAction(laterMonthDescription) {
                            moveChronologically(
                                TimelineScrollInteractionMode.MONTH,
                                TimelineDateDirection.LATER,
                            )
                        },
                        CustomAccessibilityAction(earlierDayDescription) {
                            moveChronologically(
                                TimelineScrollInteractionMode.DAY,
                                TimelineDateDirection.EARLIER,
                            )
                        },
                        CustomAccessibilityAction(laterDayDescription) {
                            moveChronologically(
                                TimelineScrollInteractionMode.DAY,
                                TimelineDateDirection.LATER,
                            )
                        },
                    )
                }
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) {
                        false
                    } else {
                        when {
                            event.key == Key.DirectionUp ->
                                moveByStopDelta(TimelineScrollInteractionMode.DAY, -1)
                            event.key == Key.DirectionDown ->
                                moveByStopDelta(TimelineScrollInteractionMode.DAY, 1)
                            event.key == Key.PageUp && event.isCtrlPressed ->
                                moveByStopDelta(TimelineScrollInteractionMode.YEAR, -1)
                            event.key == Key.PageDown && event.isCtrlPressed ->
                                moveByStopDelta(TimelineScrollInteractionMode.YEAR, 1)
                            event.key == Key.PageUp ->
                                moveByStopDelta(TimelineScrollInteractionMode.MONTH, -1)
                            event.key == Key.PageDown ->
                                moveByStopDelta(TimelineScrollInteractionMode.MONTH, 1)
                            else -> false
                        }
                    }
                }
                .focusable(interactionSource = handleInteractionSource)
                .pointerInput(steps, layoutDirection) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val thumbHeightPx = thumbHeight.toPx()
                        val detentSizePx = detentSize.toPx()
                        val wheelStepDistancePx = TimelineWheelStepDistance.toPx()
                        val yearStartPx = TimelineDateLevelsGap.toPx()
                        val monthStartPx = yearStartPx + TimelineYearWheelWidth.toPx()
                        val dayStartPx = monthStartPx + TimelineMonthWheelWidth.toPx()
                        val laneHysteresisPx = TimelineLaneHysteresis.toPx()
                        val travelPx = (size.height - thumbHeightPx).coerceAtLeast(1f)
                        var mode = TimelineScrollInteractionMode.HANDLE
                        var selectedStepIndex = 0
                        var wheelRemainderPx = 0f
                        var previousPointerY = down.position.y

                        fun selectHandlePosition(pointerY: Float) {
                            nonPointerStepIndex = null
                            val handleFraction = (
                                (pointerY - thumbHeightPx / 2f) / travelPx
                                ).coerceIn(0f, 1f)
                            val availableStepFractions = currentStepFractions.value
                            val detentedPosition = resolveTimelineDetentedContentFraction(
                                handleFraction = handleFraction,
                                stepFractions = availableStepFractions,
                                trackLengthPx = travelPx,
                                requestedDetentPx = detentSizePx,
                            )
                            selectedStepIndex = resolveTimelineScrollStepIndexForContentFraction(
                                stepFractions = availableStepFractions,
                                contentFraction = detentedPosition.contentFraction,
                            ).coerceIn(steps.indices)
                            draggedHandleFraction = handleFraction
                            draggedContentFraction = detentedPosition.contentFraction
                            draggedMode = TimelineScrollInteractionMode.HANDLE
                            draggedStepIndex = selectedStepIndex
                            currentOnContentFractionSelected.value(detentedPosition.contentFraction)
                        }

                        fun rotateWheel(
                            wheelMode: TimelineScrollInteractionMode,
                            pointerDelta: Float,
                        ) {
                            wheelRemainderPx += pointerDelta
                            val requestedStepDelta =
                                (wheelRemainderPx / wheelStepDistancePx).toInt()
                            val move = hierarchy.move(
                                mode = wheelMode,
                                selectedStepIndex = selectedStepIndex,
                                requestedStopDelta = requestedStepDelta,
                            )
                            wheelRemainderPx = if (
                                move.appliedStopDelta == requestedStepDelta
                            ) {
                                wheelRemainderPx -
                                    move.appliedStopDelta * wheelStepDistancePx
                            } else {
                                0f
                            }
                            draggedMode = wheelMode
                            if (move.stepIndex == selectedStepIndex) return

                            selectedStepIndex = move.stepIndex
                            val contentFraction = currentStepFractions.value[selectedStepIndex]
                            draggedContentFraction = contentFraction
                            draggedStepIndex = selectedStepIndex
                            currentOnStepSelected.value(selectedStepIndex)
                        }

                        try {
                            selectHandlePosition(down.position.y)
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                change.consume()
                                val pointerDelta = change.position.y - previousPointerY
                                previousPointerY = change.position.y

                                val inwardDistance = when (layoutDirection) {
                                    LayoutDirection.Ltr -> -change.position.x
                                    LayoutDirection.Rtl -> change.position.x - size.width
                                }.coerceAtLeast(0f)
                                val nextMode = resolveTimelineScrollInteractionMode(
                                    currentMode = mode,
                                    inwardDistancePx = inwardDistance,
                                    yearStartPx = yearStartPx,
                                    monthStartPx = monthStartPx,
                                    dayStartPx = dayStartPx,
                                    hysteresisPx = laneHysteresisPx,
                                )
                                if (nextMode != mode) {
                                    mode = nextMode
                                    wheelRemainderPx = 0f
                                    if (mode == TimelineScrollInteractionMode.HANDLE) {
                                        selectHandlePosition(change.position.y)
                                    } else {
                                        draggedMode = mode
                                    }
                                } else if (mode == TimelineScrollInteractionMode.HANDLE) {
                                    selectHandlePosition(change.position.y)
                                } else {
                                    rotateWheel(mode, pointerDelta)
                                }
                            }
                        } finally {
                            draggedHandleFraction = null
                            draggedContentFraction = null
                            draggedMode = null
                            draggedStepIndex = null
                        }
                    }
                },
        )
    }
}

@Composable
private fun TimelineDateWheel(
    year: TimelineDateWheelColumnState,
    month: TimelineDateWheelColumnState,
    day: TimelineDateWheelColumnState,
    interactionMode: TimelineScrollInteractionMode,
    handleModeDescription: String,
    yearModeDescription: String,
    monthModeDescription: String,
    dayModeDescription: String,
    wheelHeight: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    val modeDescription = when (interactionMode) {
        TimelineScrollInteractionMode.HANDLE -> handleModeDescription
        TimelineScrollInteractionMode.YEAR -> yearModeDescription
        TimelineScrollInteractionMode.MONTH -> monthModeDescription
        TimelineScrollInteractionMode.DAY -> dayModeDescription
    }
    Row(
        modifier = modifier
            .testTag("timeline-date-labels")
            .semantics { stateDescription = modeDescription }
            .width(TimelineDateLevelsWidth)
            .height(wheelHeight)
            .clipToBounds(),
    ) {
        TimelineDateWheelColumn(
            column = day,
            mode = TimelineScrollInteractionMode.DAY,
            interactionMode = interactionMode,
            contentDescription = dayModeDescription,
            width = TimelineDayWheelWidth,
            wheelHeight = wheelHeight,
            testTag = "timeline-day-wheel",
        )
        TimelineDateWheelColumn(
            column = month,
            mode = TimelineScrollInteractionMode.MONTH,
            interactionMode = interactionMode,
            contentDescription = monthModeDescription,
            width = TimelineMonthWheelWidth,
            wheelHeight = wheelHeight,
            testTag = "timeline-month-wheel",
        )
        TimelineDateWheelColumn(
            column = year,
            mode = TimelineScrollInteractionMode.YEAR,
            interactionMode = interactionMode,
            contentDescription = yearModeDescription,
            width = TimelineYearWheelWidth,
            wheelHeight = wheelHeight,
            testTag = "timeline-year-wheel",
        )
    }
}

@Composable
private fun TimelineDateWheelColumn(
    column: TimelineDateWheelColumnState,
    mode: TimelineScrollInteractionMode,
    interactionMode: TimelineScrollInteractionMode,
    contentDescription: String,
    width: androidx.compose.ui.unit.Dp,
    wheelHeight: androidx.compose.ui.unit.Dp,
    testTag: String,
) {
    key(column.labels) {
        TimelineDateWheelColumnContent(
            column = column,
            mode = mode,
            interactionMode = interactionMode,
            contentDescription = contentDescription,
            width = width,
            wheelHeight = wheelHeight,
            testTag = testTag,
        )
    }
}

@Composable
private fun TimelineDateWheelColumnContent(
    column: TimelineDateWheelColumnState,
    mode: TimelineScrollInteractionMode,
    interactionMode: TimelineScrollInteractionMode,
    contentDescription: String,
    width: androidx.compose.ui.unit.Dp,
    wheelHeight: androidx.compose.ui.unit.Dp,
    testTag: String,
) {
    val animatedIndex by animateFloatAsState(
        targetValue = column.selectedIndex.toFloat(),
        animationSpec = tween(durationMillis = 180),
        label = "$testTag-position",
    )
    val density = LocalDensity.current
    val rowHeight = 32.dp * maxOf(1f, density.fontScale)
    val rowHeightPx = with(density) { rowHeight.toPx() }
    val wheelHeightPx = with(density) { wheelHeight.toPx() }
    val fullyVisibleDistance = (
        (wheelHeightPx - rowHeightPx) / (2f * rowHeightPx)
        ).coerceAtLeast(0f)
    val firstVisibleStep = (animatedIndex.toInt() - 3).coerceAtLeast(0)
    val lastVisibleStep = (ceil(animatedIndex).toInt() + 3).coerceAtMost(column.labels.lastIndex)
    val active = interactionMode == TimelineScrollInteractionMode.HANDLE || interactionMode == mode
    val selectedBackground = if (active) {
        MaterialTheme.colorScheme.primaryContainer
    } else {
        Color.Black.copy(alpha = 0.76f)
    }
    val selectedContentColor = if (active) {
        MaterialTheme.colorScheme.onPrimaryContainer
    } else {
        Color.White
    }
    val selectedTextStyle = MaterialTheme.typography.labelLarge.copy(
        fontWeight = FontWeight.SemiBold,
    )
    val contextualTextStyle = MaterialTheme.typography.labelMedium.copy(
        fontWeight = FontWeight.Medium,
    )

    Box(
        modifier = Modifier
            .width(width)
            .fillMaxHeight()
            .testTag(testTag)
            .semantics {
                this.contentDescription = contentDescription
                stateDescription = column.labels[column.selectedIndex]
            },
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 2.dp)
                .height((rowHeight - 4.dp).coerceAtLeast(36.dp)),
            shape = RoundedCornerShape(percent = 50),
            color = selectedBackground,
        ) {}
        for (stepIndex in firstVisibleStep..lastVisibleStep) {
            val distance = stepIndex - animatedIndex
            val absoluteDistance = abs(distance)
            if (absoluteDistance > fullyVisibleDistance + TIMELINE_SCROLL_EPSILON) continue
            val opacity = 1f - 0.08f * absoluteDistance.coerceAtMost(2f)
            val scale = 1.04f - 0.08f * absoluteDistance.coerceAtMost(2f)
            Box(
                modifier = Modifier
                    .offset {
                        IntOffset(
                            x = 0,
                            y = (distance * rowHeightPx).roundToInt(),
                        )
                    }
                    .testTag("$testTag-step-$stepIndex")
                    .then(
                        if (stepIndex == column.selectedIndex) {
                            Modifier
                        } else {
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.Black.copy(alpha = 0.76f))
                                .padding(horizontal = 6.dp, vertical = 3.dp)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = column.labels[stepIndex],
                    modifier = Modifier.graphicsLayer {
                        alpha = opacity
                        scaleX = scale
                        scaleY = scale
                    },
                    color = if (stepIndex == column.selectedIndex) {
                        selectedContentColor
                    } else {
                        Color.White
                    },
                    style = if (stepIndex == column.selectedIndex) {
                        selectedTextStyle
                    } else {
                        contextualTextStyle
                    },
                    maxLines = 1,
                )
            }
        }
    }
}


private data class ProvisionalTimelineGrid(
    val profile: TimelineGridProfile,
    val columns: Int,
    val anchor: TimelineGridAnchor?,
    val generation: Long,
)

private data class PendingTimelineGridAnchor(
    val anchor: TimelineGridAnchor,
    val generation: Long,
)

private data class TimelineGridAnchor(
    val key: String,
    val fallbackIndex: Int,
    val scrollOffset: Int,
    val snapshot: ItemSnapshotList<MediaTile>,
)

private class TimelineSnapshotIdentity(initialItems: List<MediaTile>) {
    private var items = initialItems
    private var token = Any()

    fun tokenFor(candidate: List<MediaTile>): Any {
        if (items !== candidate) {
            items = candidate
            token = Any()
        }
        return token
    }
}

private fun sameTimelineSnapshot(
    first: ItemSnapshotList<MediaTile>,
    second: ItemSnapshotList<MediaTile>,
): Boolean = first === second || first.items === second.items

internal fun timelineTileSaveableKey(tile: MediaTile): String {
    val key = tile.key
    return "${key.volumeName.length}:${key.volumeName}:${key.kind.canonicalDiscriminator}:${key.mediaStoreId}"
}

private fun LazyGridState.timelineAnchor(
    centroid: Offset,
    snapshot: ItemSnapshotList<MediaTile>,
    preferredKey: String? = null,
): TimelineGridAnchor? {
    val mediaItems = layoutInfo.visibleItemsInfo.filter { item ->
        val key = item.key as? String
        key != null && key != "append-error" && !key.startsWith("day:")
    }
    val item = if (preferredKey == null) {
        mediaItems.minByOrNull { candidate ->
            val deltaX = candidate.offset.x + candidate.size.width / 2f - centroid.x
            val deltaY = candidate.offset.y + candidate.size.height / 2f - centroid.y
            deltaX * deltaX + deltaY * deltaY
        }
    } else {
        mediaItems.firstOrNull { it.key == preferredKey }
    } ?: return null
    return TimelineGridAnchor(
        key = item.key as String,
        fallbackIndex = item.index,
        scrollOffset = -item.offset.y,
        snapshot = snapshot,
    )
}

internal fun resolveTimelineReplacementLazyIndex(
    snapshot: ItemSnapshotList<MediaTile>,
    timelineIndex: TimelineIndex,
    start: Int,
    end: Int,
    key: String,
): Int? {
    val safeStart = start.coerceAtLeast(0)
    for (index in safeStart until minOf(end, snapshot.size)) {
        val tile = snapshot[index] ?: continue
        if (timelineTileSaveableKey(tile) == key) {
            return resolveTimelineLazyIndex(
                timelineIndex = timelineIndex,
                start = safeStart,
                itemIndex = index,
            )
        }
    }
    return null
}

internal fun resolveTimelineLazyIndex(
    timelineIndex: TimelineIndex,
    start: Int,
    itemIndex: Int,
): Int {
    require(start in 0..timelineIndex.itemCount)
    require(itemIndex in start until timelineIndex.itemCount)
    val headerCount = timelineIndex.days.count { day ->
        day.startIndex in start..itemIndex
    }
    return itemIndex - start + headerCount
}


private suspend fun PointerInputScope.detectTimelineGridZoom(
    configuration: () -> TimelineGridConfiguration,
    renderedColumns: () -> Int,
    maximumColumns: (TimelineGridProfile) -> Int,
    snapshot: () -> ItemSnapshotList<MediaTile>,
    gridState: LazyGridState,
    onStep: (TimelineGridProfile, Int, TimelineGridAnchor?, Long?) -> Long,
    onFinished: (TimelineGridProfile, TimelineGridColumnChoice, Long) -> Unit,
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var capturedIds: List<PointerId>? = null
        var capturedProfile: TimelineGridProfile? = null
        var currentColumns = 1
        var previousSpan = 0f
        var accumulatedScale = 1f
        var anchor: TimelineGridAnchor? = null
        var generation: Long? = null
        var changed = false

        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            if (capturedIds == null && pressed.size >= 2) {
                val participants = pressed.take(2)
                capturedIds = participants.map { it.id }
                capturedProfile = configuration().profile
                currentColumns = renderedColumns()
                val centroid = participants.timelineCentroid()
                anchor = gridState.timelineAnchor(centroid, snapshot())
                previousSpan = participants.timelineSpan(centroid)
                event.changes.forEach { it.consume() }
                continue
            }
            val ids = capturedIds
            if (ids == null) {
                if (pressed.isEmpty()) return@awaitEachGesture
                continue
            }

            event.changes.forEach { it.consume() }
            val participants = ids.map { id ->
                event.changes.firstOrNull { it.id == id }
            }
            if (participants.any { it?.pressed != true }) {
                if (changed) {
                    val profile = requireNotNull(capturedProfile)
                    currentColumns = minOf(currentColumns, maximumColumns(profile))
                    val finalChoice = TimelineGridColumnChoice.fixed(currentColumns)
                    val settledGeneration = generation
                    if (finalChoice != null && settledGeneration != null) {
                        onFinished(profile, finalChoice, settledGeneration)
                    }
                }
                return@awaitEachGesture
            }

            val capturedChanges = participants.filterNotNull()
            val centroid = capturedChanges.timelineCentroid()
            val span = capturedChanges.timelineSpan(centroid)
            if (previousSpan > 0f && span > 0f) {
                accumulatedScale *= span / previousSpan
            }
            previousSpan = span
            val profile = requireNotNull(capturedProfile)

            while (accumulatedScale >= 1.15f) {
                currentColumns = minOf(currentColumns, maximumColumns(profile))
                if (currentColumns <= 2) {
                    accumulatedScale = 1f
                    break
                }
                accumulatedScale /= 1.15f
                currentColumns -= 1
                anchor = gridState.timelineAnchor(
                    centroid = centroid,
                    snapshot = anchor?.snapshot ?: snapshot(),
                    preferredKey = anchor?.key,
                ) ?: anchor
                generation = onStep(profile, currentColumns, anchor, generation)
                changed = true
            }
            while (accumulatedScale <= 1f / 1.15f) {
                val liveMaximum = maximumColumns(profile)
                currentColumns = minOf(currentColumns, liveMaximum)
                if (currentColumns >= liveMaximum || liveMaximum < 2) {
                    accumulatedScale = 1f
                    break
                }
                accumulatedScale *= 1.15f
                currentColumns += 1
                anchor = gridState.timelineAnchor(
                    centroid = centroid,
                    snapshot = anchor?.snapshot ?: snapshot(),
                    preferredKey = anchor?.key,
                ) ?: anchor
                generation = onStep(profile, currentColumns, anchor, generation)
                changed = true
            }
        }
    }
}

private fun List<PointerInputChange>.timelineCentroid(): Offset {
    val sum = fold(Offset.Zero) { accumulated, change -> accumulated + change.position }
    return sum / size.toFloat()
}

private fun List<PointerInputChange>.timelineSpan(centroid: Offset): Float =
    fold(0f) { accumulated, change ->
        val delta = change.position - centroid
        accumulated + sqrt(delta.x * delta.x + delta.y * delta.y)
    } / size.toFloat()

@Composable
private fun TimelineTile(
    tile: MediaTile,
    preview: TimelinePreview,
) {
    val isolatedName = BidiFormatter.getInstance().unicodeWrap(tile.displayName)
    val mediaDescription = if (tile.key.kind == MediaKind.VIDEO) {
        stringResource(R.string.browse_timeline_video_description, isolatedName)
    } else {
        isolatedName
    }
    val badge = when {
        tile.key.kind == MediaKind.VIDEO ->
            DateUtils.formatElapsedTime((tile.durationMillis / 1_000L).coerceAtLeast(0L))
        tile.mimeType == "image/gif" -> "GIF"
        else -> null
    }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(1f)
            .clip(MaterialTheme.shapes.small)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .timelineInnerEdgeScrim(
                shape = MaterialTheme.shapes.small,
                edgeColor = MaterialTheme.colorScheme.onSurface,
            )
            .semantics { contentDescription = mediaDescription },
    ) {
        preview(
            tile,
            mediaDescription,
            stringResource(R.string.browse_timeline_preview_unavailable),
            Modifier.fillMaxSize(),
        )
        if (badge != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(32.dp)
                    .background(
                        Brush.verticalGradient(
                            listOf(
                                Color.Transparent,
                                MaterialTheme.colorScheme.scrim.copy(alpha = 0.68f),
                            ),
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
                    .testTag(
                        if (tile.key.kind == MediaKind.VIDEO) {
                            "timeline-duration"
                        } else {
                            "timeline-gif"
                        },
                    ),
            )
        }
    }
}

private fun Modifier.timelineInnerEdgeScrim(
    shape: Shape,
    edgeColor: Color,
): Modifier = drawWithCache {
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

private fun localEpochDay(timestamp: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(timestamp).atZone(zone).toLocalDate().toEpochDay()

private fun dayLabel(timestamp: Long, locale: Locale, today: String, yesterday: String): String {
    if (DateUtils.isToday(timestamp)) return today
    val calendar = Calendar.getInstance().apply {
        timeInMillis = System.currentTimeMillis()
        add(Calendar.DAY_OF_YEAR, -1)
    }
    if (localEpochDay(timestamp, ZoneId.systemDefault()) == localEpochDay(calendar.timeInMillis, ZoneId.systemDefault())) {
        return yesterday
    }
    return DateFormat.getDateInstance(DateFormat.LONG, locale).format(Date(timestamp))
}
