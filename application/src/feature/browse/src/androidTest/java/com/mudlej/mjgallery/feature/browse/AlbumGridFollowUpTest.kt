package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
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
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.util.concurrent.CopyOnWriteArrayList
import java.time.ZoneId
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumGridFollowUpTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun collidingCardAndDetailKeepSimpleVisibleNameAndExactAccessibleContext() {
        val internal = AlbumId("external_primary", "DCIM/Camera/")
        val external = AlbumId("card-a", "Pictures/Camera/")
        val identity = AlbumCatalogIdentity(1, 2)
        val values = listOf(internal, external).mapIndexed { index, album -> catalog(identity, album, index) }
        val showDetail = mutableStateOf(false)
        compose.setContent {
            MjGalleryTheme {
                if (showDetail.value) {
                    val detailIdentity = AlbumContentIdentity(4, 2, internal, ZoneId.systemDefault().id)
                    val media = pageItem(1, detailIdentity)
                    val detailItems = remember {
                        flowOf(PagingData.from(listOf(AlbumMediaPagingItem(detailIdentity, media))))
                    }.collectAsLazyPagingItems()
                    AlbumDetailScreen(
                        album = internal,
                        state = AlbumDetailScreenState.Content(
                            internal, FULL, 1, detailIdentity,
                            AlbumMediaAnchor(media.position, 0, 0, detailIdentity),
                            AlbumDetailPlacement.START_GROUP_HEADER, false,
                        ),
                        items = detailItems,
                        pagingIdentity = detailIdentity,
                        preview = EMPTY_PREVIEW,
                        onBack = {},
                        onRequestAccess = {},
                        onRetry = {},
                        onAnchorChanged = {},
                    )
                } else {
                    val items = remember { flowOf(PagingData.from(values)) }.collectAsLazyPagingItems()
                    AlbumsScreen(
                        AlbumsScreenState.Content(
                            FULL, 2, identity, AlbumLandingAnchor(internal, 0, 0, identity), false,
                        ),
                        items, identity, EMPTY_PREVIEW, { showDetail.value = true }, {}, {}, {}, {}, emptyList(),
                    )
                }
            }
        }

        compose.onNodeWithTag("albums-grid-columns").assertDoesNotExist()
        compose.onNodeWithText("Internal/Camera").assertDoesNotExist()
        compose.onAllNodesWithText("Camera").assertCountEquals(2)
        compose.onNodeWithContentDescription("DCIM/Camera - external_primary", substring = true)
            .assertIsDisplayed().performClick()
        compose.onNodeWithText("Camera").assertIsDisplayed()
        compose.onNodeWithContentDescription("DCIM/Camera - external_primary", substring = true)
            .assertIsDisplayed()
        compose.onNodeWithTag("album-content-grid-columns").assertDoesNotExist()
        compose.onNodeWithText("DCIM/Camera - external_primary").assertDoesNotExist()
    }

    @Test
    fun pinchPersistsDiscreteStepAndKeepsCentroidAlbumAtItsVerticalOffset() {
        val identity = AlbumCatalogIdentity(3, 4)
        val albums = List(40) { AlbumId("external_primary", "Pictures/Album$it/") }
        val values = albums.mapIndexed { index, album -> catalog(identity, album, index) }
        val target = albums[18]
        val persisted = CopyOnWriteArrayList<TimelineGridColumnChoice>()
        compose.setContent {
            val items = remember { flowOf(PagingData.from(values)) }.collectAsLazyPagingItems()
            MjGalleryTheme {
                Box(Modifier.width(360.dp).height(640.dp)) {
                    AlbumsScreen(
                        AlbumsScreenState.Content(
                            FULL, albums.size, identity,
                            AlbumLandingAnchor(target, 18, 80, identity), false,
                        ),
                        items, identity, EMPTY_PREVIEW, {}, {}, {}, {}, {}, emptyList(),
                        TimelineGridConfiguration(TimelineGridProfile.COMPACT, TimelineGridColumnChoice.THREE),
                        { _, choice -> persisted += choice; TimelineGridPreferenceWriteResult.SAVED },
                    )
                }
            }
        }
        compose.onNodeWithText("Album18").assertIsDisplayed()
        val before = compose.onNodeWithText("Album18").fetchSemanticsNode().boundsInRoot
        val grid = compose.onNodeWithTag("albums-grid").fetchSemanticsNode().boundsInRoot
        val center = before.center - grid.topLeft

        compose.onNodeWithTag("albums-grid").performTouchInput {
            pinch(
                center - Offset(20f, 0f), center - Offset(60f, 0f),
                center + Offset(20f, 0f), center + Offset(60f, 0f),
            )
        }

        compose.waitUntil(5_000) { persisted.contains(TimelineGridColumnChoice.TWO) }
        val after = compose.onNodeWithText("Album18").fetchSemanticsNode().boundsInRoot
        assertTrue(kotlin.math.abs(after.top - before.top) <= 5f)
    }

    private fun catalog(identity: AlbumCatalogIdentity, album: AlbumId, ordinal: Int) =
        AlbumCatalogPagingItem(
            identity,
            AlbumCatalogItem(
                AlbumSummary(album, 1, 1_000L - ordinal, false, tile(ordinal + 1L)),
                ordinal,
                identity.presentationRevision,
            ),
        )

    private fun tile(id: Long) = MediaTile(
        requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        "$id.jpg", "image/jpeg", 10, 10, 0, 1_000, 1, 1, 1,
    )

    private fun pageItem(id: Long, identity: AlbumContentIdentity): TimelinePageItem {
        val tile = tile(id)
        return TimelinePageItem(
            tile,
            TimelinePosition(tile.timelineInstant, tile.dateAdded, tile.key),
            0,
            identity.presentationRevision,
            0,
            true,
        )
    }

    private companion object {
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val EMPTY_PREVIEW = TimelinePreview { _, _, _, _, _ -> }
    }
}
