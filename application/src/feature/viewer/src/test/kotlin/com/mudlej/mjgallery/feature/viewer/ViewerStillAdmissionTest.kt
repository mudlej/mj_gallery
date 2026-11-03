package com.mudlej.mjgallery.feature.viewer

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerMediaFailure
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ViewerStillAdmissionTest {
    private val source = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!,
        "still.jpg", "image/jpeg", 4000, 3000, 0, 1, 1, 3, 1024)

    @Test fun `cache cleared no token recreation retains same frame but waits for confirmation`() = runTest {
        val images = Previews()
        val admission = ViewerStillAdmission(images, backgroundScope)
        val frame = frame(source)
        admission.begin(source, 1080, 2400, frame)
        assertFalse(admission.state.value.ready)
        assertEquals(0, images.lookups)
        admission.confirm(source, true)
        assertSame(frame, admission.state.value.frame)
        assertTrue(admission.state.value.ready)
        admission.suspendAdmission()
        admission.begin(source, 1080, 2400)
        assertSame(frame, admission.state.value.frame)
        assertFalse(admission.state.value.ready)
        admission.confirm(source, true)
        assertTrue(admission.state.value.ready)
        assertSame(frame, admission.state.value.frame)
        assertEquals(0, images.lookups)
        assertTrue(images.calls.isEmpty())
        admission.clear()
    }

    @Test fun `old version handoff cannot be revealed when reader confirms new generation or size`() = runTest {
        for (replacement in listOf(source.copy(generationModified = 4), source.copy(size = 2048))) {
            val images = Previews()
            val admission = ViewerStillAdmission(images, backgroundScope)
            admission.begin(source, 1080, 2400, frame(source))
            assertFalse(admission.state.value.ready)
            admission.confirm(replacement, true)
            runCurrent()
            assertFalse(admission.state.value.ready)
            assertNull(admission.state.value.frame)
            assertEquals(replacement, images.sources.single())
            val current = frame(replacement)
            images.calls.single().complete(current.right())
            runCurrent()
            assertTrue(admission.state.value.ready)
            assertSame(current, admission.state.value.frame)
            admission.clear()
        }
    }

    @Test fun `viewport replacement retains correct frame without exposing an undersized fit`() = runTest {
        val images = Previews()
        val admission = ViewerStillAdmission(images, backgroundScope)
        val old = frame(source, 1080)
        admission.begin(source, 1080, 2400, old)
        admission.confirm(source, true)
        admission.begin(source, 2400, 1080)
        admission.confirm(source, true)
        runCurrent()
        assertSame(old, admission.state.value.frame)
        assertFalse(admission.state.value.ready)
        val replacement = frame(source, 2400)
        images.calls.single().complete(replacement.right())
        runCurrent()
        assertSame(replacement, admission.state.value.frame)
        assertTrue(admission.state.value.ready)
        admission.clear()
    }

    @Test fun `Back and source replacement discard late decode success and failure`() = runTest {
        for (failed in listOf(false, true)) {
            val images = Previews()
            val admission = ViewerStillAdmission(images, backgroundScope)
            admission.begin(source, 1080, 2400)
            admission.confirm(source, true)
            runCurrent()
            admission.clear()
            val replacement = source.copy(generationModified = 4)
            val frame = frame(replacement)
            admission.begin(replacement, 1080, 2400, frame)
            admission.confirm(replacement, true)
            images.calls.single().complete(if (failed) ViewerMediaFailure.UNAVAILABLE.left() else frame(source).right())
            runCurrent()
            assertTrue(admission.state.value.ready)
            assertFalse(admission.state.value.failed)
            assertSame(frame, admission.state.value.frame)
            admission.clear()
        }
    }

    @Test fun `reader and decode deadlines release truthful recovery rather than indefinite draw blocking`() = runTest {
        for (confirmed in listOf(false, true)) {
            val images = Previews()
            val admission = ViewerStillAdmission(images, backgroundScope)
            admission.begin(source, 1080, 2400)
            if (confirmed) admission.confirm(source, true)
            runCurrent()
            advanceTimeBy(10_000)
            runCurrent()
            assertTrue(admission.state.value.failed)
            assertFalse(admission.state.value.ready)
            images.calls.forEach { it.complete(frame(source).right()) }
            runCurrent()
            assertTrue(admission.state.value.failed)
            val replacement = source.copy(generationModified = 4)
            admission.confirm(replacement, true)
            runCurrent()
            images.calls.last().complete(frame(replacement).right())
            runCurrent()
            assertTrue(admission.state.value.ready)
            admission.clear()
        }
    }

    @Test fun `already presented neighbor transfers without cache lookup or decode while reader is held`() = runTest {
        val images = Previews()
        val admission = ViewerStillAdmission(images, backgroundScope)
        val presented = frame(source)
        admission.begin(source, 1080, 2400, presented, alreadyPresented = true)
        runCurrent()
        assertSame(presented, admission.state.value.frame)
        assertTrue(admission.state.value.ready)
        assertEquals(0, images.lookups)
        assertTrue(images.calls.isEmpty())
        admission.confirm(source, true)
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(admission.state.value.ready, "Successful revalidation must cancel its deadline")
        assertFalse(admission.state.value.failed)
        assertEquals(0, images.lookups)
        assertTrue(images.calls.isEmpty())
        admission.suspendAdmission()
        admission.begin(source, 1080, 2400)
        assertFalse(admission.state.value.ready, "Recreation cannot reuse page-settlement admission")
        assertSame(presented, admission.state.value.frame)
        admission.clear()
    }

    @Test fun `presented transfer rejects mismatched source or undersized frame`() = runTest {
        for (invalid in listOf(frame(source.copy(generationModified = 4)), frame(source.copy(size = 2048)), frame(source, 500))) {
            val admission = ViewerStillAdmission(Previews(), backgroundScope)
            admission.begin(source, 1080, 2400, invalid, alreadyPresented = true)
            assertFalse(admission.state.value.ready)
            admission.clear()
        }
    }

    @Test fun `ready fit loses admission when the same row belongs to a replacement volume`() = runTest {
        val images = Previews()
        val admission = ViewerStillAdmission(images, backgroundScope)
        var originalVolume = true
        val retained = object : ViewerFrame {
            override val source = this@ViewerStillAdmissionTest.source
            override fun fits(width: Int, height: Int) = true
            override fun matches(source: MediaTile) = originalVolume && super.matches(source)
        }
        admission.begin(source, 1080, 2400, retained, alreadyPresented = true)
        assertTrue(admission.state.value.ready)
        originalVolume = false
        admission.confirm(source, true)
        runCurrent()
        assertFalse(admission.state.value.ready, "Row identity alone cannot retain authority after a volume reset")
        assertNull(admission.state.value.frame)
        assertEquals(source, images.sources.single())
        val replacement = frame(source)
        images.calls.single().complete(replacement.right())
        runCurrent()
        assertSame(replacement, admission.state.value.frame)
        assertTrue(admission.state.value.ready)
        admission.clear()
    }

    @Test fun `a decoded fit dropped by a later permit change is decoded again instead of loading forever`() = runTest {
        val images = Previews()
        val admission = ViewerStillAdmission(images, backgroundScope)
        var originalVolume = true
        val decoded = object : ViewerFrame {
            override val source = this@ViewerStillAdmissionTest.source
            override fun fits(width: Int, height: Int) = true
            override fun matches(source: MediaTile) = originalVolume && super.matches(source)
        }
        admission.begin(source, 1080, 2400)
        admission.confirm(source, true)
        runCurrent()
        images.calls.single().complete(decoded.right())
        runCurrent()
        assertTrue(admission.state.value.ready)
        originalVolume = false
        admission.confirm(source, true)
        runCurrent()
        assertFalse(admission.state.value.ready)
        assertEquals(2, images.calls.size)
        images.calls.last().complete(frame(source).right())
        runCurrent()
        assertTrue(admission.state.value.ready)
        admission.clear()
    }

    @Test fun `authoritative replacement or unavailability invalidates established presentation`() = runTest {
        val images = Previews()
        val admission = ViewerStillAdmission(images, backgroundScope)
        admission.begin(source, 1080, 2400, frame(source), alreadyPresented = true)
        val replacement = source.copy(generationModified = 4)
        admission.confirm(replacement, true)
        runCurrent()
        assertFalse(admission.state.value.ready)
        assertNull(admission.state.value.frame)
        images.calls.single().complete(frame(replacement).right())
        runCurrent()
        assertTrue(admission.state.value.ready)
        admission.confirm(replacement, false)
        assertFalse(admission.state.value.ready)
        assertTrue(admission.state.value.failed)
        admission.clear()
    }

    @Test fun `transient authority loss hides retained pixels until the same source is reconfirmed`() = runTest {
        val images = Previews()
        val admission = ViewerStillAdmission(images, backgroundScope)
        val retained = frame(source)
        admission.begin(source, 1080, 2400, retained)
        admission.confirm(source, true)
        admission.invalidateAuthority()
        runCurrent()
        assertFalse(admission.state.value.ready)
        assertTrue(admission.state.value.failed)
        admission.confirm(source, true)
        assertTrue(admission.state.value.ready)
        assertFalse(admission.state.value.failed)
        assertSame(retained, admission.state.value.frame)
        assertTrue(images.calls.isEmpty())
        advanceTimeBy(10_000)
        runCurrent()
        assertTrue(admission.state.value.ready)
        admission.clear()
    }

    @Test fun `authority loss after ready has a fresh bounded deadline which repeated failures cannot extend`() = runTest {
        val admission = ViewerStillAdmission(Previews(), backgroundScope)
        admission.begin(source, 1080, 2400, frame(source))
        admission.confirm(source, true)
        advanceTimeBy(20_000)
        runCurrent()
        assertTrue(admission.state.value.ready)
        admission.invalidateAuthority()
        runCurrent()
        advanceTimeBy(6_000)
        admission.invalidateAuthority()
        advanceTimeBy(4_000)
        runCurrent()
        admission.confirm(source, true)
        assertFalse(admission.state.value.ready)
        assertTrue(admission.state.value.failed)
        admission.clear()
    }

    @Test fun `transient authority loss cancels pending decode and ignores its late result on recovery`() = runTest {
        for (failed in listOf(false, true)) {
            val images = Previews()
            val admission = ViewerStillAdmission(images, backgroundScope)
            admission.begin(source, 1080, 2400)
            admission.confirm(source, true)
            runCurrent()
            admission.invalidateAuthority()
            admission.confirm(source, true)
            runCurrent()
            assertEquals(2, images.calls.size)
            val recovered = frame(source)
            images.calls[1].complete(recovered.right())
            runCurrent()
            images.calls[0].complete(if (failed) ViewerMediaFailure.UNAVAILABLE.left() else frame(source).right())
            runCurrent()
            assertTrue(admission.state.value.ready)
            assertFalse(admission.state.value.failed)
            assertSame(recovered, admission.state.value.frame)
            admission.clear()
        }
    }

    @Test fun `authority flapping cannot restart the original ten second admission deadline`() = runTest {
        val images = Previews()
        val admission = ViewerStillAdmission(images, backgroundScope)
        admission.begin(source, 1080, 2400)
        admission.confirm(source, true)
        runCurrent()
        advanceTimeBy(6_000)
        admission.invalidateAuthority()
        advanceTimeBy(3_000)
        admission.confirm(source, true)
        runCurrent()
        assertFalse(admission.state.value.failed)
        advanceTimeBy(1_000)
        runCurrent()
        assertTrue(admission.state.value.failed)
        admission.invalidateAuthority()
        admission.confirm(source, true)
        images.calls.forEach { it.complete(frame(source).right()) }
        runCurrent()
        assertFalse(admission.state.value.ready)
        assertTrue(admission.state.value.failed)
        assertEquals(2, images.calls.size)
        admission.clear()
    }

    @Test fun `authority reconfirmation cannot clear a terminal decode failure without retry`() = runTest {
        val images = Previews()
        val admission = ViewerStillAdmission(images, backgroundScope)
        admission.begin(source, 1080, 2400)
        admission.confirm(source, true)
        runCurrent()
        images.calls.single().complete(ViewerMediaFailure.UNAVAILABLE.left())
        runCurrent()
        admission.invalidateAuthority()
        admission.confirm(source, true)
        runCurrent()
        assertTrue(admission.state.value.failed)
        assertFalse(admission.state.value.ready)
        assertEquals(1, images.calls.size)
        admission.begin(source, 1080, 2400)
        admission.confirm(source, true)
        runCurrent()
        images.calls.last().complete(frame(source).right())
        runCurrent()
        assertTrue(admission.state.value.ready)
        assertFalse(admission.state.value.failed)
        admission.clear()
    }

    @Test fun `reconfirmation after authority loss rejects stale pixels and detached admissions`() = runTest {
        val images = Previews()
        val admission = ViewerStillAdmission(images, backgroundScope)
        admission.begin(source, 1080, 2400, frame(source))
        admission.confirm(source, true)
        admission.invalidateAuthority()
        val replacement = source.copy(generationModified = 4)
        admission.confirm(replacement, true)
        runCurrent()
        assertNull(admission.state.value.frame)
        assertFalse(admission.state.value.ready)
        assertEquals(replacement, images.sources.single())
        admission.suspendAdmission()
        admission.invalidateAuthority()
        admission.confirm(replacement, true)
        images.calls.single().complete(frame(replacement).right())
        runCurrent()
        assertFalse(admission.state.value.ready)
        assertNull(admission.state.value.frame)
        assertEquals(1, images.calls.size)
        admission.clear()
    }

    private fun frame(media: MediaTile, maxWidth: Int = Int.MAX_VALUE) = object : ViewerFrame {
        override val source = media
        override fun fits(width: Int, height: Int) = width <= maxWidth
    }

    private class Previews : PreviewLoader {
        var lookups = 0
        val calls = mutableListOf<CompletableDeferred<Either<ViewerMediaFailure, ViewerFrame>>>()
        val sources = mutableListOf<MediaTile>()
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? { lookups++; return null }
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> {
            sources += source
            val result = CompletableDeferred<Either<ViewerMediaFailure, ViewerFrame>>().also(calls::add)
            return withContext(NonCancellable) { result.await() }
        }
        override fun offerOpening(frame: ViewerFrame): String = error("Not browser admission")
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
    }
}
