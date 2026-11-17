package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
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
