package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MediaShareValidation
import com.mudlej.mjgallery.library.MediaShareValidator
import com.mudlej.mjgallery.media.privacy.PrivateShareCopy
import com.mudlej.mjgallery.media.privacy.PrivateShareExporter
import com.mudlej.mjgallery.media.privacy.PrivateShareFailure
import com.mudlej.mjgallery.media.privacy.PrivateShareResult
import com.mudlej.mjgallery.media.privacy.PrivateShareSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalForInheritanceCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MediaShareUnlockTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }
    private val a = tile(1)
    private val b = tile(2)
    private val unlocked = MutableStateFlow(true)

    @Test fun `the unlock ending while metadata is removed ends the share and nothing is claimed later`() = runBlocking {
        val exporter = Exporter().apply { pending = CompletableDeferred() }
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore())
        try {
            model.review(listOf(a, b), unlocked); model.confirm(MediaShareMode.PRIVATE)
            assertTrue(model.state.value is MediaShareState.Stripping)
            unlocked.value = false
            assertEquals(MediaShareState.Idle, model.state.value)
            assertTrue(exporter.cancelled)
            exporter.pending?.complete(Unit)
            assertEquals(MediaShareState.Idle, model.state.value)
            for (id in 0L..3L) assertNull(model.claim(id))
        } finally { model.dismiss() }
    }

    @Test fun `the unlock ending while checking ends the share and nothing is claimed later`() = runBlocking {
        val validator = Validator().apply { pending = CompletableDeferred() }
        val model = MediaShareViewModel(validator, Exporter(), ConfirmStore())
        try {
            model.review(listOf(a), unlocked); model.confirm(MediaShareMode.ORIGINAL)
            assertTrue(model.state.value is MediaShareState.Checking)
            unlocked.value = false
            assertEquals(MediaShareState.Idle, model.state.value)
            validator.pending?.complete(MediaShareValidation(listOf(a), emptyList()))
            assertEquals(MediaShareState.Idle, model.state.value)
            for (id in 0L..3L) assertNull(model.claim(id))
        } finally { model.dismiss() }
    }

    @Test fun `the unlock ending closes a ready, partial or review share`() = runBlocking {
        val exporter = Exporter()
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore())
        try {
            model.review(listOf(a), unlocked); model.confirm(MediaShareMode.PRIVATE)
            assertTrue(model.state.value is MediaShareState.Ready)
            unlocked.value = false
            assertEquals(MediaShareState.Idle, model.state.value)

            unlocked.value = true
            exporter.failed = setOf(b.key)
            model.review(listOf(a, b), unlocked); model.confirm(MediaShareMode.PRIVATE)
            assertTrue(model.state.value is MediaShareState.Partial)
            unlocked.value = false
            assertEquals(MediaShareState.Idle, model.state.value)

            unlocked.value = true
            model.review(listOf(a), unlocked)
            assertTrue(model.state.value is MediaShareState.Review)
            unlocked.value = false
            assertEquals(MediaShareState.Idle, model.state.value)
        } finally { model.dismiss() }
    }

    @Test fun `a share is refused when the unlock has already ended`() = runBlocking {
        val model = MediaShareViewModel(Validator(), Exporter(), ConfirmStore())
        unlocked.value = false
        model.review(listOf(a), unlocked)
        assertEquals(MediaShareState.Idle, model.state.value)
    }

    @OptIn(ExperimentalForInheritanceCoroutinesApi::class)
    @Test fun `claim refuses a locked share even if the end of the unlock was not observed`() = runBlocking {
        val silent = object : StateFlow<Boolean> {
            override var value = true
            override val replayCache get() = listOf(value)
            override suspend fun collect(collector: FlowCollector<Boolean>): Nothing = awaitCancellation()
        }
        val model = MediaShareViewModel(Validator(), Exporter(), ConfirmStore())
        try {
            model.review(listOf(a), silent); model.confirm(MediaShareMode.PRIVATE)
            val ready = model.state.value as MediaShareState.Ready
            silent.value = false
            assertNull(model.claim(ready.id))
            assertEquals(MediaShareState.Idle, model.state.value)
        } finally { model.dismiss() }
    }

    @Test fun `a share outside Hidden is unaffected by the unlock`() = runBlocking {
        val model = MediaShareViewModel(Validator(), Exporter(), ConfirmStore())
        try {
            model.review(listOf(a)); model.confirm(MediaShareMode.PRIVATE)
            val ready = model.state.value as MediaShareState.Ready
            unlocked.value = false
            assertEquals(listOf(a), model.claim(ready.id)?.items)
        } finally { model.dismiss() }
    }

    private class Exporter : PrivateShareExporter {
        var failed = emptySet<MediaKey>()
        var pending: CompletableDeferred<Unit>? = null
        var cancelled = false
        override suspend fun export(sources: List<PrivateShareSource>, onProgress: (Int, Int) -> Unit): PrivateShareResult {
            onProgress(0, sources.size)
            try { pending?.await() } catch (failure: kotlinx.coroutines.CancellationException) { cancelled = true; throw failure }
            return PrivateShareResult(
                sources.filterNot { it.key in failed }.map { PrivateShareCopy(it.key, "copy:${it.key.mediaStoreId}", "image/jpeg") },
                sources.filter { it.key in failed }.associate { it.key to PrivateShareFailure.VERIFY_FAILED })
        }
        override fun available(copies: List<PrivateShareCopy>) = true
        override suspend fun cleanup() = Unit
        override suspend fun discard(copies: List<PrivateShareCopy>) = Unit
    }

    private class Validator : MediaShareValidator {
        var pending: CompletableDeferred<MediaShareValidation>? = null
        override suspend fun validate(items: List<MediaTile>): MediaShareValidation =
            pending?.await() ?: MediaShareValidation(items, emptyList())
    }

    private fun tile(id: Long) = MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        "$id.jpg", "image/jpeg", 20, 20, 0, 1, 1, 1, 30)
}
