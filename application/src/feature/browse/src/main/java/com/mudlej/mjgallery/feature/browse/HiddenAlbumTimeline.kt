package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.mudlej.mjgallery.design.LocalMjVerticalHinge
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelinePositionComparator
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.domain.media.sectionDay
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

internal class HiddenAlbumPages(val pages: List<TimelinePageItem>, val days: TimelineDayIndex) {
    private val ordinals = HashMap<MediaKey, Int>(pages.size * 2).apply { pages.forEach { put(it.media.key, it.globalOrdinal) } }
    fun ordinalOf(key: MediaKey): Int = ordinals[key] ?: -1
}

internal fun hiddenAlbumPages(items: List<MediaTile>, zone: ZoneId): HiddenAlbumPages {
    val positions = items.map { TimelinePosition(it.timelineInstant, it.dateAdded, it.key) }
    val ordered = if (positions.zipWithNext().all { (a, b) -> TimelinePositionComparator.compare(a, b) <= 0 }) items.indices.toList()
        else items.indices.sortedWith { a, b -> TimelinePositionComparator.compare(positions[a], positions[b]) }
    val pages = ArrayList<TimelinePageItem>(items.size)
    ordered.forEachIndexed { ordinal, index ->
        val day = MediaSortField.DATE_TAKEN.sectionDay(positions[index], zone)
        pages += TimelinePageItem(items[index], positions[index], ordinal, 0L, day, day != pages.lastOrNull()?.epochDay)
    }
    val builder = TimelineDayIndex.Builder(0L, zone.id)
    var end = pages.size
    while (end > 0) {
        val day = pages[end - 1].epochDay
        var start = end - 1
        while (start > 0 && pages[start - 1].epochDay == day) start--
        builder.append(day, end - start)
        end = start
    }
    return HiddenAlbumPages(pages, builder.build())
}

internal class HiddenAlbumLayout(val pages: HiddenAlbumPages, val navigation: TimelineNavigation)

internal fun carriedHiddenAlbumLine(previous: HiddenAlbumLayout, next: HiddenAlbumLayout, line: Int, offset: Int): Pair<Int, Int> {
    val old = previous.navigation
    val nav = next.navigation
    if (line !in 0 until old.lineCount) return line.coerceIn(0, nav.lineCount - 1) to -offset
    val oldOrdinal = old.ordinalAtLine(line)
    val key = previous.pages.pages.getOrNull(oldOrdinal)?.media?.key
    val ordinal = key?.let(next.pages::ordinalOf)?.takeIf { it >= 0 } ?: oldOrdinal.coerceIn(0, next.pages.pages.size - 1)
    val header = old.isHeader(line) && ordinal == nav.ordinal(nav.dayAtOrdinal(ordinal))
    return nav.lineAt(ordinal, header) to -offset
}

@Composable
internal fun HiddenAlbumGrid(
    items: List<MediaTile>,
    preview: TimelinePreview,
    columns: (TimelineGridProfile) -> TimelineGridColumnChoice,
    viewerReturn: ViewerReturnRequest?,
    onPlaced: (ViewerReturnRequest, Boolean) -> Unit,
    modifier: Modifier,
) {
    val grid = rememberLazyListState()
    val locale = LocalConfiguration.current.locales[0]
    val layoutDirection = LocalLayoutDirection.current
    BoxWithConstraints(modifier.fillMaxSize().testTag("hidden-album-grid")) {
        val configuration = resolveTimelineGridProfile(maxWidth.value).let { TimelineGridConfiguration(it, columns(it)) }
        val columnCount = resolveTimelineColumnCount(maxWidth.value, configuration)
        val density = LocalDensity.current
        val padding = with(density) { TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp.roundToPx() }
        val gap = with(density) { TIMELINE_GRID_ITEM_GAP_DP.dp.roundToPx() }
        val gutter = resolveTimelineGutter(LocalMjVerticalHinge.current, constraints.maxWidth, columnCount, padding, gap,
            density.density, layoutDirection)
        val edge = gutter?.tileEdgePx ?: resolveTimelineTileEdgePx(constraints.maxWidth, columnCount, padding, gap)
        val header = with(density) { 40.dp.roundToPx() }
        val textMeasurer = rememberTextMeasurer(cacheSize = 0)
        val headerStyle = MaterialTheme.typography.titleSmall
        val today = stringResource(R.string.browse_timeline_today)
        val yesterday = stringResource(R.string.browse_timeline_yesterday)
        var prepared by remember { mutableStateOf<HiddenAlbumLayout?>(null) }
        LaunchedEffect(items, columnCount, edge, constraints.maxHeight, density, locale, headerStyle, gutter) {
            if (items.isEmpty()) return@LaunchedEffect
            val width = ((gutter?.startWidthPx ?: (constraints.maxWidth - 2 * padding)) - with(density) { 16.dp.roundToPx() })
                .coerceAtLeast(1)
            prepared = withContext(Dispatchers.Default) {
                val pages = hiddenAlbumPages(items, ZoneId.systemDefault())
                val days = pages.days
                val heights = IntArray(days.size) { displayDay ->
                    ensureActive()
                    maxOf(header, textMeasurer.measure(AnnotatedString(dayLabel(days.epochDay(days.size - 1 - displayDay), locale,
                        today, yesterday)), style = headerStyle, constraints = Constraints(maxWidth = width)).size.height)
                }
                HiddenAlbumLayout(pages, TimelineNavigation(days, TimelineDirection.NEWEST_FIRST, columnCount, edge.toFloat(),
                    constraints.maxHeight.toFloat(), gap.toFloat(), gap.toFloat(), header.toFloat(), gap.toFloat(),
                    headerHeightsPx = heights))
            }
        }
        val layout = prepared
        if (layout == null) {
            TimelineSkeletonGrid(configuration, 0f, Modifier.fillMaxSize())
            return@BoxWithConstraints
        }
        HiddenAlbumRows(grid, layout, preview, viewerReturn, onPlaced, gutter, edge)
        HiddenAlbumScrollHandle(grid, layout.navigation,
            Modifier.align(Alignment.CenterEnd).zIndex(1f)
                .then(gutter?.let { Modifier.width(with(density) { (it.endWidthPx + padding).toDp() }) } ?: Modifier))
    }
}

@Composable
private fun HiddenAlbumRows(
    grid: LazyListState,
    layout: HiddenAlbumLayout,
    preview: TimelinePreview,
    viewerReturn: ViewerReturnRequest?,
    onPlaced: (ViewerReturnRequest, Boolean) -> Unit,
    gutter: TimelineGutter?,
    edge: Int,
) {
    val laidOut = remember { arrayOfNulls<HiddenAlbumLayout>(1) }
    val firstBefore = remember(layout) { grid.layoutInfo.visibleItemsInfo.firstOrNull() }
    val previous = laidOut[0]
    if (previous != null && previous !== layout && firstBefore != null) {
        val carried = remember(layout) { carriedHiddenAlbumLine(previous, layout, firstBefore.index, firstBefore.offset) }
        SideEffect { if (laidOut[0] === previous) grid.requestScrollToItem(carried.first, carried.second) }
    }
    SideEffect { laidOut[0] = layout }
    val currentLayout by rememberUpdatedState(layout)
    var glowing by remember { mutableStateOf<MediaKey?>(null) }
    LaunchedEffect(viewerReturn) {
        val request = viewerReturn ?: return@LaunchedEffect
        val ordinal = currentLayout.pages.ordinalOf(request.position.key)
        if (ordinal >= 0) {
            val line = currentLayout.navigation.lineAt(ordinal)
            val info = grid.layoutInfo
            val row = info.visibleItemsInfo.firstOrNull { it.index == line }
            viewerReturnScrollOffset(row?.offset, row?.let { it.offset + it.size }, info.viewportStartOffset,
                info.viewportEndOffset, edge)?.let { grid.scrollToItem(line, it) }
            snapshotFlow { grid.layoutInfo.visibleItemsInfo.any { it.index == line } }.first { it }
            glowing = request.position.key
        }
        onPlaced(request, ordinal >= 0)
    }
    LaunchedEffect(glowing) {
        if (glowing == null) return@LaunchedEffect
        delay(RETURN_SWEEP_MILLIS.toLong())
        glowing = null
    }
    val pages = layout.pages.pages
    CompositionLocalProvider(LocalLastViewedMedia provides remember { mutableStateOf<MediaKey?>(null) }) {
        TimelineRows(layout.navigation, grid, pages.size, mediaAt = { pages.getOrNull(it) }, preview,
            LocalConfiguration.current.locales[0], timelineContentPadding(0f), Modifier.fillMaxSize(),
            renderIdentityMarkers = false, returnedKey = glowing, gutter = gutter)
    }
}

@Composable
private fun HiddenAlbumScrollHandle(grid: LazyListState, navigation: TimelineNavigation, modifier: Modifier) {
    val currentNavigation by rememberUpdatedState(navigation)
    val identity = remember(navigation.days.timeZoneId) {
        TimelineGenerationIdentity(1L, TimelineQuery(TimelineDirection.NEWEST_FIRST, navigation.days.timeZoneId))
    }
    var sequence by remember { mutableLongStateOf(0L) }
    var request by remember { mutableStateOf<TimelineNavigationRequest?>(null) }
    var inputEpoch by remember { mutableLongStateOf(0L) }
    LaunchedEffect(grid) {
        snapshotFlow { grid.isScrollInProgress }.distinctUntilChanged().filter { it }.collect { inputEpoch++ }
    }
    LaunchedEffect(request) {
        val pending = request?.takeIf { it.status == TimelineNavigationStatus.PENDING } ?: return@LaunchedEffect
        repeat(2) { withFrameNanos {} }
        if (request === pending) request = pending.copy(status = TimelineNavigationStatus.PLACED)
    }
    val activeFraction by remember(navigation) { derivedStateOf { grid.timelineFraction(navigation) } }
    val activeDay by remember(navigation) { derivedStateOf { grid.timelineDay(navigation) } }
    TimelineScrollHandle(activeFraction.toMillionths(), navigation, 0f,
        activeDay = activeDay,
        navigationRequest = request,
        viewportFraction = { grid.timelineFraction(currentNavigation) },
        viewportInputEpoch = inputEpoch,
        onPositionSelected = { position, fraction, handle ->
            val accepted = TimelineNavigationRequest(++sequence, identity, 0L, position, contentFraction = fraction,
                handleFraction = handle)
            grid.requestScrollToItem(currentNavigation.lineAt(position.globalOrdinal, position.header), position.scrollOffset)
            request = accepted
            accepted
        },
        modifier = modifier,
    )
}
