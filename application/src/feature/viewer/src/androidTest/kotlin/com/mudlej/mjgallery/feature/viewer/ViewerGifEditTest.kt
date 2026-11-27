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
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.right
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
import com.mudlej.mjgallery.media.AnimatedMediaEngine
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.StillZoomRenderer
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerGifState
import com.mudlej.mjgallery.media.ViewerMediaFailure
import java.util.Collections
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ViewerGifEditTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val gif = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 5).getOrNull()!!,
        "anim.gif", "image/gif", 320, 240, 0, 1, 1, 3, 2048)
    private val checked: MutableList<MediaTile> = Collections.synchronizedList(mutableListOf())
    private val edits = mutableListOf<MediaTile>()
    private lateinit var model: ViewerViewModel

    @After fun close() { compose.runOnIdle { if (::model.isInitialized) model.close() } }

    private fun show(answer: suspend () -> Boolean) {
        val window = flowOf<Either<TimelineReaderFailure, ViewerWindow>>(ViewerWindow(emptyList(), gif, emptyList(), 0, 1, 1).right())
        val reader = object : ViewerReader {
            override fun observe(collection: MediaCollection, anchor: TimelinePosition) = window
            override fun observeTrash(collection: MediaCollection, anchor: TrashPosition) = window
        }
        compose.runOnIdle {
            model = ViewerViewModel(SavedStateHandle(), reader, UnusedHiddenMedia, VideoSessionEngineFactory { error("GIF-only viewer") },
                AnimatedMediaEngineFactory { StillGif }, Stills, { it.toViewerBundle() })
            model.open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), gif))
        }
        compose.setContent {
            MaterialTheme {
                ViewerScreen(model, Stills, Stills, {}, {}, onDetails = {}, onEdit = { edits += it }, editable = { false },
                    animatedEditable = { item ->
                        checked += item
                        answer()
                    })
            }
        }
        compose.waitUntil(5_000) { model.state.value.confirmed }
        compose.waitForIdle()
    }

    private val edit = hasContentDescription("Edit") and hasAnyAncestor(hasTestTag("viewer-actions"))

    @Test fun editAppearsOnceTheCheckFindsTheGifAnimated() {
        val gate = CompletableDeferred<Boolean>()
        show { gate.await() }
        compose.onAllNodes(edit).assertCountEquals(0)
        gate.complete(true)
        compose.waitUntil(5_000) { compose.onAllNodes(edit).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(edit).assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(listOf(gif), edits)
            assertEquals(listOf(gif), checked.toList())
        }
    }

    @Test fun aGifTheCheckRefusesNeverOffersEdit() {
        show { false }
        compose.waitUntil(5_000) { checked.isNotEmpty() }
        compose.waitForIdle()
        compose.onAllNodes(edit).assertCountEquals(0)
    }

    private object StillGif : AnimatedMediaEngine {
        override val state = MutableStateFlow(ViewerGifState())
        override fun select(source: MediaTile?) = Unit
        override fun setViewport(width: Int, height: Int) = Unit
        override fun setForeground(active: Boolean) = Unit
        override fun togglePlayback() = Unit
        override fun seek(positionMs: Long) = Unit
        override fun pause() = Unit
        override fun close(): Job = Job().apply { complete() }
        override fun trimMemory() = Unit
        @Composable override fun Frame(source: MediaTile, width: Int, height: Int, onClickLabel: String, description: String,
            modifier: Modifier, onClick: () -> Unit) = Unit
    }

    private object Stills : PreviewLoader, StillZoomRenderer {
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
