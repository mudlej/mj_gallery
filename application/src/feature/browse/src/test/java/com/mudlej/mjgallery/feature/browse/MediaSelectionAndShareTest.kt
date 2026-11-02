package com.mudlej.mjgallery.feature.browse

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.*
import kotlinx.coroutines.CompletableDeferred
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
        val model = MediaShareViewModel(validator)
        try {
            model.review(listOf(a, a))
            assertTrue(validator.requests.isEmpty())
            assertEquals(listOf(a), (model.state.value as MediaShareState.Review).items)
            model.confirm(); model.confirm()
            assertEquals(listOf(listOf(a)), validator.requests)
            val ready = model.state.value as MediaShareState.Ready
            assertEquals(listOf(a), model.claim(ready.id))
            assertNull(model.claim(ready.id))
        } finally { model.dismiss() }
    }

    @Test fun `partial sharing never silently drops items and revalidates the approved subset`() = runBlocking {
        val validator = Validator().apply { rejected = setOf(b.key) }
        val model = MediaShareViewModel(validator)
        try {
            model.review(listOf(a, b)); model.confirm()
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
        })
        try {
            model.review(listOf(a)); model.confirm()
            model.dismiss()
            pending.complete(MediaShareValidation(listOf(a), emptyList()))
            assertEquals(MediaShareState.Idle, model.state.value)
        } finally { model.dismiss() }
    }

    private class Reader(items: List<MediaTile>) : MediaSelectionReader {
        val rows = MutableStateFlow<Either<TimelineReaderFailure, List<MediaTile>>>(items.right())
        override fun observe(scope: MediaSelectionScope, keys: Set<MediaKey>) = rows
    }
    private class Validator : MediaShareValidator {
        val requests = mutableListOf<List<MediaTile>>()
        var rejected = emptySet<MediaKey>()
        override suspend fun validate(items: List<MediaTile>): MediaShareValidation {
            requests += items
            return MediaShareValidation(items.filterNot { it.key in rejected }, items.filter { it.key in rejected }
                .map { MediaShareRejected(it, MediaShareFailure.UNAVAILABLE) })
        }
    }
    private fun tile(id: Long) = MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        "$id.jpg", "image/jpeg", 20, 20, 0, 1, 1, 1, 30)
}
