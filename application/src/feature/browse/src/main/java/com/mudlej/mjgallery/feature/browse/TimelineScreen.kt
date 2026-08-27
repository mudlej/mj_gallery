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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = 4.dp,
                top = 4.dp,
                end = 4.dp,
                bottom = if (bottomOverlayClearanceDp > 0f) {
                    bottomOverlayClearanceDp.dp
                } else {
                    4.dp
                },
            ),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
            userScrollEnabled = false,
        ) {
            items(12) {
                Box(
                    Modifier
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
    onGridColumnsChanged: (TimelineGridProfile, TimelineGridColumnChoice) -> Unit,
    preview: TimelinePreview,
    regionIndex: Int,
    regionCount: Int,
    modifier: Modifier,
    bottomOverlayClearanceDp: Float,
) {
    val gridState = rememberLazyGridState()
    val snapshot = items.itemSnapshotList
    val countPerRegion = ceil(snapshot.size.toDouble() / regionCount.coerceAtLeast(1)).toInt()
    val start = regionIndex * countPerRegion
    val end = minOf(snapshot.size, start + countPerRegion)
    val locale = LocalConfiguration.current.locales[0]
    val zone = remember(LocalConfiguration.current) { ZoneId.systemDefault() }
    var provisionalGrid by remember {
        mutableStateOf<Pair<TimelineGridProfile, Int>?>(null)
    }
    var pendingAnchor by remember { mutableStateOf<TimelineGridAnchor?>(null) }

    LaunchedEffect(gridConfiguration) {
        if (provisionalGrid?.first == gridConfiguration.profile) provisionalGrid = null
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val configuredColumns = resolveTimelineColumnCount(maxWidth.value, gridConfiguration)
        val maximumChoice = requireNotNull(
            TimelineGridColumnChoice.fixed(gridConfiguration.profile.maximumColumns),
        )
        val maximumColumns = resolveTimelineColumnCount(
            availableWidthDp = maxWidth.value,
            configuration = TimelineGridConfiguration(gridConfiguration.profile, maximumChoice),
        )
        val renderedColumns = provisionalGrid
            ?.takeIf { it.first == gridConfiguration.profile }
            ?.second
            ?.coerceAtMost(maximumColumns)
            ?: configuredColumns
        val currentConfiguration = rememberUpdatedState(gridConfiguration)
        val currentRenderedColumns = rememberUpdatedState(renderedColumns)
        val currentMaximumColumns = rememberUpdatedState(maximumColumns)
        val currentFinishedCallback = rememberUpdatedState(onGridColumnsChanged)
        val applyProvisional = rememberUpdatedState(
            newValue = {
                    profile: TimelineGridProfile,
                    columns: Int,
                    anchor: TimelineGridAnchor?,
                ->
                provisionalGrid = profile to columns
                if (anchor != null) pendingAnchor = anchor
            },
        )

        LaunchedEffect(renderedColumns, pendingAnchor, snapshot, start, end, zone) {
            val anchor = pendingAnchor ?: return@LaunchedEffect
            var lazyIndex = 0
            var matchingIndex: Int? = null
            for (index in start until end) {
                val tile = snapshot[index] ?: continue
                val previous = if (index > 0) snapshot[index - 1] else null
                if (localEpochDay(tile.timelineInstant, zone) != previous?.let {
                        localEpochDay(it.timelineInstant, zone)
                    }
                ) {
                    lazyIndex += 1
                }
                if (timelineTileSaveableKey(tile) == anchor.key) {
                    matchingIndex = lazyIndex
                    break
                }
                lazyIndex += 1
            }
            val totalItems = gridState.layoutInfo.totalItemsCount
            if (totalItems > 0) {
                gridState.requestScrollToItem(
                    index = matchingIndex
                        ?: anchor.fallbackIndex.coerceIn(0, totalItems - 1),
                    scrollOffset = anchor.scrollOffset,
                )
            }
            pendingAnchor = null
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
                        maximumColumns = { currentMaximumColumns.value },
                        gridState = gridState,
                        onStep = { profile, columns, anchor ->
                            applyProvisional.value(profile, columns, anchor)
                        },
                        onFinished = { profile, choice ->
                            currentFinishedCallback.value(profile, choice)
                        },
                    )
                },
            contentPadding = PaddingValues(
                start = 4.dp,
                top = 4.dp,
                end = 4.dp,
                bottom = if (bottomOverlayClearanceDp > 0f) {
                    bottomOverlayClearanceDp.dp
                } else {
                    4.dp
                },
            ),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            for (index in start until end) {
                val tile = snapshot[index] ?: continue
                val previous = if (index > 0) snapshot[index - 1] else null
                if (localEpochDay(tile.timelineInstant, zone) != previous?.let {
                        localEpochDay(it.timelineInstant, zone)
                    }
                ) {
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

private data class TimelineGridAnchor(
    val key: Any,
    val fallbackIndex: Int,
    val scrollOffset: Int,
)

private fun timelineTileSaveableKey(tile: MediaTile): String {
    val key = tile.key
    return "${key.volumeName.length}:${key.volumeName}:${key.kind.canonicalDiscriminator}:${key.mediaStoreId}"
}

private fun LazyGridState.timelineAnchor(
    centroid: Offset,
    preferredKey: Any? = null,
): TimelineGridAnchor? {
    val mediaItems = layoutInfo.visibleItemsInfo.filter { item ->
        val key = item.key as? String
        key != null && key != "append-error" && !key.startsWith("day:")
    }
    val item = preferredKey
        ?.let { key -> mediaItems.firstOrNull { it.key == key } }
        ?: mediaItems.minByOrNull { candidate ->
            val deltaX = candidate.offset.x + candidate.size.width / 2f - centroid.x
            val deltaY = candidate.offset.y + candidate.size.height / 2f - centroid.y
            deltaX * deltaX + deltaY * deltaY
        }
        ?: return null
    return TimelineGridAnchor(
        key = item.key,
        fallbackIndex = item.index,
        scrollOffset = -item.offset.y,
    )
}

private suspend fun PointerInputScope.detectTimelineGridZoom(
    configuration: () -> TimelineGridConfiguration,
    renderedColumns: () -> Int,
    maximumColumns: () -> Int,
    gridState: LazyGridState,
    onStep: (TimelineGridProfile, Int, TimelineGridAnchor?) -> Unit,
    onFinished: (TimelineGridProfile, TimelineGridColumnChoice) -> Unit,
) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        var active = false
        var changed = false
        var capturedProfile: TimelineGridProfile? = null
        var capturedMaximum = 1
        var currentColumns = 1
        var previousSpan = 0f
        var accumulatedScale = 1f
        var anchor: TimelineGridAnchor? = null

        while (true) {
            val event = awaitPointerEvent()
            val pressed = event.changes.filter { it.pressed }
            if (!active && pressed.size >= 2) {
                active = true
                capturedProfile = configuration().profile
                capturedMaximum = maximumColumns()
                currentColumns = renderedColumns()
                val centroid = pressed.timelineCentroid()
                anchor = gridState.timelineAnchor(centroid)
                previousSpan = pressed.timelineSpan(centroid)
                event.changes.forEach { it.consume() }
                continue
            }
            if (!active) {
                if (pressed.isEmpty()) return@awaitEachGesture
                continue
            }

            event.changes.forEach { it.consume() }
            if (pressed.isEmpty()) {
                if (changed) {
                    val finalChoice = requireNotNull(TimelineGridColumnChoice.fixed(currentColumns))
                    onFinished(requireNotNull(capturedProfile), finalChoice)
                }
                return@awaitEachGesture
            }
            if (pressed.size < 2 || capturedMaximum < 2) continue

            val centroid = pressed.timelineCentroid()
            val span = pressed.timelineSpan(centroid)
            if (previousSpan > 0f && span > 0f) {
                accumulatedScale *= span / previousSpan
            }
            previousSpan = span

            while (accumulatedScale >= 1.15f) {
                if (currentColumns <= 2) {
                    accumulatedScale = 1f
                    break
                }
                accumulatedScale /= 1.15f
                currentColumns -= 1
                anchor = gridState.timelineAnchor(centroid, anchor?.key) ?: anchor
                onStep(requireNotNull(capturedProfile), currentColumns, anchor)
                changed = true
            }
            while (accumulatedScale <= 1f / 1.15f) {
                if (currentColumns >= capturedMaximum) {
                    accumulatedScale = 1f
                    break
                }
                accumulatedScale *= 1.15f
                currentColumns += 1
                anchor = gridState.timelineAnchor(centroid, anchor?.key) ?: anchor
                onStep(requireNotNull(capturedProfile), currentColumns, anchor)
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
