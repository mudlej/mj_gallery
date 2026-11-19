package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MediaShareRejected
import com.mudlej.mjgallery.library.MediaShareFailure
import com.mudlej.mjgallery.library.MediaShareValidation
import com.mudlej.mjgallery.library.MediaShareValidator
import com.mudlej.mjgallery.media.privacy.PrivateShareCopy
import com.mudlej.mjgallery.media.privacy.PrivateShareExporter
import com.mudlej.mjgallery.media.privacy.PrivateShareFailure
import com.mudlej.mjgallery.media.privacy.PrivateShareResult
import com.mudlej.mjgallery.media.privacy.PrivateShareSource
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.ShareChoice
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MediaShareRememberTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }
    private val photo = tile(1, MediaKind.IMAGE, 40L * 1024 * 1024, "image/jpeg")
    private val gif = tile(2, MediaKind.IMAGE, 30L * 1024 * 1024, "image/gif")
    private val smallVideo = tile(3, MediaKind.VIDEO, 5L * 1024 * 1024 - 1, "video/mp4")
    private val bigVideo = tile(4, MediaKind.VIDEO, 5L * 1024 * 1024, "video/mp4")
    private val unknownSizeVideo = tile(5, MediaKind.VIDEO, 0, "video/mp4")
    private val raw = tile(6, MediaKind.IMAGE, 20L * 1024 * 1024, "image/x-adobe-dng")

    @Test fun `the box is offered only when every item is an image or a video under 5 MB`() {
        assertTrue(shareChoiceApplies(listOf(photo, gif, smallVideo)))
        assertFalse(shareChoiceApplies(listOf(photo, bigVideo)))
        assertFalse(shareChoiceApplies(listOf(unknownSizeVideo)))
        assertFalse(shareChoiceApplies(emptyList()))
        val model = MediaShareViewModel(Validator(), Exporter(), ConfirmStore())
        try {
            model.review(listOf(photo, smallVideo))
            assertTrue((model.state.value as MediaShareState.Review).offerRemember)
            model.dismiss()
            model.review(listOf(photo, bigVideo))
            assertFalse((model.state.value as MediaShareState.Review).offerRemember)
            model.setRemember(true)
            assertFalse((model.state.value as MediaShareState.Review).remember)
        } finally { model.dismiss() }
    }

    @Test fun `a ticked box stores the picked mode and an unticked one stores nothing`() = runBlocking {
        val store = ConfirmStore()
        val model = MediaShareViewModel(Validator(), Exporter(), store)
        try {
            model.review(listOf(photo)); model.setRemember(true); model.setRemember(false)
            model.confirm(MediaShareMode.PRIVATE)
            assertNull(store.choice())
            model.dismiss()

            model.review(listOf(gif)); model.setRemember(true)
            model.confirm(MediaShareMode.PRIVATE)
            assertEquals(ShareChoice.WITHOUT_METADATA, store.choice())
        } finally { model.dismiss() }
    }

    @Test fun `a remembered mode skips the review and still checks access`() = runBlocking {
        val store = ConfirmStore().apply { updateShareChoice(ShareChoice.ORIGINAL) }
        val validator = Validator().apply { rejected = setOf(gif.key) }
        val model = MediaShareViewModel(validator, Exporter(), store)
        try {
            model.review(listOf(photo, gif, smallVideo))
            val partial = model.state.value as MediaShareState.Partial
            assertEquals(MediaShareMode.ORIGINAL, partial.mode)
            assertEquals(1, validator.calls)
            model.dismiss()

            store.updateShareChoice(ShareChoice.WITHOUT_METADATA)
            validator.rejected = emptySet()
            model.review(listOf(photo))
            val ready = model.state.value as MediaShareState.Ready
            assertEquals(MediaShareMode.PRIVATE, ready.mode)
            assertEquals(listOf("copy:1"), model.claim(ready.id)?.copies?.map { it.uri })
        } finally { model.dismiss() }
    }

    @Test fun `a big video still asks and nothing is stored for it`() = runBlocking {
        val store = ConfirmStore().apply { updateShareChoice(ShareChoice.ORIGINAL) }
        val validator = Validator()
        val model = MediaShareViewModel(validator, Exporter(), store)
        try {
            model.review(listOf(photo, bigVideo))
            val review = model.state.value as MediaShareState.Review
            assertFalse(review.offerRemember)
            assertEquals(0, validator.calls)
            model.setRemember(true)
            model.confirm(MediaShareMode.PRIVATE)
            assertEquals(ShareChoice.ORIGINAL, store.choice())
        } finally { model.dismiss() }
    }

    @Test fun `a video of unknown size still asks under a remembered choice`() = runBlocking {
        val store = ConfirmStore().apply { updateShareChoice(ShareChoice.ORIGINAL) }
        val validator = Validator()
        val model = MediaShareViewModel(validator, Exporter(), store)
        try {
            model.review(listOf(unknownSizeVideo))
            assertEquals(MediaShareState.Review(listOf(unknownSizeVideo), offerRemember = false), model.state.value)
            assertEquals(0, validator.calls)
        } finally { model.dismiss() }
    }

    @Test fun `a review never starts a share without an explicit mode`() = runBlocking {
        val exporter = Exporter().apply { failures = mapOf(gif.key to PrivateShareFailure.STRIP_FAILED) }
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore())
        try {
            model.review(listOf(photo, gif)); model.confirm(MediaShareMode.PRIVATE)
            assertTrue(model.state.value is MediaShareState.Partial)
            exporter.live = false
            model.confirm(); model.confirm()
            assertEquals(MediaShareState.Review(listOf(photo), offerRemember = true), model.state.value)
            model.dismiss(); model.review(listOf(photo)); model.confirm()
            assertEquals(MediaShareState.Review(listOf(photo), offerRemember = true), model.state.value)
        } finally { model.dismiss() }
    }

    @Test fun `a remembered without metadata asks again for a format that cannot be cleaned`() = runBlocking {
        val store = ConfirmStore().apply { updateShareChoice(ShareChoice.WITHOUT_METADATA) }
        val exporter = Exporter().apply { failures = mapOf(raw.key to PrivateShareFailure.UNSUPPORTED_FORMAT) }
        val model = MediaShareViewModel(Validator(), exporter, store)
        try {
            model.review(listOf(raw))
            assertEquals(MediaShareState.Review(listOf(raw), unsupported = 1), model.state.value)
            model.confirm(MediaShareMode.PRIVATE)
            assertTrue(model.state.value is MediaShareState.Review)
            model.confirm(MediaShareMode.ORIGINAL)
            val ready = model.state.value as MediaShareState.Ready
            assertEquals(MediaShareMode.ORIGINAL, ready.mode)
            assertEquals(MediaShareMode.ORIGINAL, model.claim(ready.id)?.mode)
            assertEquals(ShareChoice.WITHOUT_METADATA, store.choice())

            model.review(listOf(photo, raw))
            val review = model.state.value as MediaShareState.Review
            assertEquals(1, review.unsupported)
            assertFalse(review.offerRemember)
            model.confirm(MediaShareMode.PRIVATE)
            val partial = model.state.value as MediaShareState.Partial
            assertEquals(listOf(photo), partial.result.readable)
            assertEquals(listOf(MediaShareFailure.METADATA_NOT_REMOVED), partial.result.rejected.map { it.reason })
            assertEquals(2, exporter.exports)
            model.confirm()
            val cleaned = model.state.value as MediaShareState.Ready
            assertEquals(listOf("copy:1"), model.claim(cleaned.id)?.copies?.map { it.uri })
        } finally { model.dismiss() }
    }

    @Test fun `an explicit without metadata asks again only when nothing could be cleaned`() = runBlocking {
        val exporter = Exporter().apply { failures = mapOf(raw.key to PrivateShareFailure.UNSUPPORTED_FORMAT) }
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore())
        try {
            model.review(listOf(raw)); model.confirm(MediaShareMode.PRIVATE)
            assertEquals(MediaShareState.Review(listOf(raw), unsupported = 1), model.state.value)
            model.dismiss()
            model.review(listOf(photo, raw)); model.confirm(MediaShareMode.PRIVATE)
            assertEquals(listOf(photo), (model.state.value as MediaShareState.Partial).result.readable)
        } finally { model.dismiss() }
    }

    @Test fun `a remembered locked share still ends with the unlock`() = runBlocking {
        val store = ConfirmStore().apply { updateShareChoice(ShareChoice.ORIGINAL) }
        val unlocked = MutableStateFlow(true)
        val model = MediaShareViewModel(Validator(), Exporter(), store)
        try {
            model.review(listOf(photo), unlocked)
            assertTrue(model.state.value is MediaShareState.Ready)
            unlocked.value = false
            assertEquals(MediaShareState.Idle, model.state.value)
        } finally { model.dismiss() }
    }

    private fun ConfirmStore.choice() = (state.value as PreferenceLoadState.Ready).preferences.shareChoice

    private class Exporter : PrivateShareExporter {
        var failures = emptyMap<MediaKey, PrivateShareFailure>()
        var live = true
        var exports = 0
        override suspend fun export(sources: List<PrivateShareSource>, onProgress: (Int, Int) -> Unit): PrivateShareResult {
            exports++
            return PrivateShareResult(sources.filterNot { it.key in failures }.map { PrivateShareCopy(it.key, "copy:${it.key.mediaStoreId}", "image/jpeg") },
                failures.filterKeys { key -> sources.any { it.key == key } })
        }
        override fun available(copies: List<PrivateShareCopy>) = live
        override suspend fun cleanup() = Unit
    }

    private class Validator : MediaShareValidator {
        var rejected = emptySet<MediaKey>()
        var calls = 0
        override suspend fun validate(items: List<MediaTile>): MediaShareValidation {
            calls++
            return MediaShareValidation(items.filterNot { it.key in rejected },
                items.filter { it.key in rejected }.map { MediaShareRejected(it, MediaShareFailure.UNAVAILABLE) })
        }
    }

    private fun tile(id: Long, kind: MediaKind, size: Long, mime: String) =
        MediaTile(requireNotNull(MediaKey.create("external_primary", kind, id).getOrNull()), "$id", mime, 20, 20, 0, 1, 1, 1, size)
}
