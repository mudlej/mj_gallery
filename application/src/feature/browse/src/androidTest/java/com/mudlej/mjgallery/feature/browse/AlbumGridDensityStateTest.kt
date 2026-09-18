package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.AlbumCatalogItem
import com.mudlej.mjgallery.library.AlbumSummary
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.MediaGridDensity
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumGridDensityStateTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun albumCatalogOwnsGridListChoiceAndKeepsItsStableAnchor() {
        val identity = AlbumCatalogIdentity(10, 10)
        val albums = albums()
        val layout = mutableStateOf(CollectionLayout.GRID)
        val density = mutableStateOf(MediaGridDensity.AUTOMATIC)
        compose.setContent {
            val items = remember { flowOf(PagingData.from(catalog(identity, albums))) }
                .collectAsLazyPagingItems()
            MjGalleryTheme {
                Box(Modifier.width(360.dp).height(640.dp)) {
                    AlbumsScreen(
                        state = content(identity, albums, albums[18]),
                        items = items,
                        pagingIdentity = identity,
                        preview = EMPTY_PREVIEW,
                        onOpenAlbum = {},
                        onOpenSettings = {},
                        onRequestAccess = {},
                        onRetry = {},
                        onAnchorChanged = {},
                        layoutRegions = emptyList(),
                        layout = layout.value,
                        onLayoutChanged = { layout.value = CollectionLayout.LIST },
                        gridConfiguration = MediaGridConfiguration(density.value),
                        onGridDensityChanged = {
                            density.value = it
                            TimelineGridPreferenceWriteResult.SAVED
                        },
                    )
                }
            }
        }
        compose.onNodeWithText("Album18").assertIsDisplayed()

        val before = compose.onNodeWithContentDescription("Album18,", substring = true)
            .fetchSemanticsNode().boundsInRoot
        val grid = compose.onNodeWithTag("albums-grid").fetchSemanticsNode().boundsInRoot
        val center = before.center - grid.topLeft
        compose.onNodeWithTag("albums-grid").performTouchInput {
            pinch(center - Offset(60f, 0f), center - Offset(40f, 0f),
                center + Offset(60f, 0f), center + Offset(40f, 0f))
        }
        val after = compose.onNodeWithContentDescription("Album18,", substring = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue("Pinching Albums must increase the column count", after.width < before.width)
        compose.runOnIdle { assertTrue(requireNotNull(density.value.columns) > 2) }
        pinchAtBounds(after, "albums-grid")
        compose.waitUntil(5_000) { density.value == MediaGridDensity.TWO }

        val showList = InstrumentationRegistry.getInstrumentation().targetContext
            .getString(R.string.browse_show_list)
        compose.onNodeWithContentDescription(showList).performClick()

        compose.onNodeWithTag("albums-grid").assertIsDisplayed()
        compose.onNodeWithContentDescription("Album18,", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Pictures/Album18/", useUnmergedTree = true).assertIsDisplayed()
        compose.onNodeWithText("Pictures/Album18 - external_primary").assertDoesNotExist()
    }

    @Test
    fun albumContentPinchPersistsOneDensityAndKeepsCentroidMediaOffset() {
        val album = AlbumId("external_primary", "Pictures/Trips/")
        val identity = AlbumContentIdentity(12, 12, album, "UTC")
        val media = List(40) { pageItem(it, identity) }
        val choice = mutableStateOf(MediaGridDensity.THREE)
        compose.setContent {
            val items = remember {
                flowOf(PagingData.from(media.map { AlbumMediaPagingItem(identity, it) }))
            }.collectAsLazyPagingItems()
            MjGalleryTheme {
                Box(Modifier.width(360.dp).height(640.dp)) {
                    AlbumDetailScreen(
                        album = album,
                        state = AlbumDetailScreenState.Content(
                            album, FULL, media.size, identity,
                            AlbumMediaAnchor(media[18].position, 18, 80, identity),
                            AlbumDetailPlacement.RESTORED_MEDIA, false,
                        ),
                        items = items,
                        pagingIdentity = identity,
                        preview = EMPTY_PREVIEW,
                        onBack = {},
                        onRequestAccess = {},
                        onRetry = {},
                        onAnchorChanged = {},
                        gridConfiguration = MediaGridConfiguration(choice.value),
                        onGridDensityChanged = { selected ->
                            choice.value = selected
                            TimelineGridPreferenceWriteResult.SAVED
                        },
                    )
                }
            }
        }
        val target = compose.onNodeWithContentDescription("19.jpg", substring = true).assertIsDisplayed()
        val before = target.fetchSemanticsNode().boundsInRoot
        pinchAtBounds(before, "album-media-grid")

        compose.waitUntil(5_000) { choice.value == MediaGridDensity.TWO }
        val after = compose.onNodeWithContentDescription("19.jpg", substring = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue(kotlin.math.abs(after.top - before.top) <= 5f)
    }

    @Test
    fun mediaDensityIsOneChoiceWhileCollectionGridAdaptsToWindowWidth() {
        assertEquals(4, resolveMediaGridColumnCount(360f, MediaGridConfiguration(MediaGridDensity.FOUR)))
        assertEquals(4, resolveMediaGridColumnCount(900f, MediaGridConfiguration(MediaGridDensity.FOUR)))
        assertEquals(2, resolveCollectionGridColumnCount(360f))
        assertTrue(resolveCollectionGridColumnCount(900f) > 2)
    }

    private fun pinchAtBounds(bounds: androidx.compose.ui.geometry.Rect, gridTag: String) {
        val grid = compose.onNodeWithTag(gridTag).fetchSemanticsNode().boundsInRoot
        val center = bounds.center - grid.topLeft
        compose.onNodeWithTag(gridTag).performTouchInput {
            pinch(
                center - Offset(20f, 0f), center - Offset(60f, 0f),
                center + Offset(20f, 0f), center + Offset(60f, 0f),
            )
        }
    }

    private fun albums() = List(40) { AlbumId("external_primary", "Pictures/Album$it/") }

    private fun content(identity: AlbumCatalogIdentity, albums: List<AlbumId>, target: AlbumId) =
        AlbumsScreenState.Content(
            FULL, albums.size, identity,
            AlbumLandingAnchor(target, albums.indexOf(target), 80, identity), false,
        )

    private fun catalog(identity: AlbumCatalogIdentity, albums: List<AlbumId>) =
        albums.mapIndexed { ordinal, album ->
            AlbumCatalogPagingItem(
                identity,
                AlbumCatalogItem(
                    AlbumSummary(album, 1, 10_000L - ordinal, false, tile(ordinal + 1L)),
                    ordinal,
                    identity.presentationRevision,
                ),
            )
        }

    private fun pageItem(index: Int, identity: AlbumContentIdentity): TimelinePageItem {
        val tile = tile(index + 1L)
        return TimelinePageItem(
            tile, TimelinePosition(tile.timelineInstant, tile.dateAdded, tile.key), index,
            identity.presentationRevision, 0, index == 0,
        )
    }

    private fun tile(id: Long) = MediaTile(
        requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        "$id.jpg", "image/jpeg", 10, 10, 0, 10_000L - id, 100L - id, 1, 1,
    )

    private companion object {
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val EMPTY_PREVIEW = TimelinePreview { _, _, _, _, _ -> }
    }
}
