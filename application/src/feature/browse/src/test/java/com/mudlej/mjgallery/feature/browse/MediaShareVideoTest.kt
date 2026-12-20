package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MediaShareFailure
import com.mudlej.mjgallery.library.MediaShareRejected
import com.mudlej.mjgallery.library.MediaShareValidation
import com.mudlej.mjgallery.library.MediaShareValidator
import com.mudlej.mjgallery.media.privacy.PrivateShareCopy
import com.mudlej.mjgallery.media.privacy.PrivateShareExporter
import com.mudlej.mjgallery.media.privacy.PrivateShareFailure
import com.mudlej.mjgallery.media.privacy.PrivateShareResult
import com.mudlej.mjgallery.media.privacy.PrivateShareSource
import com.mudlej.mjgallery.preferences.ShareChoice
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MediaShareVideoTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }
    private val first = tile(1, MediaKind.IMAGE)
    private val video = tile(2, MediaKind.VIDEO)
    private val last = tile(3, MediaKind.IMAGE)
    private val mixed = listOf(first, video, last)

    @Test fun `with the setting off a share of only videos asks nothing and shares the checked originals`() = runBlocking {
        for (choice in listOf(null, ShareChoice.ORIGINAL, ShareChoice.WITHOUT_METADATA)) {
            val validator = Validator()
            val exporter = Exporter()
            val model = MediaShareViewModel(validator, exporter, ConfirmStore().apply { updateShareChoice(choice) })
            try {
                model.review(listOf(video, tile(4, MediaKind.VIDEO)))
                val ready = model.state.value as MediaShareState.Ready
                assertEquals(MediaShareMode.ORIGINAL, ready.mode, "$choice")
                assertEquals(listOf(listOf(video, tile(4, MediaKind.VIDEO))), validator.requests)
                assertEquals(MediaShareMode.ORIGINAL, model.claim(ready.id)?.mode)
                assertEquals(2, validator.requests.size)
                assertTrue(exporter.requests.isEmpty())
            } finally { model.dismiss() }
        }
    }

    @Test fun `with the setting off a mixed share without metadata cleans the photos and sends the videos as originals in order`() =
        runBlocking {
            val validator = Validator()
            val exporter = Exporter()
            val model = MediaShareViewModel(validator, exporter, ConfirmStore())
            try {
                model.review(mixed)
                assertEquals(MediaShareState.Review(mixed, offerRemember = true, videosKeepMetadata = true), model.state.value)
                model.confirm(MediaShareMode.PRIVATE)
                assertEquals(listOf(listOf(first.key, last.key)), exporter.requests)
                val ready = model.state.value as MediaShareState.Ready
                assertEquals(MediaShareMode.PRIVATE, ready.mode)
                assertEquals(mixed, ready.items)
                assertEquals(listOf(first.key, last.key), ready.copies.map { it.source })
                assertEquals(setOf(video.key), ready.originals)
                val claim = requireNotNull(model.claim(ready.id))
                assertEquals(listOf(mixed, listOf(video)), validator.requests)
                assertEquals(mixed, claim.items)
                assertEquals(setOf(video.key), claim.originals)
                assertEquals(listOf("copy:1", "copy:3"), claim.copies.map { it.uri })
            } finally { model.dismiss() }
        }

    @Test fun `with the setting off a remembered without metadata applies the same split without a question`() = runBlocking {
        val exporter = Exporter()
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore().apply { updateShareChoice(ShareChoice.WITHOUT_METADATA) })
        try {
            model.review(mixed)
            val ready = model.state.value as MediaShareState.Ready
            assertEquals(listOf(listOf(first.key, last.key)), exporter.requests)
            assertEquals(setOf(video.key), ready.originals)
            assertEquals(mixed, ready.items)
        } finally { model.dismiss() }
    }

    @Test fun `original shares every item unchanged whatever the setting`() = runBlocking {
        for (clean in listOf(false, true)) for (items in listOf(listOf(first), listOf(video), mixed)) {
            if (!clean && items == listOf(video)) continue
            val exporter = Exporter()
            val model = MediaShareViewModel(Validator(), exporter, ConfirmStore(cleanSharedVideos = clean))
            try {
                model.review(items)
                val review = model.state.value as MediaShareState.Review
                assertEquals(!clean && video in items, review.videosKeepMetadata, "$clean $items")
                model.confirm(MediaShareMode.ORIGINAL)
                val ready = model.state.value as MediaShareState.Ready
                assertEquals(MediaShareMode.ORIGINAL, ready.mode)
                assertEquals(items, model.claim(ready.id)?.items)
                assertTrue(exporter.requests.isEmpty())
            } finally { model.dismiss() }
        }
    }

    @Test fun `photos only are cleaned in one export whatever the setting`() = runBlocking {
        for (clean in listOf(false, true)) {
            val exporter = Exporter()
            val model = MediaShareViewModel(Validator(), exporter, ConfirmStore(cleanSharedVideos = clean))
            try {
                model.review(listOf(first, last)); model.confirm(MediaShareMode.PRIVATE)
                val ready = model.state.value as MediaShareState.Ready
                assertEquals(listOf(listOf(first.key, last.key)), exporter.requests)
                assertEquals(emptySet<MediaKey>(), ready.originals)
            } finally { model.dismiss() }
        }
    }

    @Test fun `with the setting on videos are asked about and cleaned after the photos at any size`() = runBlocking {
        val exporter = Exporter()
        val validator = Validator()
        val model = MediaShareViewModel(validator, exporter, ConfirmStore(cleanSharedVideos = true))
        try {
            model.review(listOf(video))
            assertEquals(MediaShareState.Review(listOf(video), offerRemember = true), model.state.value)
            model.confirm(MediaShareMode.PRIVATE)
            assertEquals(listOf(listOf(video.key)), exporter.requests)
            assertEquals(listOf("copy:2"), (model.state.value as MediaShareState.Ready).copies.map { it.uri })
            model.dismiss()

            model.review(mixed); model.confirm(MediaShareMode.PRIVATE)
            assertEquals(listOf(listOf(first.key, last.key), listOf(video.key)), exporter.requests.drop(1))
            val ready = model.state.value as MediaShareState.Ready
            assertEquals(listOf(first.key, video.key, last.key), ready.copies.map { it.source })
            assertEquals(emptySet<MediaKey>(), ready.originals)
            val claim = requireNotNull(model.claim(ready.id))
            assertEquals(emptySet<MediaKey>(), claim.originals)
            assertEquals(2, validator.requests.size)
        } finally { model.dismiss() }
    }

    @Test fun `with the setting on a remembered without metadata cleans the videos too`() = runBlocking {
        val exporter = Exporter()
        val store = ConfirmStore(cleanSharedVideos = true).apply { updateShareChoice(ShareChoice.WITHOUT_METADATA) }
        val model = MediaShareViewModel(Validator(), exporter, store)
        try {
            model.review(mixed)
            assertEquals(listOf(listOf(first.key, last.key), listOf(video.key)), exporter.requests)
            assertEquals(3, (model.state.value as MediaShareState.Ready).copies.size)
        } finally { model.dismiss() }
    }

    @Test fun `progress counts both exports and the button appears only while videos are cleaned`() = runBlocking {
        val exporter = Exporter().apply { gate[1] = CompletableDeferred() }
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore(cleanSharedVideos = true))
        try {
            model.review(mixed); model.confirm(MediaShareMode.PRIVATE)
            val stripping = model.state.value as MediaShareState.Stripping
            assertEquals(2 to 3, stripping.done to stripping.total)
            assertEquals(StripVideos.WITH_PHOTOS, stripping.videos)
            model.dismiss()

            exporter.gate[2] = CompletableDeferred()
            model.review(listOf(video)); model.confirm(MediaShareMode.PRIVATE)
            assertEquals(StripVideos.ONLY, (model.state.value as MediaShareState.Stripping).videos)
            model.dismiss()

            exporter.gate[3] = CompletableDeferred()
            model.review(listOf(first)); model.confirm(MediaShareMode.PRIVATE)
            assertEquals(StripVideos.NONE, (model.state.value as MediaShareState.Stripping).videos)
            model.shareVideosAsOriginal()
            assertTrue(model.state.value is MediaShareState.Stripping)
        } finally { model.dismiss() }
    }

    @Test fun `the button keeps the cleaned photos, sends videos as originals in order and ignores the late video result`() =
        runBlocking {
            val exporter = Exporter().apply { gate[1] = CompletableDeferred(); ignoresCancel = true }
            val validator = Validator()
            val model = MediaShareViewModel(validator, exporter, ConfirmStore(cleanSharedVideos = true))
            try {
                model.review(mixed); model.confirm(MediaShareMode.PRIVATE)
                model.shareVideosAsOriginal()
                val ready = model.state.value as MediaShareState.Ready
                assertEquals(MediaShareMode.PRIVATE, ready.mode)
                assertEquals(mixed, ready.items)
                assertEquals(listOf(first.key, last.key), ready.copies.map { it.source })
                assertEquals(setOf(video.key), ready.originals)
                assertTrue(exporter.cancelled.isEmpty() || exporter.cancelled == listOf(1))

                exporter.gate.getValue(1).complete(Unit)
                assertEquals(ready, model.state.value)
                model.shareVideosAsOriginal()
                assertEquals(ready, model.state.value)
                val claim = requireNotNull(model.claim(ready.id))
                assertEquals(listOf(mixed, listOf(video)), validator.requests)
                assertEquals(listOf("copy:1", "copy:3"), claim.copies.map { it.uri })
                assertEquals(setOf(video.key), claim.originals)
            } finally { model.dismiss() }
        }

    @Test fun `the button cancels the video export at once`() = runBlocking {
        val exporter = Exporter().apply { gate[1] = CompletableDeferred() }
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore(cleanSharedVideos = true))
        try {
            model.review(mixed); model.confirm(MediaShareMode.PRIVATE)
            model.shareVideosAsOriginal()
            assertEquals(listOf(1), exporter.cancelled)
            assertTrue(model.state.value is MediaShareState.Ready)
        } finally { model.dismiss() }
    }

    @Test fun `the button during the photos lets them finish and skips the video export`() = runBlocking {
        val exporter = Exporter().apply { gate[0] = CompletableDeferred() }
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore(cleanSharedVideos = true))
        try {
            model.review(mixed); model.confirm(MediaShareMode.PRIVATE)
            model.shareVideosAsOriginal()
            val stripping = model.state.value as MediaShareState.Stripping
            assertEquals(StripVideos.NONE, stripping.videos)
            assertEquals(2, stripping.total)
            assertTrue(exporter.cancelled.isEmpty())
            exporter.gate.getValue(0).complete(Unit)
            val ready = model.state.value as MediaShareState.Ready
            assertEquals(listOf(listOf(first.key, last.key)), exporter.requests)
            assertEquals(mixed, ready.items)
            assertEquals(listOf(first.key, last.key), ready.copies.map { it.source })
            assertEquals(setOf(video.key), ready.originals)
        } finally { model.dismiss() }
    }

    @Test fun `share original on a share of only videos sends checked originals`() = runBlocking {
        val exporter = Exporter().apply { gate[0] = CompletableDeferred() }
        val validator = Validator()
        val model = MediaShareViewModel(validator, exporter, ConfirmStore(cleanSharedVideos = true))
        try {
            model.review(listOf(video)); model.confirm(MediaShareMode.PRIVATE)
            model.shareVideosAsOriginal()
            val ready = model.state.value as MediaShareState.Ready
            assertEquals(MediaShareMode.ORIGINAL, ready.mode)
            assertEquals(listOf(0), exporter.cancelled)
            val claim = requireNotNull(model.claim(ready.id))
            assertEquals(MediaShareMode.ORIGINAL, claim.mode)
            assertEquals(listOf(video), claim.items)
            assertEquals(2, validator.requests.size)
        } finally { model.dismiss() }
    }

    @Test fun `the unlock ending after the button still ends the share`() = runBlocking {
        val unlocked = MutableStateFlow(true)
        val exporter = Exporter().apply { gate[1] = CompletableDeferred() }
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore(cleanSharedVideos = true))
        try {
            model.review(mixed, unlocked); model.confirm(MediaShareMode.PRIVATE)
            model.shareVideosAsOriginal()
            val ready = model.state.value as MediaShareState.Ready
            unlocked.value = false
            assertEquals(MediaShareState.Idle, model.state.value)
            assertNull(model.claim(ready.id))
        } finally { model.dismiss() }
    }

    @Test fun `an original video that became unavailable at claim time asks about the rest`() = runBlocking {
        val validator = Validator()
        val model = MediaShareViewModel(validator, Exporter(), ConfirmStore())
        try {
            model.review(mixed); model.confirm(MediaShareMode.PRIVATE)
            val ready = model.state.value as MediaShareState.Ready
            validator.rejected = setOf(video.key)
            assertNull(model.claim(ready.id))
            val partial = model.state.value as MediaShareState.Partial
            assertEquals(listOf(first, last), partial.result.readable)
            assertEquals(listOf(video), partial.result.rejected.map { it.item })
            model.confirm()
            val subset = model.state.value as MediaShareState.Ready
            assertEquals(MediaShareMode.PRIVATE, subset.mode)
            assertEquals(emptySet<MediaKey>(), subset.originals)
            assertEquals(listOf("copy:1", "copy:3"), model.claim(subset.id)?.copies?.map { it.uri })
            assertEquals(2, validator.requests.size)
        } finally { model.dismiss() }
    }

    @Test fun `a photo that cannot be cleaned is reported and never sent as its original`() = runBlocking {
        val exporter = Exporter().apply { failures = mapOf(first.key to PrivateShareFailure.VERIFY_FAILED) }
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore())
        try {
            model.review(mixed); model.confirm(MediaShareMode.PRIVATE)
            val partial = model.state.value as MediaShareState.Partial
            assertEquals(listOf(video, last), partial.result.readable)
            assertEquals(listOf(MediaShareFailure.METADATA_NOT_REMOVED), partial.result.rejected.map { it.reason })
            assertEquals(setOf(video.key), partial.originals)
            model.confirm()
            val ready = model.state.value as MediaShareState.Ready
            val claim = requireNotNull(model.claim(ready.id))
            assertEquals(listOf(video, last), claim.items)
            assertEquals(setOf(video.key), claim.originals)
            assertFalse(first.key in claim.originals)
        } finally { model.dismiss() }
    }

    private class Exporter : PrivateShareExporter {
        val requests = mutableListOf<List<MediaKey>>()
        val gate = mutableMapOf<Int, CompletableDeferred<Unit>>()
        val cancelled = mutableListOf<Int>()
        var ignoresCancel = false
        var failures = emptyMap<MediaKey, PrivateShareFailure>()
        override suspend fun export(sources: List<PrivateShareSource>, onProgress: (Int, Int) -> Unit): PrivateShareResult {
            val call = requests.size
            requests += sources.map { it.key }
            onProgress(0, sources.size)
            gate[call]?.let { pending ->
                try {
                    if (ignoresCancel) withContext(NonCancellable) { pending.await() } else pending.await()
                } catch (failure: CancellationException) {
                    cancelled += call
                    throw failure
                }
            }
            sources.indices.forEach { onProgress(it + 1, sources.size) }
            return PrivateShareResult(
                sources.filterNot { it.key in failures }.map { PrivateShareCopy(it.key, "copy:${it.key.mediaStoreId}", "image/jpeg") },
                failures.filterKeys { key -> sources.any { it.key == key } })
        }
        override fun available(copies: List<PrivateShareCopy>) = true
        override suspend fun cleanup() = Unit
        override suspend fun discard(copies: List<PrivateShareCopy>) = Unit
    }

    private class Validator : MediaShareValidator {
        val requests = mutableListOf<List<MediaTile>>()
        var rejected = emptySet<MediaKey>()
        override suspend fun validate(items: List<MediaTile>): MediaShareValidation {
            requests += items
            return MediaShareValidation(items.filterNot { it.key in rejected },
                items.filter { it.key in rejected }.map { MediaShareRejected(it, MediaShareFailure.UNAVAILABLE) })
        }
    }

    private fun tile(id: Long, kind: MediaKind) = MediaTile(requireNotNull(MediaKey.create("external_primary", kind, id).getOrNull()),
        "$id", if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4", 20, 20, 0, 1, 1, 1, 50L * 1024 * 1024)
}
