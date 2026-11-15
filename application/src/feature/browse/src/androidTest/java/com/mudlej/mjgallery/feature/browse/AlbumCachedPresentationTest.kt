package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.right
import arrow.core.Either
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.AlbumCatalogGeneration
import com.mudlej.mjgallery.library.AlbumCatalogItem
import com.mudlej.mjgallery.library.AlbumCatalogTarget
import com.mudlej.mjgallery.library.AlbumContentTarget
import com.mudlej.mjgallery.library.AlbumReader
import com.mudlej.mjgallery.library.AlbumReaderFailure
import com.mudlej.mjgallery.library.AlbumSummary
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.LibraryVisibility
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumCachedPresentationTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun firstCachedCardsRenderAndOpenBeforePagingStartsWithoutAnEmptyHandoff() {
        val release = CompletableDeferred<Unit>()
        val item = item(1)
        val identity = AlbumCatalogIdentity(1, 1)
        val values = listOf(AlbumCatalogPagingItem(identity, item))
        val content = AlbumsScreenState.Content(FULL, 1, identity,
            AlbumLandingAnchor(item.summary.id, 0, 0, identity), false, initialItems = values)
        val pages = flow { release.await(); emit(PagingData.from(values)) }
        val loaded = AtomicInteger()
        val opened = mutableListOf<AlbumId>()
        compose.setContent {
            val items = pages.collectAsLazyPagingItems()
            val itemCount = items.itemCount
            SideEffect { loaded.set(itemCount) }
            MjGalleryTheme {
                AlbumsScreen(content, items, identity, EMPTY_PREVIEW, opened::add, {}, {}, {}, {}, emptyList())
            }
        }
        compose.onNodeWithText("Trips").assertIsDisplayed().performClick()
        compose.onNodeWithText("Loading library").assertDoesNotExist()
        val before = compose.onNodeWithTag("albums-grid").fetchSemanticsNode().boundsInRoot
        compose.runOnIdle {
            assertEquals(0, loaded.get())
            assertEquals(listOf(item.summary.id), opened)
            release.complete(Unit)
        }
        compose.waitUntil(5_000) { loaded.get() == 1 }
        compose.onNodeWithText("Trips").assertIsDisplayed()
        assertEquals(before, compose.onNodeWithTag("albums-grid").fetchSemanticsNode().boundsInRoot)
    }

    @Test
    fun routeReturnReusesPagingAndOrdinaryRefreshKeepsCardsWhileReaderIsBlocked() {
        val visibility = LibraryVisibility(1, mapOf("external_primary" to "v1"))
        val library = MutableStateFlow<LibraryState>(LibraryState.Ready(FULL, 1, 1, visibility = visibility))
        val release = CompletableDeferred<Unit>()
        val opens = AtomicInteger()
        val pageStarts = AtomicInteger()
        val reader = object : AlbumReader {
            override suspend fun openCatalog(target: AlbumCatalogTarget?): Either<AlbumReaderFailure, AlbumCatalogGeneration> {
                val revision = (library.value as LibraryState.Ready).presentationRevision
                opens.incrementAndGet()
                if (revision == 2L) release.await()
                val item = item(revision)
                return AlbumCatalogGeneration(revision, 1, item, flow {
                    pageStarts.incrementAndGet()
                    emit(PagingData.from(listOf(item)))
                    awaitCancellation()
                }, initialItems = listOf(item)).right()
            }
            override suspend fun openAlbum(album: AlbumId, timeZoneId: String, target: AlbumContentTarget,
                direction: com.mudlej.mjgallery.domain.media.TimelineDirection, field: com.mudlej.mjgallery.domain.media.MediaSortField) =
                error("Catalog test does not open album media")
            override suspend fun catalogAlbumIds(revision: Long) = listOf(item(revision).summary.id).right()
            override suspend fun albumDays(album: AlbumId, timeZoneId: String, field: com.mudlej.mjgallery.domain.media.MediaSortField) =
                error("Catalog test does not prepare album media navigation")
        }
        val store = ViewModelStore()
        lateinit var model: AlbumsViewModel
        compose.runOnUiThread {
            model = AlbumsViewModel(library, reader, SavedStateHandle())
            store.put("catalog", model)
        }
        var shown by mutableStateOf(true)
        try {
            compose.setContent {
                if (shown) {
                    val presentation by model.presentation.collectAsState()
                    val identity = (presentation.state as? AlbumsScreenState.Content)?.identity
                    val paging = PagingCollection(identity, presentation.pages).collectAsPresentedPagingCollection()
                    MjGalleryTheme {
                        AlbumsScreen(presentation.state, paging.items, paging.identity, EMPTY_PREVIEW,
                            {}, {}, {}, {}, model::updateAnchor, emptyList())
                    }
                }
            }
            compose.onNodeWithText("Trips").assertIsDisplayed()
            compose.waitUntil(5_000) { pageStarts.get() == 1 }
            compose.runOnIdle { shown = false }
            compose.runOnIdle { shown = true }
            compose.onNodeWithText("Trips").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(1, opens.get())
                assertEquals(1, pageStarts.get())
                library.value = LibraryState.Ready(FULL, 1, 2, visibility = visibility)
            }
            compose.waitUntil(5_000) { opens.get() == 2 }
            compose.onNodeWithText("Trips").assertIsDisplayed()
            compose.onNodeWithText("Loading library").assertDoesNotExist()
            compose.runOnIdle { release.complete(Unit) }
            compose.waitUntil(5_000) {
                (model.presentation.value.state as? AlbumsScreenState.Content)?.identity?.presentationRevision == 2L
            }
            compose.onNodeWithText("Trips").assertIsDisplayed()
            compose.runOnIdle { assertFalse((model.presentation.value.state as AlbumsScreenState.Content).catalogOutdated) }
        } finally {
            release.complete(Unit)
            compose.runOnUiThread { store.clear() }
        }
    }

    private fun item(revision: Long): AlbumCatalogItem {
        val album = AlbumId("external_primary", "Pictures/Trips/")
        val key = requireNotNull(MediaKey.create(album.volumeName, MediaKind.IMAGE, 1).getOrNull())
        return AlbumCatalogItem(AlbumSummary(album, 1, 1_000, false,
            MediaTile(key, "photo.jpg", "image/jpeg", 100, 100, 0, 1_000, 1, 1, 1)), 0, revision)
    }

    private companion object {
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val EMPTY_PREVIEW = TimelinePreview { _, _, _, _, _ -> }
    }
}
