package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.remember
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumAppendFailureTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun appendFailureKeepsVerifiedMediaAndOffersBoundedPagingRetry() {
        val album = AlbumId("external_primary", "Pictures/Trips/")
        val identity = AlbumContentIdentity(1, 1, album, "UTC")
        val item = pageItem(identity)
        val source = AppendFailureSource(item)
        val pages = Pager(
            PagingConfig(pageSize = 1, initialLoadSize = 1, prefetchDistance = 1),
        ) { source }.flow
        compose.setContent {
            val items = remember { pages }.collectAsLazyPagingItems()
            MjGalleryTheme {
                AlbumDetailScreen(
                    album,
                    AlbumDetailScreenState.Content(
                        album,
                        MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                        2,
                        identity,
                        AlbumMediaAnchor(item.item.position, 0, 0, identity),
                        AlbumDetailPlacement.START_GROUP_HEADER,
                        false,
                    ),
                    items,
                    identity,
                    TimelinePreview { _, _, _, _, _ -> },
                    {},
                    {},
                    {},
                    {},
                )
            }
        }

        compose.onNodeWithContentDescription("one.jpg", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Retry loading more").assertIsDisplayed()
        val loads = source.appendLoads.get()
        compose.onNodeWithText("Retry loading more").performClick()
        compose.waitUntil(5_000) { source.appendLoads.get() > loads }
        assertTrue(source.appendLoads.get() >= 2)
    }

    private class AppendFailureSource(
        private val item: AlbumMediaPagingItem,
    ) : PagingSource<Int, AlbumMediaPagingItem>() {
        val appendLoads = AtomicInteger()

        override suspend fun load(
            params: LoadParams<Int>,
        ): LoadResult<Int, AlbumMediaPagingItem> = when (params) {
            is LoadParams.Refresh -> LoadResult.Page(listOf(item), null, 1)
            is LoadParams.Append -> {
                appendLoads.incrementAndGet()
                LoadResult.Error(IllegalStateException("controlled append"))
            }
            is LoadParams.Prepend -> LoadResult.Page(emptyList(), null, null)
        }

        override fun getRefreshKey(state: PagingState<Int, AlbumMediaPagingItem>): Int? = null
    }

    private companion object {
        fun pageItem(identity: AlbumContentIdentity): AlbumMediaPagingItem {
            val key = requireNotNull(
                MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull(),
            )
            val tile = MediaTile(
                key,
                "one.jpg",
                "image/jpeg",
                10,
                10,
                0,
                1_000,
                1,
                1,
                1,
            )
            return AlbumMediaPagingItem(
                identity,
                TimelinePageItem(
                    tile,
                    TimelinePosition(1_000, 1, key),
                    0,
                    1,
                    0,
                    true,
                ),
            )
        }
    }
}
