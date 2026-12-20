package com.mudlej.mjgallery.feature.viewer

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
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
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.ViewerReader
import com.mudlej.mjgallery.library.ViewerWindow
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.StillZoomRenderer
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerMediaFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.util.concurrent.ConcurrentHashMap

class ViewerPageContinuityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val a = item(1)
    private val b = item(2)
    private val images = Previews()
    private val aWindow = MutableStateFlow<Either<TimelineReaderFailure, ViewerWindow>>(
        ViewerWindow(emptyList(), a, listOf(b), 0, 2, 1).right())
    private val bWindow = MutableStateFlow<Either<TimelineReaderFailure, ViewerWindow>?>(null)
    private val reader = object : ViewerReader {
        override fun observe(collection: MediaCollection, anchor: TimelinePosition) =
            if (anchor.key == a.key) aWindow else bWindow.filterNotNull()
    }
    private lateinit var model: ViewerViewModel

    @After fun close() { compose.runOnIdle { if (::model.isInitialized) model.close() } }

    @Test fun presentedNeighborSurvivesSettlementWhileReaderIsHeldThenRejectsReplacement() = exercise(clearCache = false)

    @Test fun pageRetainedFitSurvivesCacheEvictionAndSettlementThenRejectsUnavailability() = exercise(clearCache = true)

    @Test fun neighborRemovedDuringDragBecomesPinnedUnavailableAndBackReturnsItsIdentity() =
        exerciseRemovalDuringDrag(pageAway = false)

    @Test fun unavailableNeighborRemovedDuringDragDisappearsOnlyAfterPagingAway() =
        exerciseRemovalDuringDrag(pageAway = true)

    @Test fun lateFitDecodeUpdatesTheActivityPresentationAcknowledgment() {
        val source = a.copy(generationModified = 4)
        val frame = Frame(source)
        var presented: Pair<ViewerState, ViewerStillState>? = null
        compose.runOnIdle {
            images.replacement = CompletableDeferred()
            aWindow.value = ViewerWindow(emptyList(), source, emptyList(), 0, 1, 1).right()
            model = ViewerViewModel(SavedStateHandle(), reader, UnusedHiddenMedia,
                VideoSessionEngineFactory { error("Still-only viewer") },
                AnimatedMediaEngineFactory { error("Still-only viewer") }, images, { it.toViewerBundle() })
            model.open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), source))
            model.attach(2160, 2400)
        }
        compose.setContent { MaterialTheme {
            ViewerScreen(model, images, images, {}, {}, onPresented = { state, fit -> presented = state to fit })
        } }
        compose.waitUntil { presented?.first?.confirmed == true && images.prepared[source] == 1 }
        compose.runOnIdle {
            assertFalse(model.canExpose())
            assertFalse(checkNotNull(presented).second.ready)
            images.replacement!!.complete(frame)
        }
        compose.onNodeWithTag("fit-1-4", useUnmergedTree = true).assertIsDisplayed()
        compose.runOnIdle {
            assertTrue(model.canExpose())
            assertEquals("The host must acknowledge the frame already rendered by the pager",
                model.state.value to model.stillState.value, presented)
        }
    }

    private fun exerciseRemovalDuringDrag(pageAway: Boolean) {
        val saved = SavedStateHandle()
        var closed: MediaViewingRequest? = null
        compose.runOnIdle {
            model = ViewerViewModel(saved, reader, UnusedHiddenMedia,
                VideoSessionEngineFactory { error("Still-only viewer") },
                AnimatedMediaEngineFactory { error("Still-only viewer") }, images, { it.toViewerBundle() })
            model.open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), a))
            model.attach(1080, 2400)
        }
        compose.setContent { MaterialTheme { ViewerScreen(model, images, images, {}, { closed = it }) } }
        compose.waitUntil { images.prepared[b] == 1 }
        val pager = compose.onNodeWithTag("media-viewer")
        pager.performTouchInput {
            down(Offset(width * .9f, height * .5f))
            moveBy(Offset(-width * .15f, 0f), 100)
            moveBy(Offset(-width * .55f, 0f), 300)
        }
        compose.runOnIdle {
            assertEquals("The finger is still down; A remains selected", a, model.state.value.request?.item)
            aWindow.value = ViewerWindow(emptyList(), a, emptyList(), 0, 1, 2).right()
        }
        compose.waitUntil { model.state.value.pages.none { it.media.key == b.key } }
        compose.runOnIdle { assertEquals(a.key, model.state.value.request?.item?.key) }
        pager.performTouchInput { advanceEventTime(200); up() }
        compose.waitUntil { model.state.value.request?.item?.key == b.key }
        compose.onNodeWithTag("fit-2-3", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle {
            assertFalse("The exact B reader is still held", model.state.value.confirmed)
            assertEquals(b.key, saved.get<android.os.Bundle>("viewer.request")!!.viewerRequest()!!.item.key)
            bWindow.value = ViewerWindow(listOf(a), null, emptyList(), 1, 1, 3).right()
        }
        compose.waitUntil { model.state.value.confirmed }
        compose.onNodeWithText(compose.activity.getString(R.string.viewer_unavailable)).assertIsDisplayed()
        compose.onNodeWithTag("fit-2-3", useUnmergedTree = true).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(b.key, model.state.value.request?.item?.key)
            assertEquals(ViewerPageAvailability.UNAVAILABLE, model.state.value.pages.single { it.media.key == b.key }.availability)
            assertEquals(true, saved.get<Boolean>("viewer.unavailable"))
            bWindow.value = ViewerWindow(listOf(a), b, emptyList(), 1, 2, 4).right()
        }
        compose.onNodeWithText(compose.activity.getString(R.string.viewer_unavailable)).assertIsDisplayed()
        if (pageAway) {
            pager.performTouchInput { swipeRight() }
            compose.waitUntil { model.state.value.request?.item?.key == a.key && model.state.value.confirmed }
            compose.runOnIdle {
                assertTrue(model.state.value.pages.none { it.media.key == b.key })
                assertEquals(false, saved.get<Boolean>("viewer.unavailable"))
            }
            compose.onNodeWithTag("fit-1-3", useUnmergedTree = true).assertIsDisplayed()
        }
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.runOnIdle { assertEquals(if (pageAway) a else b, closed?.item) }
    }

    private fun exercise(clearCache: Boolean) {
        compose.runOnIdle {
            model = ViewerViewModel(SavedStateHandle(), reader, UnusedHiddenMedia,
                VideoSessionEngineFactory { error("Still-only viewer") },
                AnimatedMediaEngineFactory { error("Still-only viewer") }, images, { it.toViewerBundle() })
            model.open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), a))
            model.attach(1080, 2400)
        }
        compose.setContent { MaterialTheme { ViewerScreen(model, images, images, {}, {}) } }
        compose.waitUntil { images.prepared[b] == 1 }
        lateinit var presentedB: ViewerFrame
        compose.runOnIdle {
            assertTrue(model.state.value.confirmed)
            presentedB = checkNotNull(images.cache[b])
            if (clearCache) images.cache.clear()
        }
        compose.onNodeWithTag("media-viewer").performTouchInput { swipeLeft() }
        compose.waitUntil { model.state.value.request?.item?.key == b.key }
        compose.runOnIdle {
            assertFalse("B's authoritative revalidation is deliberately held", model.state.value.confirmed)
            assertSame("Settlement transfers the exact page-owned pixels", presentedB, model.stillState.value.frame)
            assertEquals(1, images.prepared[b])
        }
        repeat(3) {
            compose.onNodeWithText(compose.activity.getString(R.string.viewer_loading)).assertDoesNotExist()
            compose.onNodeWithTag("fit-2-3", useUnmergedTree = true).assertIsDisplayed()
            val pixels = compose.onNodeWithTag("media-viewer").captureToImage().toPixelMap()
            assertEquals("The settled page must stay blue, not loading/black", Color.Blue, pixels[pixels.width / 2, pixels.height / 2])
            compose.mainClock.advanceTimeByFrame()
        }
        compose.runOnIdle { bWindow.value = window(b).right() }
        compose.waitUntil { model.state.value.confirmed }
        compose.runOnIdle {
            assertEquals("Revalidation must reuse B's transferred frame even after cache eviction", 1, images.prepared[b])
            assertSame(presentedB, model.stillState.value.frame)
            assertEquals(b, model.stillState.value.frame?.source)
        }
        if (clearCache) {
            compose.runOnIdle { bWindow.value = window(null).right() }
            compose.onNodeWithText(compose.activity.getString(R.string.viewer_unavailable)).assertIsDisplayed()
            compose.onNodeWithTag("fit-2-3", useUnmergedTree = true).assertDoesNotExist()
        } else {
            val replacement = b.copy(generationModified = 4, size = 2048)
            compose.runOnIdle {
                images.replacement = CompletableDeferred()
                bWindow.value = window(replacement).right()
            }
            compose.waitUntil { model.state.value.request?.item == replacement }
            compose.onNodeWithTag("fit-2-3", useUnmergedTree = true).assertDoesNotExist()
            compose.runOnIdle {
                assertNull("Known replacement invalidates the old frame immediately", model.stillState.value.frame)
                images.replacement!!.complete(Frame(replacement))
            }
            compose.onNodeWithTag("fit-2-4", useUnmergedTree = true).assertIsDisplayed()
        }
    }

    private fun window(current: MediaTile?) = ViewerWindow(listOf(a), current, emptyList(), 1, 2, 2)
    private fun item(id: Long) = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!,
        "$id.jpg", "image/jpeg", 100, 200, 0, 3 - id, 3 - id, 3, 1024)

    private class Frame(override val source: MediaTile) : ViewerFrame {
        override fun fits(width: Int, height: Int) = true
    }

    private class Previews : PreviewLoader, StillZoomRenderer {
        val cache = ConcurrentHashMap<MediaTile, ViewerFrame>()
        val prepared = ConcurrentHashMap<MediaTile, Int>()
        var replacement: CompletableDeferred<ViewerFrame>? = null
        override fun cached(source: MediaTile, width: Int, height: Int) = cache[source]
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> {
            prepared[source] = (prepared[source] ?: 0) + 1
            val frame = if (source.generationModified == 4L) checkNotNull(replacement).await() else Frame(source)
            cache[source] = frame
            return frame.right()
        }
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) {
            val color = when {
                frame.source.generationModified == 4L -> Color.Green
                frame.source.key.mediaStoreId == 1L -> Color.Red
                else -> Color.Blue
            }
            Box(modifier.background(color).testTag("fit-${frame.source.key.mediaStoreId}-${frame.source.generationModified}"))
        }
        @Composable override fun Still(frame: ViewerFrame, modifier: Modifier, onClickLabel: String,
            description: String, doubleTapZoom: Float, doubleTapSteps: Boolean, onFitted: (Boolean) -> Unit, onClick: () -> Unit) { Fit(frame, modifier) }
        override fun offerOpening(frame: ViewerFrame): String = error("Not browser opening")
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
    }
}
