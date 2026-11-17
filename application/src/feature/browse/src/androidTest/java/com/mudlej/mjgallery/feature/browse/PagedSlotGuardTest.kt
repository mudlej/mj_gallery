package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PagedSlotGuardTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun slotsBuiltBeforeAFrontPageDropKeepTheirOwnEntries() {
        val pager = Pager(PagingConfig(pageSize = 60, prefetchDistance = 60, enablePlaceholders = false,
            initialLoadSize = 60, maxSize = 300)) { CountedSource(330) }
        val presented = AtomicReference<LazyPagingItems<Int>>()
        compose.setContent {
            val items = pager.flow.collectAsLazyPagingItems()
            SideEffect { presented.set(items) }
        }
        fun items() = presented.get()
        fun loadThrough(count: Int) {
            while (items().itemCount < count) {
                val before = items().itemCount
                compose.runOnIdle { items()[items().itemCount - 1] }
                compose.waitUntil(5_000) { items().itemCount != before }
            }
        }
        compose.waitUntil(5_000) { items()?.itemCount == 60 }
        loadThrough(300)
        val slots = compose.runOnIdle { items().itemSnapshotList.items.toList() }
        assertEquals((0 until 300).toList(), slots)

        compose.runOnIdle { items()[299] }
        compose.waitUntil(5_000) { items().itemSnapshotList.items.firstOrNull() == 60 }
        assertEquals(270, items().itemCount)

        compose.runOnIdle {
            listOf(0, 100, 269, 299).forEach { index ->
                assertEquals(slots[index], items().liveOr(index, slots[index]) { it == slots[index] })
            }
        }
    }

    private class CountedSource(private val total: Int) : PagingSource<Int, Int>() {
        override fun getRefreshKey(state: PagingState<Int, Int>): Int? = null

        override suspend fun load(params: LoadParams<Int>): LoadResult<Int, Int> {
            val start = params.key ?: 0
            val end = (start + params.loadSize).coerceAtMost(total)
            return LoadResult.Page((start until end).toList(), start.takeIf { it > 0 }?.let { (it - params.loadSize).coerceAtLeast(0) },
                end.takeIf { it < total })
        }
    }
}
