package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import kotlinx.coroutines.flow.Flow

internal data class PagingCollection<Identity, Item : Any>(
    val identity: Identity,
    val pages: Flow<PagingData<Item>>,
)

internal data class PresentedPagingCollection<Identity, Item : Any>(
    val identity: Identity,
    val items: LazyPagingItems<Item>,
)

@Composable
internal fun <Identity, Item : Any> PagingCollection<Identity, Item>.collectAsPresentedPagingCollection():
    PresentedPagingCollection<Identity, Item> {
    val items = key(identity, pages) { pages.collectAsLazyPagingItems() }
    return remember(identity, items) { PresentedPagingCollection(identity, items) }
}

internal fun <T : Any> LazyPagingItems<T>.liveOr(index: Int, fallback: T?, sameEntry: (T) -> Boolean): T? =
    if (index !in 0 until itemCount) fallback else get(index)?.takeIf(sameEntry) ?: fallback

internal fun <T : Any> LazyPagingItems<T>.peekOr(index: Int, fallback: T?, sameEntry: (T) -> Boolean): T? =
    if (index !in 0 until itemCount) fallback else peek(index)?.takeIf(sameEntry) ?: fallback

@Composable
internal fun <T : Any> VisiblePagingHints(items: LazyPagingItems<T>, grid: LazyGridState, enabled: Boolean, pageIndex: (Int) -> Int?) {
    val currentPageIndex by rememberUpdatedState(pageIndex)
    LaunchedEffect(items, grid, enabled) {
        if (!enabled) return@LaunchedEffect
        snapshotFlow {
            val visible = grid.layoutInfo.visibleItemsInfo
            Triple(
                visible.firstNotNullOfOrNull { currentPageIndex(it.index) },
                visible.asReversed().firstNotNullOfOrNull { currentPageIndex(it.index) },
                items.itemSnapshotList,
            )
        }.collect { (first, last, presented) ->
            first?.takeIf { it < presented.size }?.let { items[it] }
            last?.takeIf { it < presented.size }?.let { items[it] }
        }
    }
}
