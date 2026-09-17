package com.mudlej.mjgallery.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelStore
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerMediaFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerOpeningTest {
    private val video = MediaTile(MediaKey.create("external_primary", MediaKind.VIDEO, 1).getOrNull()!!,
        "video.mp4", "video/mp4", 1920, 1080, 1000, 1, 1, 3, 1024)
    private val still = video.copy(key = MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!,
        displayName = "image.jpg", mimeType = "image/jpeg")

    @BeforeEach fun mainDispatcher() { Dispatchers.setMain(StandardTestDispatcher()) }
    @AfterEach fun resetDispatcher() { Dispatchers.resetMain() }

    @Test fun `cold video launches synchronously without reader decode poster or player work`() = runTest {
        val images = Previews()
        val model = model(images)
        val launch = model.open(request(video), 1080, 2400)
        assertEquals(request(video), launch?.request)
        assertNull(launch?.handoffId)
        assertEquals(1, images.lookups)
        runCurrent()
        assertTrue(images.prepares.isEmpty())
        assertNull(model.takePrepared())
        model.cancel()
    }

    @Test fun `full fit cache hits launch still and GIF immediately with the exact decoded handoff`() = runTest {
        for (source in listOf(still, still.copy(mimeType = "image/gif"))) {
            val frame = frame(source)
            val images = Previews(frame)
            val model = model(images)
            val launch = model.open(request(source), 1080, 2400)
            assertEquals(request(source), launch?.request)
            assertEquals("handoff-1", launch?.handoffId)
            assertSame(frame, images.offered.single())
            runCurrent()
            assertTrue(images.prepares.isEmpty())
            model.cancel()
        }
    }

    @Test fun `cold still and GIF complete full fit handoff before any launch is admitted`() = runTest {
        for (source in listOf(still, still.copy(mimeType = "image/gif"))) {
            val images = Previews()
            val model = model(images)
            assertNull(model.open(request(source), 1080, 2400))
            runCurrent()
            assertFalse(model.state.value.ready)
            assertFalse(model.state.value.failed)
            assertNull(model.takePrepared())
            assertTrue(images.offered.isEmpty())
            val prepare = images.prepares.single()
            assertEquals(source, prepare.source)
            assertEquals(1080 to 2400, prepare.width to prepare.height)
            val frame = frame(source)
            prepare.result.complete(frame.right())
            runCurrent()
            assertTrue(model.state.value.ready)
            assertSame(frame, images.offered.single())
            val launch = model.takePrepared()
            assertEquals(request(source), launch?.request)
            assertEquals("handoff-1", launch?.handoffId)
            assertNull(model.takePrepared())
            model.cancel()
        }
    }

    @Test fun `replacement tap cancels stale success and failure for full source identity and viewport`() = runTest {
        val replacements = listOf(still, still.copy(generationModified = 4), still.copy(size = 2048),
            still.copy(key = MediaKey.create("external_secondary", MediaKind.IMAGE, 1).getOrNull()!!),
            still.copy(key = MediaKey.create("external_primary", MediaKind.IMAGE, 2).getOrNull()!!))
        for (replacement in replacements) for (failed in listOf(false, true)) {
            val images = Previews()
            val model = model(images)
            model.open(request(still), 1080, 2400)
            runCurrent()
            model.open(request(replacement), 2400, 1080)
            runCurrent()
            images.prepares[0].result.complete(if (failed) ViewerMediaFailure.UNAVAILABLE.left() else frame(still).right())
            runCurrent()
            assertFalse(model.state.value.ready)
            assertFalse(model.state.value.failed)
            assertTrue(images.offered.isEmpty())
            assertNull(model.takePrepared())
            val current = frame(replacement)
            images.prepares[1].result.complete(current.right())
            runCurrent()
            assertSame(current, images.offered.single())
            assertEquals(request(replacement), model.takePrepared()?.request)
            model.cancel()
        }
    }

    @Test fun `Back navigation background and owner disposal reject noncooperative completion`() = runTest {
        for (reason in listOf("Back", "navigation", "background", "disposal")) for (failed in listOf(false, true)) {
            val images = Previews()
            val model = model(images)
            val store = ViewModelStore().apply { put("opening", model) }
            model.open(request(still), 1080, 2400)
            runCurrent()
            when (reason) {
                "background" -> model.setForeground(false)
                "disposal" -> store.clear()
                else -> model.cancelPending()
            }
            images.prepares.single().result.complete(if (failed) ViewerMediaFailure.UNAVAILABLE.left() else frame(still).right())
            runCurrent()
            assertEquals(ViewerOpeningState(), model.state.value, reason)
            assertNull(model.takePrepared(), reason)
            assertTrue(images.offered.isEmpty(), reason)
            model.setForeground(true)
            runCurrent()
            assertNull(model.takePrepared(), "Resume must not revive a cancelled opening")
            store.clear()
        }
    }

    @Test fun `cancellation after fit completion but before UI launch discards the handoff`() = runTest {
        val images = Previews()
        val model = model(images)
        model.open(request(still), 1080, 2400)
        runCurrent()
        images.prepares.single().result.complete(frame(still).right())
        runCurrent()
        assertTrue(model.state.value.ready)
        model.cancelPending()
        assertNull(model.takePrepared())
        assertEquals(listOf("handoff-1"), images.discarded)
    }

    @Test fun `video tap supersedes an in flight still without waiting for it`() = runTest {
        val images = Previews()
        val model = model(images)
        model.open(request(still), 1080, 2400)
        runCurrent()
        assertEquals(request(video), model.open(request(video), 1080, 2400)?.request)
        images.prepares.single().result.complete(frame(still).right())
        runCurrent()
        assertNull(model.takePrepared())
        assertEquals(1, images.prepares.size)
        assertTrue(images.offered.isEmpty())
        model.cancel()
    }

    @Test fun `repeated admitted taps launch once and background for viewer preserves its handoff`() = runTest {
        val images = Previews(frame(still))
        val model = model(images)
        val launch = model.open(request(still), 1080, 2400)
        assertNotNull(launch)
        repeat(3) { assertNull(model.open(request(still), 1080, 2400)) }
        model.setForeground(false)
        assertTrue(images.discarded.isEmpty())
        model.cancel()
        assertEquals(listOf("handoff-1"), images.discarded)
        model.setForeground(true)
        assertNotNull(model.open(request(still), 1080, 2400))
        model.cancel()
    }

    @Test fun `current failure is recoverable and retry only launches after a valid fit`() = runTest {
        val images = Previews()
        val model = model(images)
        model.open(request(still), 1080, 2400)
        runCurrent()
        images.prepares[0].result.complete(ViewerMediaFailure.UNAVAILABLE.left())
        runCurrent()
        assertTrue(model.state.value.failed)
        assertEquals(request(still), model.state.value.request)
        assertNull(model.takePrepared())
        assertNull(model.retry())
        runCurrent()
        assertFalse(model.state.value.failed)
        images.prepares[1].result.complete(frame(still).right())
        runCurrent()
        assertEquals(request(still), model.takePrepared()?.request)
        model.cancel()
    }

    @Test fun `deadline exposes recovery even while a noncooperative decode is still running`() = runTest {
        val images = Previews()
        val model = model(images)
        model.open(request(still), 1080, 2400)
        runCurrent()
        advanceTimeBy(9999)
        assertFalse(model.state.value.failed)
        advanceTimeBy(1)
        runCurrent()
        assertTrue(model.state.value.failed)
        assertNull(model.takePrepared())
        images.prepares.single().result.complete(frame(still).right())
        runCurrent()
        assertTrue(model.state.value.failed)
        assertTrue(images.offered.isEmpty())
        model.cancelPending()
        assertEquals(ViewerOpeningState(), model.state.value)
    }

    @Test fun `wrong version fit cannot authorize launch`() = runTest {
        val images = Previews()
        val model = model(images)
        model.open(request(still), 1080, 2400)
        runCurrent()
        images.prepares.single().result.complete(frame(still.copy(generationModified = 4)).right())
        runCurrent()
        assertTrue(model.state.value.failed)
        assertNull(model.takePrepared())
        assertTrue(images.offered.isEmpty())
        model.cancel()
    }

    @Test fun `background cannot admit new requests and video never needs a process token`() = runTest {
        val images = Previews()
        val model = ViewerOpeningViewModel(images)
        assertNull(model.open(request(video), 1080, 2400))
        assertEquals(0, images.lookups)
        model.setForeground(true)
        val launch = model.open(request(video), 1080, 2400)
        assertEquals(request(video), launch?.request)
        assertNull(launch?.handoffId)
        model.cancel()
    }

    @Test fun `a still without a measured viewport cannot admit an undersized fit even from cache`() = runTest {
        val images = Previews(frame(still))
        val model = model(images)
        assertNull(model.open(request(still), 0, 0))
        assertTrue(model.state.value.failed)
        assertEquals(0, images.lookups)
        assertNull(model.takePrepared())
        model.cancel()
    }

    private fun model(images: PreviewLoader) = ViewerOpeningViewModel(images).apply { setForeground(true) }
    private fun request(source: MediaTile) = MediaViewingRequest(MediaCollection(MediaCollectionMembership.Timeline), source)
    private fun frame(source: MediaTile) = object : ViewerFrame {
        override val source = source
        override fun fits(width: Int, height: Int) = true
    }

    private class Previews(private val cached: ViewerFrame? = null) : PreviewLoader {
        var lookups = 0
        val offered = mutableListOf<ViewerFrame>()
        val discarded = mutableListOf<String>()
        val prepares = mutableListOf<Preparation>()
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? {
            lookups++
            return cached?.takeIf { it.matches(source) }
        }
        override fun offerOpening(frame: ViewerFrame): String { offered += frame; return "handoff-${offered.size}" }
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) { if (id != null) discarded += id }
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> {
            val pending = Preparation(source, width, height)
            prepares += pending
            return withContext(NonCancellable) { pending.result.await() }
        }
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
    }

    private data class Preparation(val source: MediaTile, val width: Int, val height: Int,
        val result: CompletableDeferred<Either<ViewerMediaFailure, ViewerFrame>> = CompletableDeferred())
}
