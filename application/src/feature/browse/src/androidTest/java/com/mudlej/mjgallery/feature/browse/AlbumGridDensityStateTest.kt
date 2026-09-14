package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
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
import kotlinx.coroutines.CompletableDeferred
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
    fun pinchAnchorIsConsumedBeforeLaterScrollAndToolbarColumnChange() {
        val identity = AlbumCatalogIdentity(10, 10)
        val albums = albums()
        val choice = mutableStateOf(TimelineGridColumnChoice.THREE)
        setAlbumsContent(identity, albums, albums[18], choice) { _, selected ->
            choice.value = selected
            TimelineGridPreferenceWriteResult.SAVED
        }
        pinchAtText("Album18", "albums-grid")
        compose.waitUntil(5_000) { choice.value == TimelineGridColumnChoice.TWO }

        compose.onNodeWithTag("albums-grid").performScrollToNode(hasText("Album35"))
        compose.onNodeWithText("Album35").assertIsDisplayed()
        compose.runOnIdle { choice.value = TimelineGridColumnChoice.FOUR }

        compose.onNodeWithText("Album35").assertIsDisplayed()
        compose.onNodeWithText("Album18").assertDoesNotExist()
    }

    @Test
    fun delayedCompactWriteCannotLeakIntoExpandedSessionAndIsVisibleOnCompactReturn() {
        val identity = AlbumCatalogIdentity(11, 11)
        val albums = albums()
        val profile = mutableStateOf(TimelineGridProfile.COMPACT)
        val compact = mutableStateOf(TimelineGridColumnChoice.THREE)
        val expanded = TimelineGridColumnChoice.FIVE
        val writeStarted = CompletableDeferred<Unit>()
        val releaseWrite = CompletableDeferred<Unit>()
        val writtenProfiles = CopyOnWriteArrayList<TimelineGridProfile>()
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
                        gridConfiguration = TimelineGridConfiguration(
                            profile.value,
                            if (profile.value == TimelineGridProfile.COMPACT) compact.value else expanded,
                        ),
                        onGridColumnsChanged = { capturedProfile, selected ->
                            writtenProfiles += capturedProfile
                            writeStarted.complete(Unit)
                            releaseWrite.await()
                            compact.value = selected
                            TimelineGridPreferenceWriteResult.SAVED
                        },
                    )
                }
            }
        }
        pinchAtText("Album18", "albums-grid")
        compose.waitUntil(5_000) { writeStarted.isCompleted }

        compose.runOnIdle { profile.value = TimelineGridProfile.EXPANDED }
        scrollToAlbum("Album15")
        assertSameRow("Album15", "Album19")
        releaseWrite.complete(Unit)
        compose.waitUntil(5_000) { compact.value == TimelineGridColumnChoice.TWO }
        scrollToAlbum("Album15")
        assertSameRow("Album15", "Album19")
        assertEquals(listOf(TimelineGridProfile.COMPACT), writtenProfiles)

        compose.runOnIdle { profile.value = TimelineGridProfile.COMPACT }
        scrollToAlbum("Album16")
        assertDifferentRows("Album16", "Album18")
    }

    @Test
    fun pinchUsesTheNewSessionAfterContentGenerationChanges() {
        val generation = mutableStateOf(1L)
        compose.setContent {
            MjGalleryTheme {
                val density = rememberGridDensityLayout(
                    configuration = TimelineGridConfiguration(
                        TimelineGridProfile.COMPACT, TimelineGridColumnChoice.THREE,
                    ),
                    contentGeneration = generation.value,
                    availableWidthDp = 360f,
                    anchorAt = { GridDensityAnchor("item", 0, 0) },
                    gestureAllowed = { true },
                    onReflow = {},
                    onPersist = { _, _ -> TimelineGridPreferenceWriteResult.SAVED },
                )
                Box(Modifier.width(360.dp).height(500.dp).then(density.inputModifier).testTag("density-grid")) {
                    Text("Columns: ${density.columns}")
                }
            }
        }
        val grid = compose.onNodeWithTag("density-grid")
        pinchAtBounds(grid.fetchSemanticsNode().boundsInRoot, "density-grid")
        compose.onNodeWithText("Columns: 2").assertIsDisplayed()

        compose.runOnIdle { generation.value++ }
        compose.onNodeWithText("Columns: 3").assertIsDisplayed()

        pinchAtBounds(grid.fetchSemanticsNode().boundsInRoot, "density-grid")
        compose.onNodeWithText("Columns: 2").assertIsDisplayed()
    }

    @Test
    fun albumContentPinchPersistsStepAndKeepsCentroidMediaOffset() {
        val album = AlbumId("external_primary", "Pictures/Trips/")
        val identity = AlbumContentIdentity(12, 12, album, "UTC")
        val media = List(40) { pageItem(it, identity) }
        val choice = mutableStateOf(TimelineGridColumnChoice.THREE)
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
                            AlbumDetailPlacement.RESTORED_MEDIA, false, listOf(album),
                        ),
                        items = items,
                        pagingIdentity = identity,
                        preview = EMPTY_PREVIEW,
                        onBack = {},
                        onRequestAccess = {},
                        onRetry = {},
                        onAnchorChanged = {},
                        gridConfiguration = TimelineGridConfiguration(TimelineGridProfile.COMPACT, choice.value),
                        onGridColumnsChanged = { _, selected ->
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

        compose.waitUntil(5_000) { choice.value == TimelineGridColumnChoice.TWO }
        val after = compose.onNodeWithContentDescription("19.jpg", substring = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue(kotlin.math.abs(after.top - before.top) <= 5f)
    }

    private fun setAlbumsContent(
        identity: AlbumCatalogIdentity,
        albums: List<AlbumId>,
        target: AlbumId,
        choice: androidx.compose.runtime.MutableState<TimelineGridColumnChoice>,
        write: suspend (TimelineGridProfile, TimelineGridColumnChoice) -> TimelineGridPreferenceWriteResult,
    ) {
        compose.setContent {
            val items = remember { flowOf(PagingData.from(catalog(identity, albums))) }
                .collectAsLazyPagingItems()
            MjGalleryTheme {
                Box(Modifier.width(360.dp).height(640.dp)) {
                    AlbumsScreen(
                        content(identity, albums, target), items, identity, EMPTY_PREVIEW,
                        {}, {}, {}, {}, {}, emptyList(),
                        TimelineGridConfiguration(TimelineGridProfile.COMPACT, choice.value), write,
                    )
                }
            }
        }
    }

    private fun pinchAtText(text: String, gridTag: String) {
        val bounds = compose.onNodeWithText(text).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        pinchAtBounds(bounds, gridTag)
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

    private fun assertSameRow(first: String, second: String) {
        val firstTop = compose.onNodeWithText(first).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        val secondTop = compose.onNodeWithText(second).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        assertTrue(kotlin.math.abs(firstTop - secondTop) <= 1f)
    }

    private fun assertDifferentRows(first: String, second: String) {
        val firstTop = compose.onNodeWithText(first).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        val secondTop = compose.onNodeWithText(second).assertIsDisplayed().fetchSemanticsNode().boundsInRoot.top
        assertTrue(kotlin.math.abs(firstTop - secondTop) > 1f)
    }

    private fun scrollToAlbum(name: String) {
        compose.onNodeWithTag("albums-grid").performScrollToNode(hasText(name))
        compose.onNodeWithText(name).assertIsDisplayed()
    }

    private fun albums() = List(40) { AlbumId("external_primary", "Pictures/Album$it/") }

    private fun content(identity: AlbumCatalogIdentity, albums: List<AlbumId>, target: AlbumId) =
        AlbumsScreenState.Content(
            FULL, albums.size, identity,
            AlbumLandingAnchor(target, albums.indexOf(target), 80, identity), false, albums,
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
