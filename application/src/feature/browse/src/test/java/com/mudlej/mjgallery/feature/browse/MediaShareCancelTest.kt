package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MediaShareLaunchFailure
import com.mudlej.mjgallery.library.MediaShareValidation
import com.mudlej.mjgallery.library.MediaShareValidator
import com.mudlej.mjgallery.media.privacy.PrivateShareCopy
import com.mudlej.mjgallery.media.privacy.PrivateShareExporter
import com.mudlej.mjgallery.media.privacy.PrivateShareFailure
import com.mudlej.mjgallery.media.privacy.PrivateShareResult
import com.mudlej.mjgallery.media.privacy.PrivateShareSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MediaShareCancelTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }
    private val photo = tile(1, MediaKind.IMAGE)
    private val other = tile(2, MediaKind.IMAGE)
    private val video = tile(3, MediaKind.VIDEO)

    @Test fun `cancelling during video cleaning removes the photo copies at once`() = runBlocking {
        val exporter = Exporter().apply { gate[1] = CompletableDeferred() }
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore(cleanSharedVideos = true))
        try {
            model.review(listOf(photo, video)); model.confirm(MediaShareMode.PRIVATE)
            assertTrue(model.state.value is MediaShareState.Stripping)
            model.dismiss()
            assertEquals(MediaShareState.Idle, model.state.value)
            assertEquals(listOf(photo.key), exporter.discarded.map { it.source })
        } finally { model.dismiss() }
    }

    @Test fun `the unlock ending during video cleaning removes the photo copies at once`() = runBlocking {
        val unlocked = MutableStateFlow(true)
        val exporter = Exporter().apply { gate[1] = CompletableDeferred() }
        val model = MediaShareViewModel(Validator(), exporter, ConfirmStore(cleanSharedVideos = true))
        try {
            model.review(listOf(photo, video), unlocked); model.confirm(MediaShareMode.PRIVATE)
            assertTrue(model.state.value is MediaShareState.Stripping)
            unlocked.value = false
            assertEquals(MediaShareState.Idle, model.state.value)
            assertEquals(listOf(photo.key), exporter.discarded.map { it.source })
        } finally { model.dismiss() }
    }

    @Test fun `cancelling a partial or failed private share removes its copies at once`() = runBlocking {
        val failed = Exporter().apply { failures = setOf(other.key) }
        val model = MediaShareViewModel(Validator(), failed, ConfirmStore())
        try {
            model.review(listOf(photo, other)); model.confirm(MediaShareMode.PRIVATE)
            assertTrue(model.state.value is MediaShareState.Partial)
            model.dismiss()
            assertEquals(listOf(photo.key), failed.discarded.map { it.source })

            model.review(listOf(photo)); model.confirm(MediaShareMode.PRIVATE)
            val claim = requireNotNull(model.claim((model.state.value as MediaShareState.Ready).id))
            model.launchFailed(claim, MediaShareLaunchFailure.NO_HANDLER)
            assertTrue(model.state.value is MediaShareState.LaunchFailed)
            model.dismiss()
            assertEquals(listOf(photo.key, photo.key), failed.discarded.map { it.source })
        } finally { model.dismiss() }
    }

    private class Exporter : PrivateShareExporter {
        val gate = mutableMapOf<Int, CompletableDeferred<Unit>>()
        val discarded = mutableListOf<PrivateShareCopy>()
        var failures = emptySet<MediaKey>()
        private var calls = 0
        override suspend fun export(sources: List<PrivateShareSource>, onProgress: (Int, Int) -> Unit): PrivateShareResult {
            val call = calls++
            onProgress(0, sources.size)
            gate[call]?.await()
            sources.indices.forEach { onProgress(it + 1, sources.size) }
            return PrivateShareResult(
                sources.filterNot { it.key in failures }.map { PrivateShareCopy(it.key, "copy:${it.key.mediaStoreId}", "image/jpeg") },
                sources.filter { it.key in failures }.associate { it.key to PrivateShareFailure.VERIFY_FAILED })
        }
        override fun available(copies: List<PrivateShareCopy>) = true
        override suspend fun cleanup() = Unit
        override suspend fun discard(copies: List<PrivateShareCopy>) { discarded += copies }
    }

    private class Validator : MediaShareValidator {
        override suspend fun validate(items: List<MediaTile>) = MediaShareValidation(items, emptyList())
    }

    private fun tile(id: Long, kind: MediaKind) = MediaTile(requireNotNull(MediaKey.create("external_primary", kind, id).getOrNull()),
        "$id", if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4", 20, 20, 0, 1, 1, 1, 50L * 1024 * 1024)
}
