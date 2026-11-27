package com.mudlej.mjgallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TrashPosition
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.ViewerReader
import com.mudlej.mjgallery.library.ViewerWindow
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.StillZoomRenderer
import com.mudlej.mjgallery.media.VideoSessionEngine
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerMediaFailure
import com.mudlej.mjgallery.media.ViewerVideoState
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ViewerChromeTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val video = FakeVideo()
    private val item = MediaTile(MediaKey.create("external_primary", MediaKind.VIDEO, 7).getOrNull()!!,
        "clip.mp4", "video/mp4", 1920, 1080, 10_000, 1, 1, 3, 1024)
    private lateinit var model: ViewerViewModel

    @After fun close() { compose.runOnIdle { if (::model.isInitialized) model.close() } }

    @Test fun aGalleryItemKeepsShareDetailsAndTrashOnTheIslandAndTransfersInTheMenu() {
        show(MediaCollectionMembership.Timeline, playing = false)
        assertIsland("Share", "Details", "Move to Trash")
        compose.onAllNodes(labelled("Edit")).assertCountEquals(0)
        assertMenu(shown = listOf("Copy", "Move", "Hide"), absent = listOf("Share", "Move to Trash", "Edit"))
    }

    @Test fun anEditableItemShowsEditBetweenShareAndDetails() {
        show(MediaCollectionMembership.Timeline, playing = false, edit = true)
        assertIsland("Share", "Edit", "Details", "Move to Trash")
        val left = listOf("Share", "Edit", "Details").map { label ->
            compose.onNode(hasContentDescription(label) and hasAnyAncestor(hasTestTag("viewer-actions")))
                .fetchSemanticsNode().boundsInRoot.left
        }
        assertEquals(left.sorted(), left)
        compose.onNode(hasContentDescription("Edit") and hasAnyAncestor(hasTestTag("viewer-actions"))).performClick()
        compose.runOnIdle { assertEquals(listOf(item), edits) }
    }

    @Test fun aPlayingVideoMovesEditIntoTheMenu() {
        show(MediaCollectionMembership.Album(AlbumId("external_primary", "Movies/")), playing = true, edit = true)
        compose.onAllNodes(hasTestTag("viewer-actions")).assertCountEquals(0)
        assertMenu(shown = listOf("Share", "Edit", "Details", "Move to Trash"), absent = emptyList())
    }

    @Test fun aHiddenItemNeverOffersEdit() {
        show(MediaCollectionMembership.Hidden(), playing = false, edit = true)
        compose.onAllNodes(labelled("Edit")).assertCountEquals(0)
    }

    @Test fun aPlayingVideoMovesEveryActionIntoTheMenu() {
        show(MediaCollectionMembership.Album(AlbumId("external_primary", "Movies/")), playing = true)
        compose.onAllNodes(hasTestTag("viewer-actions")).assertCountEquals(0)
        assertMenu(shown = listOf("Share", "Details", "Move to Trash", "Copy", "Move", "Hide"), absent = emptyList())
    }

    @Test fun aHiddenItemOffersUnhideButNeverCopyMoveOrHide() {
        show(MediaCollectionMembership.Hidden(), playing = false)
        assertIsland("Share", "Details", "Unhide")
        compose.onAllNodes(hasContentDescription("More options")).assertCountEquals(0)
        listOf("Copy", "Move", "Hide", "Move to Trash").forEach { compose.onAllNodes(labelled(it)).assertCountEquals(0) }
    }

    @Test fun aPlayingVideoInAHiddenAlbumOffersOnlyShareAndDetails() {
        show(MediaCollectionMembership.Hidden(AlbumId("external_primary", "Pictures/Trips/")), playing = true)
        compose.onAllNodes(hasTestTag("viewer-actions")).assertCountEquals(0)
        assertMenu(shown = listOf("Share", "Details"), absent = listOf("Unhide", "Copy", "Move", "Hide"))
    }

    @Test fun aTrashedItemRestoresOrDeletesForever() {
        show(MediaCollectionMembership.Trash(), playing = false, edit = true)
        assertIsland("Restore", "Details", "Delete forever")
        compose.onAllNodes(hasContentDescription("More options")).assertCountEquals(0)
        listOf("Share", "Edit", "Copy", "Move", "Hide").forEach { compose.onAllNodes(labelled(it)).assertCountEquals(0) }
    }

    private val edits = mutableListOf<MediaTile>()

    private fun show(membership: MediaCollectionMembership, playing: Boolean, edit: Boolean = false) {
        val window = flowOf<Either<TimelineReaderFailure, ViewerWindow>>(ViewerWindow(emptyList(), item, emptyList(), 0, 1, 1).right())
        val reader = object : ViewerReader {
            override fun observe(collection: MediaCollection, anchor: TimelinePosition) = window
            override fun observeTrash(collection: MediaCollection, anchor: TrashPosition) = window
        }
        compose.runOnIdle {
            model = ViewerViewModel(SavedStateHandle(), reader, UnusedHiddenMedia, VideoSessionEngineFactory { video },
                AnimatedMediaEngineFactory { error("Video-only viewer") }, Previews, { it.toViewerBundle() })
            model.open(MediaViewingRequest(MediaCollection(membership), item))
            if (playing) video.state.value = ViewerVideoState(key = item.key, playing = true, playbackRequested = true)
        }
        compose.setContent {
            MaterialTheme {
                ViewerScreen(model, Previews, Previews, {}, {}, onDetails = {}, onTransfer = { _, _ -> },
                    onEdit = { edits += it }, editable = { edit })
            }
        }
        compose.waitUntil(5_000) { model.state.value.confirmed && model.video != null }
        compose.waitForIdle()
    }

    private fun labelled(label: String) = hasContentDescription(label) or hasText(label)

    private fun assertIsland(vararg labels: String) {
        labels.forEach { label ->
            compose.onNode(hasContentDescription(label) and hasAnyAncestor(hasTestTag("viewer-actions"))).assertIsDisplayed()
        }
    }

    private fun assertMenu(shown: List<String>, absent: List<String>) {
        compose.onNodeWithContentDescription("More options").performClick()
        shown.forEach { label -> compose.onNode(labelled(label) and !hasAnyAncestor(hasTestTag("viewer-actions"))).assertIsDisplayed() }
        absent.forEach { label -> compose.onAllNodes(labelled(label) and !hasAnyAncestor(hasTestTag("viewer-actions")))
            .assertCountEquals(0) }
    }

    private class FakeVideo : VideoSessionEngine {
        override val state = MutableStateFlow(ViewerVideoState())
        override fun select(source: MediaTile?) = Unit
        override fun setForeground(active: Boolean) = Unit
        override fun togglePlayback() = Unit
        override fun toggleMute() = Unit
        override fun seek(position: Long) = Unit
        override fun sample() = Unit
        override fun pause() = Unit
        override fun close() = Unit
        override fun trimMemory() = Unit
        @Composable override fun Surface(modifier: Modifier, shutter: @Composable () -> Unit) = Unit
    }

    private object Previews : PreviewLoader, StillZoomRenderer {
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> =
            awaitCancellation()
        override fun offerOpening(frame: ViewerFrame): String = error("Not opening")
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
        @Composable override fun Still(frame: ViewerFrame, modifier: Modifier, onClickLabel: String,
            description: String, doubleTapZoom: Float, onClick: () -> Unit) = Unit
    }
}
