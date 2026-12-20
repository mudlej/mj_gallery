package com.mudlej.mjgallery.feature.browse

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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjHeaderScroll
import com.mudlej.mjgallery.design.MjHeaderSettle
import com.mudlej.mjgallery.design.mjUnderHeader
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.localCaptureEpochDay
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import kotlin.math.roundToInt
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

internal sealed interface FavoritesGridEntry {
    val key: String

    data class Day(val epochDay: Long) : FavoritesGridEntry {
        override val key get() = "day:$epochDay"
    }
    data class Media(val tile: MediaTile, val sourceIndex: Int) : FavoritesGridEntry {
        override val key get() = "media:${tile.key}"
    }
}

internal fun favoritesGridEntries(media: List<MediaTile>): List<FavoritesGridEntry> = buildList {
    var previous: Long? = null
    media.forEachIndexed { index, tile ->
        val day = localCaptureEpochDay(tile.timelineInstant)
        if (day != previous) add(FavoritesGridEntry.Day(day))
        previous = day
        add(FavoritesGridEntry.Media(tile, index))
    }
}

@Composable
internal fun FavoritesGrid(
    presentation: FavoritesPresentation,
    items: LazyPagingItems<MediaTile>,
    preview: TimelinePreview,
    density: (TimelineGridProfile) -> MediaGridDensity,
    glowKey: MediaKey?,
    bottom: Float,
    headerScroll: MjHeaderScroll,
    onPlaced: (Long, Boolean) -> Unit,
    onAnchor: (TimelinePosition?, Int) -> Unit,
    modifier: Modifier,
) {
    val loaded = items.itemSnapshotList.items
    val entries = remember(loaded) { favoritesGridEntries(loaded) }
    val grid = rememberLazyGridState()
    MjHeaderSettle(headerScroll, grid)
    val placed by rememberUpdatedState(onPlaced)
    val anchor by rememberUpdatedState(onAnchor)
    LaunchedEffect(grid, entries, presentation.positioned) {
        snapshotFlow<Pair<TimelinePosition?, Int>?> {
            if (!presentation.positioned || grid.isScrollInProgress) return@snapshotFlow null
            val visible = grid.layoutInfo.visibleItemsInfo
            val first = visible.firstOrNull() ?: return@snapshotFlow null
            if (first.index == 0 && first.offset.y == 0) return@snapshotFlow null to 0
            visible.firstNotNullOfOrNull { info ->
                (entries.getOrNull(info.index) as? FavoritesGridEntry.Media)?.tile?.searchPosition()?.let { it to info.offset.y }
            }
        }.filterNotNull().distinctUntilChanged().collect { (position, offset) -> anchor(position, offset) }
    }
    val locale = LocalConfiguration.current.locales[0]
    val today = stringResource(R.string.browse_timeline_today)
    val yesterday = stringResource(R.string.browse_timeline_yesterday)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val profile = resolveTimelineGridProfile(maxWidth.value)
        val columns = resolveMediaGridColumnCount(maxWidth.value, MediaGridConfiguration(density(profile)))
        val gap = TIMELINE_GRID_ITEM_GAP_DP.dp
        val padding = TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp
        val tilePx = with(LocalDensity.current) { ((maxWidth - padding * 2 - gap * (columns - 1)) / columns).roundToPx() }
            .coerceAtLeast(1)
        val cellPx = with(LocalDensity.current) {
            (constraints.maxWidth - padding.roundToPx() * 2 - gap.roundToPx() * (columns - 1)) / columns
        }.coerceAtLeast(1)
        LaunchedEffect(presentation.generation, entries, cellPx) {
            if (presentation.positioned || entries.isEmpty()) return@LaunchedEffect
            val target = presentation.anchor?.key
            val index = if (target == null) 0 else entries.mediaIndex(target)
                .takeIf { it >= 0 } ?: entries.indexOfFirst { it is FavoritesGridEntry.Media }.takeIf { it >= 0 } ?: 0
            grid.scrollToItem(index, if (target == null) 0 else (-presentation.pixelOffset).coerceAtMost(cellPx - 1))
            grid.awaitShown(entries[index].key)
            val returned = presentation.returnKey?.let(entries::mediaIndex) ?: -1
            if (returned >= 0) {
                val info = grid.layoutInfo
                val row = info.visibleItemsInfo.firstOrNull { it.index == returned }
                viewerReturnScrollOffset(row?.offset?.y, row?.let { it.offset.y + it.size.height }, info.viewportStartOffset,
                    info.viewportEndOffset, row?.size?.height ?: cellPx,
                    (headerScroll.heightPx - headerScroll.collapsedPx).roundToInt())?.let { offset ->
                    grid.scrollToItem(returned, offset)
                    grid.awaitShown(entries[returned].key)
                }
            }
            placed(presentation.generation, returned >= 0)
        }
        VisiblePagingHints(items, grid, true) { (entries.getOrNull(it) as? FavoritesGridEntry.Media)?.sourceIndex }
        LazyVerticalGrid(GridCells.Fixed(columns), state = grid,
            modifier = Modifier.fillMaxSize().mjUnderHeader(headerScroll).alpha(if (presentation.positioned) 1f else 0f)
                .testTag("favorites-grid"),
            contentPadding = PaddingValues(start = padding, end = padding, top = 0.dp, bottom = bottom.coerceAtLeast(4f).dp),
            horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
            items(entries.size, key = { entries[it].key },
                span = { index -> if (entries[index] is FavoritesGridEntry.Day) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = { index -> entries[index]::class }) { index ->
                when (val entry = entries[index]) {
                    is FavoritesGridEntry.Day -> Text(dayLabel(entry.epochDay, locale, today, yesterday),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 8.dp, top = 14.dp)
                            .semantics { heading() })
                    is FavoritesGridEntry.Media -> {
                        val tile = items.peekOr(entry.sourceIndex, entry.tile) { it.key == entry.tile.key } ?: entry.tile
                        FavoriteTile(tile, tilePx, preview, tile.key == glowKey)
                    }
                }
            }
            if (items.loadState.append is LoadState.Error || items.loadState.prepend is LoadState.Error) {
                item(key = "favorites-page-error", span = { GridItemSpan(maxLineSpan) }) {
                    MjErrorState(stringResource(R.string.browse_favorites_unavailable), items::retry, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

private fun List<FavoritesGridEntry>.mediaIndex(key: MediaKey) =
    indexOfFirst { it is FavoritesGridEntry.Media && it.tile.key == key }

private suspend fun LazyGridState.awaitShown(key: String) {
    snapshotFlow { layoutInfo.visibleItemsInfo.any { it.key == key } }.first { it }
}

@Composable
private fun FavoriteTile(tile: MediaTile, tilePx: Int, preview: TimelinePreview, glowing: Boolean) {
    val name = BidiFormatter.getInstance(LocalConfiguration.current.locales[0]).unicodeWrap(tile.displayName)
    val description = withMediaDetails(tile, mediaTypeDescription(tile, name))
    val lastViewed = LocalLastViewedMedia.current.value == tile.key
    val viewedDescription = if (lastViewed) stringResource(R.string.browse_last_viewed_item_description, description)
        else description
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.small)
        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
        .viewerReturnGlow(glowing, MaterialTheme.colorScheme.primary)) {
        preview(tile, viewedDescription, stringResource(R.string.browse_timeline_preview_unavailable), tilePx,
            Modifier.fillMaxSize().semantics(mergeDescendants = true) {})
        if (lastViewed) LastViewedLabel(Modifier.align(Alignment.TopStart))
        MediaTypeBadge(tile, Modifier.align(Alignment.BottomEnd))
    }
}
