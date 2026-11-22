package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.mudlej.mjgallery.domain.media.MediaKey
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

class TimelineVisibleMedia internal constructor() {
    private var source by mutableStateOf<(() -> Set<MediaKey>?)?>(null)

    internal fun attach(visible: () -> Set<MediaKey>?) { source = visible }
    internal fun detach(visible: () -> Set<MediaKey>?) { if (source === visible) source = null }
    internal fun current(): Set<MediaKey>? = source?.invoke()
    internal suspend fun awaitLaidOut(): Set<MediaKey> = snapshotFlow { current() }.filterNotNull().first()
}

internal fun LazyListState.visibleMediaKeys(navigation: TimelineNavigation, layout: TimelineLocalLayout): Set<MediaKey>? {
    if (!layout.generationMatches) return null
    val info = layoutInfo
    val keys = HashSet<MediaKey>()
    for (row in info.visibleItemsInfo) {
        if (row.index >= navigation.lineCount || navigation.isHeader(row.index)) continue
        val shown = minOf(row.offset + row.size, info.viewportEndOffset) - maxOf(row.offset, info.viewportStartOffset)
        if (shown * 2 < row.size) continue
        val first = navigation.ordinalAtLine(row.index)
        for (ordinal in first until minOf(first + navigation.columns, navigation.ordinal(navigation.dayAtLine(row.index) + 1))) {
            layout.mediaSlot(ordinal)?.let(layout::mediaAtSlot)?.let { keys += it.media.key }
        }
    }
    return keys.takeIf { it.isNotEmpty() }
}
