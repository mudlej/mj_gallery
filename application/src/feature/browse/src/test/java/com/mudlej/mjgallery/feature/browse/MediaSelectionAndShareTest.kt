package com.mudlej.mjgallery.feature.browse

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class MediaSelectionAndShareTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }
    private val a = tile(1)
    private val b = tile(2)

    @Test fun `selection uses keys survives reordering and never transfers to a replacement`() = runBlocking {
        val reader = Reader(listOf(a, b))
        val model = MediaSelectionViewModel(reader)
        try {
            model.toggle(a, MediaSelectionScope.Timeline)
            model.toggle(b, MediaSelectionScope.Timeline)
            assertEquals(setOf(a.key, b.key), model.state.value.items.keys)
            reader.rows.value = listOf(b, a.copy(displayName = "renamed")).right()
            assertEquals("renamed", model.state.value.items[a.key]?.displayName)
            reader.rows.value = listOf(b, tile(3)).right()
            assertEquals(setOf(b.key), model.state.value.items.keys)
            reader.rows.value = listOf(a, b).right()
            assertEquals(setOf(b.key), model.state.value.items.keys)
            model.toggle(b, MediaSelectionScope.Timeline)
            assertFalse(model.state.value.active)
        } finally { model.clear() }
    }

    @Test fun `unknown membership disables sharing and leaving clears selection`() = runBlocking {
        val reader = Reader(listOf(a))
        val model = MediaSelectionViewModel(reader)
        try {
            model.toggle(a, MediaSelectionScope.Timeline)
            assertTrue(model.state.value.verified)
            reader.rows.value = TimelineReaderFailure.NOT_READY.left()
            assertFalse(model.state.value.verified)
            model.clear()
            reader.rows.value = listOf(a).right()
            assertFalse(model.state.value.active)
            assertFalse(MediaSelectionViewModel(reader).state.value.active)
        } finally { model.clear() }
    }

    @Test fun `share requires confirmation and each ready request can launch only once`() = runBlocking {
        val validator = Validator()
        val model = MediaShareViewModel(validator, Exporter(), ConfirmStore())
        try {
            model.review(listOf(a, a))
            assertTrue(validator.requests.isEmpty())
            assertEquals(listOf(a), (model.state.value as MediaShareState.Review).items)
            model.confirm(MediaShareMode.ORIGINAL); model.confirm(MediaShareMode.ORIGINAL)
            assertEquals(listOf(listOf(a)), validator.requests)
            val ready = model.state.value as MediaShareState.Ready
            assertEquals(listOf(a), model.claim(ready.id)?.items)
            assertEquals(listOf(listOf(a), listOf(a)), validator.requests)
            assertNull(model.claim(ready.id))
        } finally { model.dismiss() }
    }

    @Test fun `partial sharing never silently drops items and revalidates the approved subset`() = runBlocking {
        val validator = Validator().apply { rejected = setOf(b.key) }
        val model = MediaShareViewModel(validator, Exporter(), ConfirmStore())
        try {
            model.review(listOf(a, b)); model.confirm(MediaShareMode.ORIGINAL)
            val partial = model.state.value as MediaShareState.Partial
            assertEquals(listOf(a), partial.result.readable)
            assertEquals(listOf(b), partial.result.rejected.map { it.item })
            assertNull(model.claim(1))
            model.confirm()
            assertEquals(listOf(listOf(a, b), listOf(a)), validator.requests)
            assertEquals(listOf(a), (model.state.value as MediaShareState.Ready).items)
        } finally { model.dismiss() }
    }

    @Test fun `cancel during validation cannot reopen the chooser`() = runBlocking {
        val pending = CompletableDeferred<MediaShareValidation>()
        val model = MediaShareViewModel(object : MediaShareValidator {
            override suspend fun validate(items: List<MediaTile>) = pending.await()
        }, Exporter(), ConfirmStore())
        try {
            model.review(listOf(a)); model.confirm(MediaShareMode.ORIGINAL)
            model.dismiss()
            pending.complete(MediaShareValidation(listOf(a), emptyList()))
            assertEquals(MediaShareState.Idle, model.state.value)
        } finally { model.dismiss() }
    }

    @Test fun `claim rechecks items changed after confirmation and requires subset review`() = runBlocking {
        val validator = Validator()
        val model = MediaShareViewModel(validator, Exporter(), ConfirmStore())
        try {
            model.review(listOf(a, b)); model.confirm(MediaShareMode.ORIGINAL)
            val ready = model.state.value as MediaShareState.Ready
            validator.rejected = setOf(b.key)

            assertNull(model.claim(ready.id))
            val partial = model.state.value as MediaShareState.Partial
            assertEquals(listOf(a), partial.result.readable)
            assertEquals(listOf(b), partial.result.rejected.map { it.item })
            assertEquals(listOf(listOf(a, b), listOf(a, b)), validator.requests)
            assertNull(model.claim(ready.id))

            model.confirm()
            val subset = model.state.value as MediaShareState.Ready
            assertEquals(listOf(a), model.claim(subset.id)?.items)
            assertEquals(listOf(listOf(a, b), listOf(a, b), listOf(a), listOf(a)), validator.requests)
        } finally { model.dismiss() }
    }

    @Test fun `claim with no readable items remains in review and cannot launch`() = runBlocking {
        val validator = Validator()
        val model = MediaShareViewModel(validator, Exporter(), ConfirmStore())
        try {
            model.review(listOf(a)); model.confirm(MediaShareMode.ORIGINAL)
            val ready = model.state.value as MediaShareState.Ready
            validator.rejected = setOf(a.key)
            assertNull(model.claim(ready.id))
            val partial = model.state.value as MediaShareState.Partial
            assertTrue(partial.result.readable.isEmpty())
            assertEquals(listOf(a), partial.result.rejected.map { it.item })
            model.confirm()
            assertEquals(partial, model.state.value)
            assertEquals(2, validator.requests.size)
        } finally { model.dismiss() }
    }

    @Test fun `claim validates once concurrently and dismissal prevents a delayed launch`() = runBlocking {
        val validator = Validator()
        val model = MediaShareViewModel(validator, Exporter(), ConfirmStore())
        try {
            model.review(listOf(a)); model.confirm(MediaShareMode.ORIGINAL)
            val ready = model.state.value as MediaShareState.Ready
            val pending = CompletableDeferred<MediaShareValidation>()
            validator.pending = pending
            val claim = async(start = CoroutineStart.UNDISPATCHED) { model.claim(ready.id) }
            assertNull(model.claim(ready.id))
            assertEquals(2, validator.requests.size)
            model.dismiss()
            pending.complete(MediaShareValidation(listOf(a), emptyList()))
            assertNull(claim.await())
            assertEquals(MediaShareState.Idle, model.state.value)
        } finally { model.dismiss() }
    }

    @Test fun `interrupted claim is revalidated on resume and stale request ids do not validate`() = runBlocking {
        val validator = Validator()
        val model = MediaShareViewModel(validator, Exporter(), ConfirmStore())
        try {
            model.review(listOf(a)); model.confirm(MediaShareMode.ORIGINAL)
            val ready = model.state.value as MediaShareState.Ready
            assertNull(model.claim(ready.id + 1))
            assertEquals(1, validator.requests.size)
            validator.pending = CompletableDeferred()
            val claim = async(start = CoroutineStart.UNDISPATCHED) { model.claim(ready.id) }
            claim.cancelAndJoin()
            assertEquals(ready, model.state.value)
            validator.pending = null
            validator.rejected = setOf(a.key)
            assertNull(model.claim(ready.id))
            assertTrue(model.state.value is MediaShareState.Partial)
            assertEquals(3, validator.requests.size)
        } finally { model.dismiss() }
    }

    @Test fun `without metadata shares only verified copies and never the originals`() = runBlocking {
        val exporter = Exporter().apply { failed = setOf(b.key) }
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore())
        try {
            model.review(listOf(a, b)); model.confirm(MediaShareMode.PRIVATE)
            assertEquals(listOf(listOf(a.key, b.key)), exporter.requests)
            val partial = model.state.value as MediaShareState.Partial
            assertEquals(MediaShareMode.PRIVATE, partial.mode)
            assertEquals(listOf(a), partial.result.readable)
            assertEquals(listOf(MediaShareFailure.METADATA_NOT_REMOVED), partial.result.rejected.map { it.reason })
            model.confirm()
            val ready = model.state.value as MediaShareState.Ready
            assertEquals(MediaShareMode.PRIVATE, ready.mode)
            assertEquals(1, exporter.requests.size)
            val claim = requireNotNull(model.claim(ready.id))
            assertEquals(MediaShareMode.PRIVATE, claim.mode)
            assertEquals(listOf("copy:${a.key.mediaStoreId}"), claim.copies.map { it.uri })
            assertEquals(MediaShareState.Idle, model.state.value)
        } finally { model.dismiss() }
    }

    @Test fun `a failed private launch retries with the same copies and expired copies return to the choice`() = runBlocking {
        val exporter = Exporter()
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore())
        try {
            model.review(listOf(a)); model.confirm(MediaShareMode.PRIVATE)
            val claim = requireNotNull(model.claim((model.state.value as MediaShareState.Ready).id))
            model.launchFailed(claim, MediaShareLaunchFailure.NO_HANDLER)
            model.confirm()
            val retry = model.state.value as MediaShareState.Ready
            assertEquals(claim.copies, retry.copies)
            assertEquals(1, exporter.requests.size)
            exporter.live = false
            assertNull(model.claim(retry.id))
            assertEquals(MediaShareState.Review(listOf(a), offerRemember = true), model.state.value)
        } finally { model.dismiss() }
    }

    @Test fun `cancelling while metadata is removed cannot reopen the chooser`() = runBlocking {
        val exporter = Exporter().apply { pending = CompletableDeferred() }
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore())
        try {
            model.review(listOf(a)); model.confirm(MediaShareMode.PRIVATE)
            assertTrue(model.state.value is MediaShareState.Stripping)
            model.dismiss()
            exporter.pending?.complete(Unit)
            assertEquals(MediaShareState.Idle, model.state.value)
        } finally { model.dismiss() }
    }

    private class Exporter : com.mudlej.mjgallery.media.privacy.PrivateShareExporter {
        val requests = mutableListOf<List<MediaKey>>()
        var failed = emptySet<MediaKey>()
        var live = true
        var pending: CompletableDeferred<Unit>? = null
        override suspend fun export(sources: List<com.mudlej.mjgallery.media.privacy.PrivateShareSource>, onProgress: (Int, Int) -> Unit):
            com.mudlej.mjgallery.media.privacy.PrivateShareResult {
            requests += sources.map { it.key }
            onProgress(0, sources.size)
            pending?.await()
            return com.mudlej.mjgallery.media.privacy.PrivateShareResult(
                sources.filterNot { it.key in failed }.map { com.mudlej.mjgallery.media.privacy.PrivateShareCopy(it.key, "copy:${it.key.mediaStoreId}", "image/jpeg") },
                sources.filter { it.key in failed }.associate { it.key to com.mudlej.mjgallery.media.privacy.PrivateShareFailure.VERIFY_FAILED })
        }
        override fun available(copies: List<com.mudlej.mjgallery.media.privacy.PrivateShareCopy>) = live
        override suspend fun cleanup() = Unit
        override suspend fun discard(copies: List<com.mudlej.mjgallery.media.privacy.PrivateShareCopy>) = Unit
    }

    private class Reader(items: List<MediaTile>) : MediaSelectionReader {
        val rows = MutableStateFlow<Either<TimelineReaderFailure, List<MediaTile>>>(items.right())
        override fun observe(scope: MediaSelectionScope, keys: Set<MediaKey>) = rows
    }
    private class Validator : MediaShareValidator {
        val requests = mutableListOf<List<MediaTile>>()
        var rejected = emptySet<MediaKey>()
        var pending: CompletableDeferred<MediaShareValidation>? = null
        override suspend fun validate(items: List<MediaTile>): MediaShareValidation {
            requests += items
            pending?.let { return it.await() }
            return MediaShareValidation(items.filterNot { it.key in rejected }, items.filter { it.key in rejected }
                .map { MediaShareRejected(it, MediaShareFailure.UNAVAILABLE) })
        }
    }
    private fun tile(id: Long) = MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        "$id.jpg", "image/jpeg", 20, 20, 0, 1, 1, 1, 30)
}
