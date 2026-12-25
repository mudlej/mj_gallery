package com.mudlej.mjgallery.feature.browse

import android.text.BidiFormatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.domain.media.TrashPosition
import com.mudlej.mjgallery.domain.media.TrashSortField
import com.mudlej.mjgallery.domain.media.localCaptureEpochDay
import com.mudlej.mjgallery.library.TrashDay
import com.mudlej.mjgallery.library.TrashItem
import com.mudlej.mjgallery.library.contains
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow
import com.mudlej.mjgallery.design.MjHeaderScroll
import com.mudlej.mjgallery.design.mjUnderHeader
import com.mudlej.mjgallery.design.MjHeaderSettle

internal sealed interface TrashGridEntry {
    data class Header(val day: LocalDate?) : TrashGridEntry
    data class Media(val item: TrashItem, val sourceIndex: Int) : TrashGridEntry
}

internal fun trashSectionDay(position: TrashPosition, field: TrashSortField, zone: ZoneId): LocalDate? = when (field) {
    TrashSortField.DATE_DELETED -> position.trashedAtMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
    TrashSortField.DATE_TAKEN -> LocalDate.ofEpochDay(localCaptureEpochDay(position.timelineInstant))
    else -> null
}

internal fun trashDay(field: TrashSortField, day: LocalDate?, zone: ZoneId): TrashDay = when {
    day == null -> TrashDay(field, null, null)
    field == TrashSortField.DATE_TAKEN -> TrashDay(field, day.toEpochDay() * DAY_MILLIS, (day.toEpochDay() + 1) * DAY_MILLIS)
    else -> TrashDay(field, day.atStartOfDay(zone).toInstant().toEpochMilli(),
        day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
}

private const val DAY_MILLIS = 86_400_000L

internal fun trashGridEntries(items: List<TrashItem>, zone: ZoneId, field: TrashSortField = TrashSortField.DATE_DELETED):
    List<TrashGridEntry> = buildList {
    var previousDay: LocalDate? = null
    items.forEachIndexed { index, item ->
        if (field.grouped) {
            val day = trashSectionDay(item.media.trashPosition ?: TrashPosition(item.trashedAtMillis, item.media.key), field, zone)
            if (index == 0 || day != previousDay) add(TrashGridEntry.Header(day))
            previousDay = day
        }
        add(TrashGridEntry.Media(item, index))
    }
}

internal class TrashDayToggles(
    val selection: MediaSelectionState,
    val count: suspend (TrashDay) -> Int?,
    val onToggle: (TrashDay, Boolean) -> Unit,
)

@Composable
internal fun TrashGrid(presentation: TrashPresentation, items: LazyPagingItems<TrashItem>, preview: TimelinePreview,
    bottom: Float, nowSeconds: Long, toggles: TrashDayToggles?, onPlaced: (Long) -> Unit,
    onAnchor: (TrashPosition, Int) -> Unit, modifier: Modifier, headerScroll: MjHeaderScroll? = null) {
    val zone = ZoneId.systemDefault()
    val field = presentation.field
    val entries = remember(items.itemSnapshotList.items, zone, field) { trashGridEntries(items.itemSnapshotList.items, zone, field) }
    val grid = rememberLazyGridState()
    MjHeaderSettle(headerScroll, grid)
    LaunchedEffect(presentation.generation, entries) {
        if (presentation.positioned || entries.isEmpty()) return@LaunchedEffect
        val target = presentation.anchor?.key
        val index = entries.indexOfFirst { it is TrashGridEntry.Media && it.item.media.key == target }
            .takeIf { it >= 0 } ?: entries.indexOfFirst { it is TrashGridEntry.Media }
        if (index < 0) return@LaunchedEffect
        grid.scrollToItem(if (target == null) 0 else index,
            if (target == null) 0 else -presentation.pixelOffset)
        val placedKey = "media:${(entries[index] as TrashGridEntry.Media).item.media.key}"
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.any { it.key == placedKey } }.first { it }
        onPlaced(presentation.generation)
    }
    LaunchedEffect(grid, entries, presentation.positioned) {
        snapshotFlow {
            if (!presentation.positioned || grid.isScrollInProgress) return@snapshotFlow null
            grid.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
                (entries.getOrNull(info.index) as? TrashGridEntry.Media)?.item?.media?.trashPosition?.let { it to info.offset.y }
            }
        }.filterNotNull().distinctUntilChanged().collect { (position, offset) -> onAnchor(position, offset) }
    }
    val locale = LocalConfiguration.current.locales[0]
    val today = stringResource(R.string.browse_timeline_today)
    val yesterday = stringResource(R.string.browse_timeline_yesterday)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val columns = (maxWidth.value / 132f).toInt().coerceIn(2, 10)
        val gap = TIMELINE_GRID_ITEM_GAP_DP.dp
        val padding = TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp
        val tilePx = with(LocalDensity.current) { ((maxWidth - padding * 2 - gap * (columns - 1)) / columns).roundToPx() }
            .coerceAtLeast(1)
        VisiblePagingHints(items, grid, true) { (entries.getOrNull(it) as? TrashGridEntry.Media)?.sourceIndex }
        LazyVerticalGrid(GridCells.Fixed(columns), state = grid,
            modifier = Modifier.fillMaxSize().mjUnderHeader(headerScroll).alpha(if (presentation.positioned || presentation.anchor == null) 1f else 0f).testTag("trash-grid"),
            contentPadding = PaddingValues(start = padding, end = padding, top = 0.dp, bottom = bottom.coerceAtLeast(4f).dp),
            horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
            items(entries.size, key = { index -> when (val entry = entries[index]) {
                is TrashGridEntry.Header -> "day:${entry.day}"
                is TrashGridEntry.Media -> "media:${entry.item.media.key}"
            } }, span = { index -> if (entries[index] is TrashGridEntry.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = { index -> if (entries[index] is TrashGridEntry.Header) "header" else "tile" }) { index ->
                when (val entry = entries[index]) {
                    is TrashGridEntry.Header -> {
                        val label = entry.day?.let { dayLabel(it.toEpochDay(), locale, today, yesterday) }
                            ?: stringResource(R.string.browse_trash_unknown_date)
                        TrashDayHeader(label, trashDay(field, entry.day, zone), presentation, toggles)
                    }
                    is TrashGridEntry.Media -> {
                        val item = items.peekOr(entry.sourceIndex, entry.item) { it.media.key == entry.item.media.key } ?: entry.item
                        TrashTile(item, entry.sourceIndex, items.itemCount, nowSeconds, tilePx, preview)
                    }
                }
            }
            if (items.loadState.append is LoadState.Error || items.loadState.prepend is LoadState.Error) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    MjErrorState(stringResource(R.string.browse_trash_unavailable), items::retry, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun TrashTile(item: TrashItem, index: Int, count: Int, nowSeconds: Long, tilePx: Int, preview: TimelinePreview) {
    val retention = trashRetention(item.expiresAtSeconds, nowSeconds)
    val name = BidiFormatter.getInstance(LocalConfiguration.current.locales[0]).unicodeWrap(item.media.displayName)
    val description = withMediaDetails(item.media, stringResource(R.string.browse_timeline_item_position,
        stringResource(R.string.browse_trash_item_description, mediaTypeDescription(item.media, name), trashRetentionLabel(retention)),
        index + 1, count))
    val lastViewed = LocalLastViewedMedia.current.value == item.media.key
    val viewedDescription = if (lastViewed) stringResource(R.string.browse_last_viewed_item_description, description)
        else description
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.small)
        .background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        preview(item.media, viewedDescription, stringResource(R.string.browse_timeline_preview_unavailable),
            tilePx, Modifier.fillMaxSize().semantics(mergeDescendants = true) {})
        if (lastViewed) LastViewedLabel(Modifier.align(Alignment.TopStart))
        TrashRetentionChip(retention, Modifier.align(Alignment.BottomStart))
        MediaTypeBadge(item.media, Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
private fun TrashDayHeader(label: String, day: TrashDay, presentation: TrashPresentation, toggles: TrashDayToggles?) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f).semantics { heading() })
        if (toggles == null) return@Row
        val total by produceState<Int?>(null, day, presentation.snapshot, presentation.query) { value = toggles.count(day) }
        val selected = remember(toggles.selection.items, day) {
            toggles.selection.items.values.count { tile -> tile.trashPosition?.let(day::contains) == true }
        }
        val all = total.let { it != null && it > 0 && selected >= it }
        val description = stringResource(if (all) R.string.browse_trash_deselect_day else R.string.browse_trash_select_day, label)
        Box(Modifier.size(48.dp)
            .toggleable(value = all, enabled = total != null && total != 0, role = Role.Checkbox) { toggles.onToggle(day, it) }
            .semantics { contentDescription = description }
            .testTag("trash-day-toggle:${day.start}"), contentAlignment = Alignment.Center) {
            Checkbox(checked = all, onCheckedChange = null)
        }
    }
}
