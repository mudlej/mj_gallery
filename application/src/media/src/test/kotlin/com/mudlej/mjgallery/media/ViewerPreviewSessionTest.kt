package com.mudlej.mjgallery.media

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ViewerPreviewSessionTest {
    private val source = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!,
        "image.jpg", "image/jpeg", 1200, 800, 0, 1, 1, 3, 1024)

    @Test fun `fit ready handoff is stable and causes no refinement decode`() {
        val images = DelayedPreviews()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val preview = ViewerPreviewSession(images, scope)
            val frame = frame(source)
            preview.load(source, 1080, 2400, frame)
            assertSame(frame, preview.state.value.frame)
            assertFalse(preview.state.value.loading)
            assertFalse(preview.state.value.failed)
            assertTrue(images.calls.isEmpty())
        } finally { scope.cancel() }
    }

    @Test fun `stale success and failure cannot replace same key new generation size or viewport`() = runBlocking {
        val replacements = listOf(source.copy(generationModified = 4), source.copy(size = 2048), source,
            source.copy(key = MediaKey.create("external_secondary", MediaKind.IMAGE, 1).getOrNull()!!),
            source.copy(key = MediaKey.create("external_primary", MediaKind.IMAGE, 2).getOrNull()!!))
        for (replacement in replacements) {
            for (failure in listOf(false, true)) {
                val images = DelayedPreviews()
                val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
                try {
                    val preview = ViewerPreviewSession(images, scope)
                    preview.load(source, 1080, 2400)
                    preview.load(replacement, 2400, 1080)
                    val current = frame(replacement)
                    images.calls[1].complete(current.right())
                    images.finished[1].await()
                    images.calls[0].complete(if (failure) ViewerMediaFailure.UNAVAILABLE.left() else frame(source).right())
                    images.finished[0].await()
                    assertSame(current, preview.state.value.frame)
                    assertFalse(preview.state.value.failed)
                    assertFalse(preview.state.value.loading)
                } finally { scope.cancel() }
            }
        }
    }

    @Test fun `cancel rejects late success and failure and a new request can recover`() = runBlocking {
        for (failure in listOf(false, true)) {
            val images = DelayedPreviews()
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val preview = ViewerPreviewSession(images, scope)
                preview.load(source, 1080, 2400)
                preview.cancel()
                val cancelled = preview.state.value
                images.calls[0].complete(if (failure) ViewerMediaFailure.UNAVAILABLE.left() else frame(source).right())
                images.finished[0].await()
                assertEquals(cancelled, preview.state.value)
                preview.load(source, 1080, 2400)
                val frame = frame(source)
                images.calls[1].complete(frame.right())
                images.finished[1].await()
                assertSame(frame, preview.state.value.frame)
            } finally { scope.cancel() }
        }
    }

    @Test fun `current failure is explicit but cannot block a valid replacement or restoration without token`() = runBlocking {
        val images = DelayedPreviews()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val preview = ViewerPreviewSession(images, scope)
            preview.load(source, 1080, 2400)
            assertNull(preview.state.value.frame)
            assertTrue(preview.state.value.loading)
            images.calls[0].complete(ViewerMediaFailure.UNAVAILABLE.left())
            images.finished[0].await()
            assertTrue(preview.state.value.failed)
            val updated = source.copy(size = 2048)
            preview.load(updated, 1080, 2400)
            assertFalse(preview.state.value.failed)
            val frame = frame(updated)
            images.calls[1].complete(frame.right())
            images.finished[1].await()
            assertSame(frame, preview.state.value.frame)
        } finally { scope.cancel() }
    }

    @Test fun `a loader returning wrong version is not a successful decode`() = runBlocking {
        val images = DelayedPreviews()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val preview = ViewerPreviewSession(images, scope)
            preview.load(source, 1080, 2400)
            images.calls[0].complete(frame(source.copy(generationModified = 4)).right())
            images.finished[0].await()
            assertNull(preview.state.value.frame)
            assertTrue(preview.state.value.failed)
        } finally { scope.cancel() }
    }

    @Test fun `complete but undersampled tile cannot become final fit and native small images can`() {
        assertFalse(fitReady(300, 200, 1200, 800, 1080, 2400))
        assertTrue(fitReady(1200, 800, 1200, 800, 1080, 2400))
        assertTrue(fitReady(64, 48, 64, 48, 1080, 2400))
        assertTrue(fitReady(48, 64, 64, 48, 1080, 2400))
        assertFalse(fitReady(0, 0, 1200, 800, 1080, 2400))
        assertFalse(fitReady(300, 200, 0, 0, 1080, 2400))
    }

    private fun frame(media: MediaTile) = object : ViewerFrame {
        override val source = media
        override fun fits(width: Int, height: Int) = true
    }

    private class DelayedPreviews : PreviewLoader {
        val calls = mutableListOf<CompletableDeferred<Either<ViewerMediaFailure, ViewerFrame>>>()
        val finished = mutableListOf<CompletableDeferred<Unit>>()
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> {
            val result = CompletableDeferred<Either<ViewerMediaFailure, ViewerFrame>>()
            val done = CompletableDeferred<Unit>()
            calls += result
            finished += done
            return try { withContext(NonCancellable) { result.await() } } finally { done.complete(Unit) }
        }
        override fun offerOpening(frame: ViewerFrame): String = error("Not opening")
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
        @Composable override fun Fit(frame: ViewerFrame, modifier: Modifier) = Unit
    }
}
