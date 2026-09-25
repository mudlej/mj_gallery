package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.MediaKey
import java.util.Locale

internal sealed interface MediaGridSlot {
    val key: String

    data class LeadingCells(val count: Int, override val key: String) : MediaGridSlot

    data class Header(
        val epochDay: Long,
        override val key: String,
    ) : MediaGridSlot

    data class Media(
        val pageIndex: Int,
        val fallback: TimelinePageItem,
        override val key: String = timelineTileSaveableKey(fallback.media.key),
    ) : MediaGridSlot
}

@Composable
internal fun SharedMediaGrid(
    slots: List<MediaGridSlot>,
    columns: Int,
    state: LazyGridState,
    itemCount: Int,
    settledTileEdgePx: Int,
    preview: TimelinePreview,
    locale: Locale,
    contentPadding: PaddingValues,
    mediaAt: (MediaGridSlot.Media) -> TimelinePageItem,
    itemModifier: (Int, MediaGridSlot) -> Modifier,
    appendFailed: Boolean,
    onRetryAppend: () -> Unit,
    modifier: Modifier = Modifier,
    renderIdentityMarkers: Boolean = false,
    testTag: String = "media-grid",
    returnedKey: MediaKey? = null,
) {
    LazyVerticalGrid(
        columns = GridCells.Fixed(columns),
        state = state,
        modifier = modifier.testTag(testTag),
        contentPadding = contentPadding,
        horizontalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
        verticalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
    ) {
        items(
            count = slots.size,
            key = { slots[it].key },
            span = { index ->
                when (val slot = slots[index]) {
                    is MediaGridSlot.Header -> GridItemSpan(maxLineSpan)
                    is MediaGridSlot.LeadingCells -> GridItemSpan(slot.count.coerceAtMost(maxLineSpan))
                    is MediaGridSlot.Media -> GridItemSpan(1)
                }
            },
        ) { index ->
            val slot = slots[index]
            val placement = itemModifier(index, slot)
            when (slot) {
                is MediaGridSlot.LeadingCells -> Box(placement)
                is MediaGridSlot.Header -> TimelineDayHeader(slot.epochDay, locale, placement)
                is MediaGridSlot.Media -> TimelineTile(
                    mediaAt(slot),
                    itemCount,
                    preview,
                    settledTileEdgePx,
                    renderIdentityMarkers,
                    placement,
                    glowing = slot.fallback.media.key == returnedKey,
                )
            }
        }
        if (appendFailed) {
            item(key = "append-error", span = { GridItemSpan(maxLineSpan) }) {
                Button(
                    onClick = onRetryAppend,
                    modifier = Modifier.fillMaxWidth().heightIn(min = MjSizes.minimumTouchTarget),
                ) {
                    Text(stringResource(R.string.browse_timeline_retry_more))
                }
            }
        }
    }
}
