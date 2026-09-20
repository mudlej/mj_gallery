package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import com.mudlej.mjgallery.design.*
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.library.*
import com.mudlej.mjgallery.preferences.CollectionLayout
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class BrowseTileContinuityTest {
    @get:Rule val compose = createComposeRule()
    private val full = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
    private val visibility = LibraryVisibility(1, mapOf("external_primary" to "v1"))
    private val key = MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!
    private val tile = MediaTile(key, "stable.jpg", "image/jpeg", 100, 100, 0, 1000, 1, 1, 1)
    private var mounts = 0
    private var disposals = 0
    private val preview = TimelinePreview { _, _, _, _, _ ->
        DisposableEffect(Unit) { mounts++; onDispose { disposals++ } }
    }

    @Test fun headerAndRegionRemeasurementNeverDisposeTheBody() {
        var height by mutableStateOf(40)
        var regions by mutableStateOf(emptyList<MjRootLayoutRegion>())
        compose.setContent {
            MjRegionAwareRootLayout(regions, false, header = { Box(Modifier.height(height.dp)) }) { _, _, _, modifier ->
                Box(modifier) { DisposableEffect(Unit) { mounts++; onDispose { disposals++ } } }
            }
        }
        compose.runOnIdle { regions = listOf(MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 300f, 600f), 80f)) }
        compose.runOnIdle { height = 70 }
        compose.runOnIdle { regions = listOf(MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 320f, 620f), 90f)) }
        compose.runOnIdle { assertEquals(1, mounts); assertEquals(0, disposals) }
    }

    @Test fun catalogGenerationAndGridListKeepTheSameCoverOwner() {
        val album = AlbumId("external_primary", "Pictures/Stable/")
        var revision by mutableStateOf(1L)
        var layout by mutableStateOf(CollectionLayout.GRID)
        val pages: Flow<PagingData<AlbumCatalogPagingItem>> = flow { awaitCancellation() }
        compose.setContent {
            val identity = AlbumCatalogIdentity(revision, revision)
            val item = AlbumCatalogPagingItem(identity, AlbumCatalogItem(AlbumSummary(album, 1, 1000, false, tile), 0, revision))
            val content = AlbumsScreenState.Content(full, 1, identity, AlbumLandingAnchor(album, 0, 0, identity),
                false, initialItems = listOf(item), visibility = visibility)
            val paging = PagingCollection(identity, pages).collectAsPresentedPagingCollection()
            MjGalleryTheme { AlbumsScreen(content, paging.items, identity, preview, {}, {}, {}, {}, {}, emptyList(), layout) }
        }
        compose.runOnIdle { revision++ }
        compose.runOnIdle { assertEquals("catalog revision", 1, mounts); layout = CollectionLayout.LIST }
        compose.runOnIdle { assertEquals("list placement", 1, mounts); layout = CollectionLayout.GRID }
        compose.runOnIdle { assertEquals(1, mounts); assertEquals(0, disposals) }
    }

    @Test fun albumSeedSurvivesGenerationHandoffWithPagingBlocked() {
        val album = AlbumId("external_primary", "Pictures/Stable/")
        var revision by mutableStateOf(1L)
        val pages: Flow<PagingData<AlbumMediaPagingItem>> = flow { awaitCancellation() }
        compose.setContent {
            val identity = AlbumContentIdentity(revision, revision, album, "UTC")
            val item = TimelinePageItem(tile, TimelinePosition(1000, 1, key), 0, revision, 0, true)
            val content = AlbumDetailScreenState.Content(album, full, 1, identity, AlbumMediaAnchor(item.position, 0, 0, identity),
                AlbumDetailPlacement.START_GROUP_HEADER, false, visibility = visibility,
                initialItems = listOf(AlbumMediaPagingItem(identity, item)))
            val paging = PagingCollection(identity, pages).collectAsPresentedPagingCollection()
            MjGalleryTheme { AlbumDetailScreen(album, content, paging.items, identity, preview, {}, {}, {}, {}) }
        }
        compose.runOnIdle { assertEquals(1, mounts); revision++ }
        compose.runOnIdle { assertEquals(1, mounts); assertEquals(0, disposals) }
    }

    @Test fun folderGenerationKeepsVisibleMediaMounted() {
        val query = FolderQuery(FolderId("external_primary", "Pictures/"), "en", "UTC")
        var revision by mutableStateOf(1L)
        val pages: Flow<PagingData<FolderPagingItem>> = flow { awaitCancellation() }
        compose.setContent {
            val identity = FolderIdentity(revision, query, revision)
            val item = FolderPageItem(FolderEntry.Media(TimelinePageItem(tile, TimelinePosition(1000, 1, key), 0, revision, 0, true), 1), 0, revision)
            val content = FoldersState.Content(identity, full, visibility, 1, FolderViewport(item.target(), 0), listOf(FolderPagingItem(identity, item)))
            val paging = PagingCollection(identity, pages).collectAsPresentedPagingCollection()
            MjGalleryTheme { FoldersScreen(query.folder, content, paging.items, identity, preview, {}, {}, {}, {}, {}, { _, _ -> }, emptyList()) }
        }
        compose.runOnIdle { assertEquals(1, mounts); revision++ }
        compose.runOnIdle { assertEquals(1, mounts); assertEquals(0, disposals) }
    }
}
