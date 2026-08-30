package com.mudlej.mjgallery.feature.browse

import android.text.format.DateUtils
import android.text.BidiFormatter
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.paging.ItemSnapshotList
import androidx.paging.LoadState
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
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import java.text.DateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.ceil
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
private fun TimelineGrid(
    items: LazyPagingItems<MediaTile>,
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
    val countPerRegion = ceil(snapshot.size.toDouble() / regionCount.coerceAtLeast(1)).toInt()
    val start = regionIndex * countPerRegion
    val end = minOf(snapshot.size, start + countPerRegion)
    val locale = LocalConfiguration.current.locales[0]
    val zone = remember(LocalConfiguration.current) { ZoneId.systemDefault() }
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

        LaunchedEffect(pendingAnchor, snapshotToken, start, end, zone, renderedColumns) {
            val pending = pendingAnchor ?: return@LaunchedEffect
            val anchor = pending.anchor
            val targetIndex = if (sameTimelineSnapshot(anchor.snapshot, snapshot)) {
                anchor.fallbackIndex
            } else {
                withContext(Dispatchers.Default) {
                    resolveTimelineReplacementLazyIndex(
                        snapshot = snapshot,
                        start = start,
                        end = end,
                        key = anchor.key,
                        zone = zone,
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
                bottom = if (bottomOverlayClearanceDp > 0f) {
                    bottomOverlayClearanceDp.dp
                } else {
                    TIMELINE_GRID_ITEM_GAP_DP.dp
                },
            ),
            horizontalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
            verticalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
        ) {
            for (index in start until end) {
                val tile = snapshot[index] ?: continue
                val previous = if (index > 0) snapshot[index - 1] else null
                if (isTimelineDayBoundary(tile, previous, zone)) {
                    val day = localEpochDay(tile.timelineInstant, zone)
                    item(key = "day:$day", span = { GridItemSpan(maxLineSpan) }) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 40.dp)
                                .padding(horizontal = 8.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                text = dayLabel(
                                    timestamp = tile.timelineInstant,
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
                val key = tile.key
                item(key = timelineTileSaveableKey(tile)) {
                    LaunchedEffect(key, snapshot) {
                        if (items.itemSnapshotList === snapshot) items[index]
                    }
                    TimelineTile(tile, preview)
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
    start: Int,
    end: Int,
    key: String,
    zone: ZoneId,
): Int? {
    var lazyIndex = 0
    for (index in start.coerceAtLeast(0) until minOf(end, snapshot.size)) {
        val tile = snapshot[index] ?: continue
        val previous = if (index > 0) snapshot[index - 1] else null
        if (isTimelineDayBoundary(tile, previous, zone)) lazyIndex += 1
        if (timelineTileSaveableKey(tile) == key) return lazyIndex
        lazyIndex += 1
    }
    return null
}

private fun isTimelineDayBoundary(
    tile: MediaTile,
    previous: MediaTile?,
    zone: ZoneId,
): Boolean = localEpochDay(tile.timelineInstant, zone) != previous?.let {
    localEpochDay(it.timelineInstant, zone)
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
