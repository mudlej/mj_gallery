package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.MediaKey
import java.util.Locale

@Composable
internal fun TimelineRows(
    navigation: TimelineNavigation,
    state: LazyListState,
    itemCount: Int,
    mediaAt: (Int) -> TimelinePageItem?,
    preview: TimelinePreview,
    locale: Locale,
    contentPadding: PaddingValues,
    modifier: Modifier,
    renderIdentityMarkers: Boolean,
    returnedKey: MediaKey? = null,
    gutter: TimelineGutter? = null,
) {
    val density = LocalDensity.current
    val edge = with(density) { navigation.tileEdgePx.toDp() }
    val currentPreview by rememberUpdatedState(preview)
    val currentCount by rememberUpdatedState(itemCount)
    val currentMarkers by rememberUpdatedState(renderIdentityMarkers)
    val lastViewed = LocalLastViewedMedia.current.value
    val tiles = remember { mutableMapOf<MediaKey, @Composable (TimelinePageItem, Int, Boolean, Boolean) -> Unit>() }
    val page = MaterialTheme.colorScheme.surface
    val split = gutter?.startColumns ?: 0
    LazyColumn(
        state = state,
        contentPadding = contentPadding,
        verticalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
        modifier = modifier.testTag("timeline-grid"),
    ) {
        items(
            count = navigation.lineCount,
            key = { line ->
                val day = navigation.dayAtLine(line)
                "${navigation.epochDay(day)}:${line - navigation.lineAt(navigation.ordinal(day), true)}"
            },
            contentType = { if (navigation.isHeader(it)) "header" else "row" },
        ) { line ->
            val day = navigation.dayAtLine(line)
            if (navigation.isHeader(line)) {
                TimelineDayHeader(navigation.epochDay(day), locale,
                    Modifier.requiredHeight(with(density) { navigation.headerHeight(day).toDp() })
                        .then(if (gutter == null) Modifier else Modifier.width(with(density) { gutter.startWidthPx.toDp() }))
                        .testTag("timeline-day:${navigation.epochDay(day)}"))
            } else {
                val first = navigation.ordinalAtLine(line)
                val count = navigation.count(day)
                val rows = (count + navigation.columns - 1) / navigation.columns
                val row = (first - navigation.ordinal(day)) / navigation.columns
                val lastRowCount = count - (rows - 1) * navigation.columns
                Row(
                    horizontalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
                    modifier = Modifier.height(edge).testTag("timeline-row:$first"),
                ) {
                    repeat(navigation.columns) { column ->
                        val ordinal = first + column
                        val inDay = ordinal < navigation.ordinal(day) + navigation.count(day)
                        val item = if (inDay) mediaAt(ordinal) else null
                        if (gutter != null && column == gutter.startColumns) Spacer(Modifier.weight(1f))
                        val corners = if (inDay) timelineTileCorners(row, rows, column, navigation.columns, lastRowCount, split) else 0
                        Box((if (gutter == null) Modifier.weight(1f) else Modifier.width(edge)).timelineDayBlockCorners(corners, page)) {
                            if (item != null) {
                                val tile = remember(item.media.key) {
                                    tiles.getOrPut(item.media.key) {
                                        movableContentOf { value: TimelinePageItem, size: Int, glowing: Boolean, viewed: Boolean ->
                                            DisposableEffect(value.media.key) {
                                                onDispose { tiles.remove(value.media.key) }
                                            }
                                            TimelineTile(value, currentCount, currentPreview, size, currentMarkers, glowing = glowing, lastViewed = viewed)
                                        }
                                    }
                                }
                                tile(item, navigation.tileEdgePx.toInt(), item.media.key == returnedKey, item.media.key == lastViewed)
                            } else if (inDay) {
                                Box(Modifier.fillMaxSize().aspectRatio(1f)
                                    .clip(TimelineTileShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                                    .clearAndSetSemantics {})
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun LazyListState.timelineAnchor(
    navigation: TimelineNavigation,
    layout: TimelineLocalLayout,
    identity: TimelineGenerationIdentity,
): TimelineViewportAnchor? {
    for (row in layoutInfo.visibleItemsInfo) {
        if (row.index >= navigation.lineCount || navigation.isHeader(row.index)) continue
        val first = navigation.ordinalAtLine(row.index)
        val item = (first until minOf(first + navigation.columns, navigation.ordinal(navigation.dayAtLine(row.index) + 1)))
            .firstNotNullOfOrNull { layout.mediaSlot(it)?.let(layout::mediaAtSlot) } ?: continue
        return TimelineViewportAnchor(item.position, item.presentationRevision, row.offset, identity, item.globalOrdinal)
    }
    return null
}

internal fun LazyListState.timelineDay(navigation: TimelineNavigation): Int {
    val visible = layoutInfo.visibleItemsInfo
    val first = visible.firstOrNull { it.offset + it.size > 0 } ?: visible.firstOrNull() ?: return -1
    if (first.index !in 0 until navigation.lineCount) return -1
    return navigation.dayAtLine(first.index)
}

internal fun LazyListState.timelineFraction(navigation: TimelineNavigation): Float {
    val first = layoutInfo.visibleItemsInfo.firstOrNull() ?: return 0f
    if (first.index !in 0 until navigation.lineCount) return 0f
    return navigation.fractionAtLine(first.index, -first.offset)
}
