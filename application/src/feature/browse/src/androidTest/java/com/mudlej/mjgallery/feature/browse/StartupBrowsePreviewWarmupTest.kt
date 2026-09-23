package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.paging.PagingData
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.library.AlbumCatalogGeneration
import com.mudlej.mjgallery.library.AlbumCatalogItem
import com.mudlej.mjgallery.library.AlbumContentGeneration
import com.mudlej.mjgallery.library.AlbumContentTarget
import com.mudlej.mjgallery.library.AlbumReader
import com.mudlej.mjgallery.library.AlbumReaderFailure
import com.mudlej.mjgallery.library.AlbumSummary
import com.mudlej.mjgallery.library.FolderEntry
import com.mudlej.mjgallery.library.FolderGeneration
import com.mudlej.mjgallery.library.FolderQuery
import com.mudlej.mjgallery.library.FolderReader
import com.mudlej.mjgallery.library.FolderReaderFailure
import com.mudlej.mjgallery.library.FolderPageItem
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.PreviewViewportDemand
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupBrowsePreviewWarmupTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun readyLibraryWarmsUnvisitedAlbumAndFolderCoversThenStopsOnNestedRoute() {
        val state = mutableStateOf<LibraryState>(LibraryState.Ready(
            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), 3, 7,
            visibility = LibraryVisibility(1, mapOf("external_primary" to "v1"))))
        val atRoot = mutableStateOf(true)
        val album = AlbumId("external_primary", "Pictures/Trips/")
        val catalog = AlbumCatalogItem(AlbumSummary(album, 1, 1_000, false, media(1)), 0, 7)
        val child = FolderPageItem(FolderEntry.Directory(FolderId("external_primary", "Pictures/"), 1, media(2)), 0, 7)
        val requests = CopyOnWriteArrayList<PreviewViewportDemand>()
        val albums = object : AlbumReader {
            override suspend fun openCatalog(target: com.mudlej.mjgallery.library.AlbumCatalogTarget?) =
                AlbumCatalogGeneration(7, 1, catalog, flowOf(PagingData.empty()), listOf(catalog)).right()
            override suspend fun openAlbum(album: AlbumId, timeZoneId: String, target: AlbumContentTarget):
                arrow.core.Either<AlbumReaderFailure, AlbumContentGeneration> = error("Not used")
        }
        val folders = object : FolderReader {
            override suspend fun open(query: FolderQuery, target: com.mudlej.mjgallery.library.FolderTarget?):
                arrow.core.Either<FolderReaderFailure, FolderGeneration> =
                FolderGeneration(query, 7, 1, child, listOf(child), flowOf(PagingData.empty())).right()
        }
        compose.setContent {
            StartupBrowsePreviewWarmup(state.value, RootDestination.TIMELINE, atRoot.value, albums, folders,
                PreviewPrefetchLifecycle { demand, eligible -> if (eligible && demand != null) requests += demand })
        }
        compose.waitUntil(5_000) { requests.any { it.queryToken == "startup-albums" } &&
            requests.any { it.queryToken.startsWith("startup-folders:") } }
        assertTrue(requests.all { it.candidates.all { source -> source.actualEdgePx == 128 } })

        compose.runOnIdle { atRoot.value = false }
        compose.waitForIdle()
        val count = requests.size
        compose.runOnIdle { state.value = LibraryState.Ready(
            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), 3, 8,
            visibility = LibraryVisibility(1, mapOf("external_primary" to "v1"))) }
        compose.waitForIdle()
        assertEquals(count, requests.size)
    }

    private fun media(id: Long) = MediaTile(
        requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        "$id.jpg", "image/jpeg", 100, 100, 0, 1_000, 1, 1, 100,
    )
}
