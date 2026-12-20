package com.mudlej.mjgallery.library

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaReadAuthority
import com.mudlej.mjgallery.domain.media.MediaReadContext
import com.mudlej.mjgallery.domain.media.MediaReadFailure
import com.mudlej.mjgallery.domain.media.MediaReadIdentity
import com.mudlej.mjgallery.domain.media.MediaReadPermit
import com.mudlej.mjgallery.domain.media.MediaTile
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaShareTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver get() = context.contentResolver
    private val token = UUID.randomUUID().toString().take(8)
    private val owned = mutableListOf<Uri>()
    private val permit = MediaReadPermit("volume-v1", 1)

    @After fun delete() {
        owned.asReversed().forEach { resolver.delete(it, null, null) }
    }

    @Test fun activeReadableItemIsValidatedOnceAndAllowed(): Unit = runBlocking {
        withImage { _, key ->
            val authority = FakeAuthority(permit.right(), permit.right())
            val validator = AndroidMediaShareValidator(context, authority, Dispatchers.IO)
            val tile = tile(key)
            val result = validator.validate(listOf(tile, tile.copy(displayName = "duplicate")))
            assertEquals(listOf(tile), result.readable)
            assertTrue(result.rejected.isEmpty())
            assertEquals(2, authority.calls.size)
            assertEquals(MediaReadIdentity(key, tile.generationModified, tile.size), authority.calls.first())
        }
    }

    @Test fun nonActiveTileIsRefusedWithoutConsultingAuthorityOrOpeningItsFile(): Unit = runBlocking {
        withImage { _, key ->
            val authority = FakeAuthority()
            val tile = tile(key, readContext = MediaReadContext.TRASH)
            val result = AndroidMediaShareValidator(context, authority, Dispatchers.IO).validate(listOf(tile))
            assertTrue(result.readable.isEmpty())
            assertEquals(listOf(MediaShareRejected(tile, MediaShareFailure.UNAVAILABLE)), result.rejected)
            assertTrue(authority.calls.isEmpty())
        }
    }

    @Test fun authorityRefusalMapsChangedAndUnavailableToTypedReasons(): Unit = runBlocking {
        withImage { _, key ->
            val tile = tile(key)
            val changed = AndroidMediaShareValidator(context, FakeAuthority(MediaReadFailure.CHANGED.left()), Dispatchers.IO)
                .validate(listOf(tile))
            assertEquals(listOf(MediaShareRejected(tile, MediaShareFailure.CHANGED)), changed.rejected)
            assertTrue(changed.readable.isEmpty())
            for (failure in listOf(MediaReadFailure.UNAVAILABLE, MediaReadFailure.TEMPORARY)) {
                val refused = AndroidMediaShareValidator(context, FakeAuthority(failure.left()), Dispatchers.IO)
                    .validate(listOf(tile))
                assertEquals(listOf(MediaShareRejected(tile, MediaShareFailure.UNAVAILABLE)), refused.rejected)
                assertTrue(refused.readable.isEmpty())
            }
        }
    }

    @Test fun unreadableFileIsRefusedWithoutRecheckingAuthority(): Unit = runBlocking {
        val tile = tile(key(id = Long.MAX_VALUE))
        val authority = FakeAuthority(permit.right(), permit.right())
        val result = AndroidMediaShareValidator(context, authority, Dispatchers.IO).validate(listOf(tile))
        assertTrue(result.readable.isEmpty())
        assertEquals(listOf(MediaShareRejected(tile, MediaShareFailure.UNREADABLE)), result.rejected)
        assertEquals(1, authority.calls.size)
    }

    @Test fun itemChangedBetweenPermitAndPostOpenRecheckIsRefused(): Unit = runBlocking {
        withImage { _, key ->
            val tile = tile(key)
            val authority = FakeAuthority(permit.right(), MediaReadPermit("volume-v2", 2).right())
            val result = AndroidMediaShareValidator(context, authority, Dispatchers.IO).validate(listOf(tile))
            assertTrue(result.readable.isEmpty())
            assertEquals(listOf(MediaShareRejected(tile, MediaShareFailure.CHANGED)), result.rejected)
            assertEquals(2, authority.calls.size)
        }
    }

    @Test fun refusedItemsNeverEnterAPayloadOrShareIntent(): Unit = runBlocking {
        withImage { uri, key ->
            val allowed = tile(key)
            val trash = tile(key(id = ContentUris.parseId(uri) + 1), readContext = MediaReadContext.TRASH)
            val refused = tile(key(id = 99_999_999L))
            val authority = FakeAuthority(permit.right(), permit.right(), MediaReadFailure.UNAVAILABLE.left())
            val validation = AndroidMediaShareValidator(context, authority, Dispatchers.IO)
                .validate(listOf(allowed, trash, refused))
            assertEquals(listOf(allowed), validation.readable)
            assertEquals(setOf(
                MediaShareRejected(trash, MediaShareFailure.UNAVAILABLE),
                MediaShareRejected(refused, MediaShareFailure.UNAVAILABLE),
            ), validation.rejected.toSet())
            val intent = mediaShareIntent(MediaSharePayload.original(validation.readable))
            assertEquals(listOf(allowed.key.shareUri()), streams(intent))
            assertEquals(listOf(allowed.key.shareUri()), clip(intent))
            assertTrue(trash.key.shareUri() !in clip(intent))
            assertTrue(refused.key.shareUri() !in clip(intent))
        }
    }

    @Test fun mixedPayloadPrefersCopiesAndKeepsOnlyAllowedOriginalsInOrder() {
        val cleanedKey = key(id = 7)
        val videoKey = key(kind = MediaKind.VIDEO, id = 9)
        val copy = Uri.parse("content://com.mudlej.mjgallery.privateshare/copies/7")
        val items = listOf(tile(cleanedKey), tile(videoKey, "video/mp4"))
        val payload = MediaSharePayload.mixed(items, mapOf(cleanedKey to (copy to "image/jpeg")),
            setOf(cleanedKey, videoKey))
        assertEquals(listOf(copy, videoKey.shareUri()), payload.uris)
        assertEquals(listOf("image/jpeg", "video/mp4"), payload.mimeTypes)
        assertTrue(cleanedKey.shareUri() !in payload.uris)
    }

    @Test fun mixedPayloadRefusesAnItemWithNeitherCopyNorAllowedOriginal() {
        val item = tile(key(id = 7))
        assertThrows(IllegalArgumentException::class.java) {
            MediaSharePayload.mixed(listOf(item), emptyMap(), emptySet())
        }
        assertThrows(IllegalArgumentException::class.java) {
            MediaSharePayload.mixed(emptyList(), emptyMap(), emptySet())
        }
    }

    @Test fun singleItemIntentCarriesOneGrantedStreamAndMatchingClip() {
        val key = key(id = 5)
        val payload = MediaSharePayload.original(listOf(tile(key)))
        val intent = mediaShareIntent(payload)
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("image/jpeg", intent.type)
        assertEquals(listOf(key.shareUri()), streams(intent))
        assertEquals(listOf(key.shareUri()), clip(intent))
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    @Test fun multipleItemIntentCarriesEveryUriInOrderWithAReadOnlyGrant() {
        val imageKey = key(id = 5)
        val videoKey = key(kind = MediaKind.VIDEO, id = 6)
        val copy = Uri.parse("content://com.mudlej.mjgallery.privateshare/copies/5")
        val items = listOf(tile(imageKey), tile(videoKey, "video/mp4"))
        val payload = MediaSharePayload.mixed(items, mapOf(imageKey to (copy to "image/jpeg")), setOf(videoKey))
        val intent = mediaShareIntent(payload)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, intent.action)
        assertEquals("*/*", intent.type)
        assertEquals(listOf(copy, videoKey.shareUri()), streams(intent))
        assertEquals(listOf(copy, videoKey.shareUri()), clip(intent))
        assertTrue(imageKey.shareUri() !in streams(intent))
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals(0, intent.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    private inline fun <T> withImage(block: (Uri, MediaKey) -> T): T {
        val stamp = "$token-${System.nanoTime()}"
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "mj-share-$stamp.png")
                put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
                put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/mj-share-test-$token/")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            })).also(owned::add)
        val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
        try {
            resolver.openOutputStream(uri, "wt")!!.use { output -> bitmap.compress(Bitmap.CompressFormat.PNG, 100, output) }
        } finally {
            bitmap.recycle()
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return block(uri, key(id = ContentUris.parseId(uri)))
    }

    private fun key(volume: String = MediaStore.VOLUME_EXTERNAL_PRIMARY, kind: MediaKind = MediaKind.IMAGE, id: Long) =
        requireNotNull(MediaKey.create(volume, kind, id).getOrNull())

    private fun tile(key: MediaKey, mimeType: String = "image/jpeg", readContext: MediaReadContext = MediaReadContext.ACTIVE) =
        MediaTile(key, "share.jpg", mimeType, 2, 2, 0, 0, 0, 1, 1, readContext)

    @Suppress("DEPRECATION")
    private fun streams(intent: Intent): List<Uri> = when (intent.action) {
        Intent.ACTION_SEND -> listOfNotNull(intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
        else -> emptyList()
    }

    private fun clip(intent: Intent): List<Uri> = intent.clipData!!.let { clip ->
        (0 until clip.itemCount).map { clip.getItemAt(it).uri }
    }

    private class FakeAuthority(vararg answers: Either<MediaReadFailure, MediaReadPermit>) : MediaReadAuthority {
        val calls = mutableListOf<MediaReadIdentity>()
        private val pending = ArrayDeque(answers.toList())

        override fun volumeVersion(volumeName: String) = "volume-v1"

        override suspend fun authorize(source: MediaReadIdentity): Either<MediaReadFailure, MediaReadPermit> {
            calls += source
            return if (pending.isEmpty()) MediaReadPermit("volume-v1", 1).right() else pending.removeFirst()
        }

        override fun observe(source: MediaReadIdentity): Flow<MediaReadPermit?> = emptyFlow()
    }
}
