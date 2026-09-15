package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.requiredHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.domain.media.TimelinePageItem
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
) {
    val density = LocalDensity.current
    val edge = with(density) { navigation.tileEdgePx.toDp() }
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
                "${navigation.days.presentationRevision}:${navigation.epochDay(day)}:${line - navigation.lineAt(navigation.ordinal(day), true)}"
            },
            contentType = { if (navigation.isHeader(it)) "header" else "row" },
        ) { line ->
            val day = navigation.dayAtLine(line)
            if (navigation.isHeader(line)) {
                TimelineDayHeader(navigation.epochDay(day), locale,
                    Modifier.requiredHeight(with(density) { navigation.headerHeight(day).toDp() })
                        .testTag("timeline-day:${navigation.epochDay(day)}"))
            } else {
                val first = navigation.ordinalAtLine(line)
                Row(
                    horizontalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
                    modifier = Modifier.height(edge).testTag("timeline-row:$first"),
                ) {
                    repeat(navigation.columns) { column ->
                        val ordinal = first + column
                        val inDay = ordinal < navigation.ordinal(day) + navigation.count(day)
                        val item = if (inDay) mediaAt(ordinal) else null
                        Box(Modifier.weight(1f)) {
                            if (item != null) {
                                key(item.media.key) {
                                    TimelineTile(item, itemCount, preview, navigation.tileEdgePx.toInt(),
                                        renderIdentityMarkers)
                                }
                            } else if (inDay) {
                                Box(Modifier.fillMaxSize().aspectRatio(1f)
                                    .clip(MaterialTheme.shapes.small)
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

internal fun LazyListState.timelineFraction(navigation: TimelineNavigation): Float {
    val first = layoutInfo.visibleItemsInfo.firstOrNull() ?: return 0f
    if (first.index !in 0 until navigation.lineCount) return 0f
    return navigation.fractionAtLine(first.index, -first.offset)
}
