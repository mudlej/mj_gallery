package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.AlbumCatalogItem
import com.mudlej.mjgallery.library.AlbumSummary
import com.mudlej.mjgallery.media.LocalPreviewDemandActive
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.PreviewViewportDemand
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumEntryWarmupTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun onlyVisibleAlbumsFetchInitialPagesAndHiddenRootsStopRequestingThem() {
        val identity = AlbumCatalogIdentity(1, 7)
        val values = (0..20).map { index ->
            val album = AlbumId("external_primary", "Pictures/Album$index/")
            AlbumCatalogPagingItem(identity, AlbumCatalogItem(
                AlbumSummary(album, 60, 1_000, false, media(index.toLong() + 1)), index, 7))
        }
        val reads = CopyOnWriteArrayList<AlbumId>()
        val demands = CopyOnWriteArrayList<PreviewViewportDemand>()
        val active = mutableStateOf(true)
        val grid = java.util.concurrent.atomic.AtomicReference<androidx.compose.foundation.lazy.grid.LazyGridState>()
        compose.setContent {
            val state = rememberLazyGridState()
            grid.set(state)
            CompositionLocalProvider(LocalPreviewDemandActive provides active.value) {
                AlbumEntryWarmupEffect(state, values, identity, true,
                    PreviewPrefetchLifecycle { demand, eligible ->
                        if (eligible && demand != null) demands += demand
                    },
                    firstPage = { album, revision ->
                        assertEquals(7L, revision)
                        reads += album
                        List(60) { media((values.indexOfFirst { it.item.summary.id == album } + 1L) * 1_000 + it) }
                    })
                LazyVerticalGrid(GridCells.Fixed(2), Modifier.width(360.dp).height(300.dp), state) {
                    items(values, key = { it.item.summary.id.stableKey() }) { Box(Modifier.height(120.dp)) }
                }
            }
        }
        compose.waitUntil(5_000) { demands.isNotEmpty() && demands.size >= reads.size }
        assertTrue(reads.size in 2..8)
        assertTrue(demands.all { it.candidates.size == 60 && it.candidates.all { source -> source.actualEdgePx == 128 } })

        compose.runOnIdle { active.value = false }
        compose.waitForIdle()
        val prior = reads.size
        compose.runOnIdle { grid.get().requestScrollToItem(16) }
        compose.waitForIdle()
        assertEquals(prior, reads.size)
    }

    private fun media(id: Long): MediaTile = MediaTile(
        requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        "$id.jpg", "image/jpeg", 100, 100, 0, 1_000, 1, 1, 100,
    )
}
