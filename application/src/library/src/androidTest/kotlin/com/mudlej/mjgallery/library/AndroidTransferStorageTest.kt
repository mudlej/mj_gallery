package com.mudlej.mjgallery.library

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.Either
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import com.mudlej.mjgallery.library.db.TransferItemEntity
import java.io.ByteArrayOutputStream
import java.io.FileOutputStream
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AndroidTransferStorageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver get() = context.contentResolver
    private val token = UUID.randomUUID().toString()
    private val target = FolderId("external_primary", "Pictures/mj-transfer-test-$token/Target/")
    private val uris = mutableListOf<Uri>()
    private lateinit var fixture: LibraryCoordinatorFixture
    private lateinit var storage: AndroidTransferStorage
    private lateinit var source: Uri
    private lateinit var bytes: ByteArray
    private lateinit var item: TransferItemEntity
    private val card = MediaStore.getExternalVolumeNames(context).firstOrNull { it != MediaStore.VOLUME_EXTERNAL_PRIMARY }

    @Before fun setup() = runBlocking {
        fixture = LibraryCoordinatorFixture()
        fixture.volumes.names = setOf(target.volumeName) + listOfNotNull(card)
        val media = AndroidMediaStoreGateway(context, Dispatchers.IO, fixture.database.captureDateDao())
        val authority = MutationAuthority(fixture.database, fixture.permission, fixture.volumes, media, fixture.gates)
        storage = AndroidTransferStorage(context, authority, media, fixture.volumes, fixture.permission,
            fixture.gates, fixture.database, Dispatchers.IO, object : DiagnosticSink {
                override fun record(event: DiagnosticEvent) = Unit
            })
        bytes = ByteArrayOutputStream().use { output ->
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(0xff336699.toInt())
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
                output.toByteArray()
            } finally { bitmap.recycle() }
        }
        source = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(target.volumeName), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "original.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/mj-transfer-test-$token/Source/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        })).also(uris::add)
        write(source, bytes)
        resolver.update(source, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        LibraryCoordinator(fixture.permission, fixture.volumes, media, FakeInvalidations(), fixture.database.libraryDao(),
            fixture.gates).refreshForTest()
        val key = key(target.volumeName, MediaKind.IMAGE, ContentUris.parseId(source))
        val actual = checkNotNull(storage.source(key).getOrNull())
        item = TransferItemEntity(token, 0, key.volumeName, key.kind.name, key.mediaStoreId, actual.version,
            actual.row.generationModified, actual.row.generationAdded, actual.row.size, actual.row.dateAdded,
            actual.row.relativePath!!, actual.row.displayName, actual.row.mimeType, actual.row.dateTakenMillis)
    }

    @After fun close() {
        try {
            for (uri in uris.asReversed()) try {
                resolver.delete(uri, Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                })
            } catch (_: SecurityException) {
            }
        } finally { fixture.close() }
    }

    @Test fun aCopyIsDatedByTheSourcesFileDateNotTheZoneGuess() = runBlocking { copyKeepsTheSourceDate(target) }

    @Test fun aCopyToAnotherVolumeIsDatedByTheSourcesFileDate() = runBlocking {
        assumeTrue("no second storage volume", card != null)
        copyKeepsTheSourceDate(FolderId(card!!, "Pictures/mj-transfer-test-$token/Target/"))
    }

    private suspend fun copyKeepsTheSourceDate(destination: FolderId) {
        val wall = 1_593_824_400_000L
        val modified = checkNotNull(resolver.query(source, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED), null, null, null)
            ?.use { if (it.moveToFirst()) it.getLong(0) else null })
        fixture.database.captureDateDao().upsert(listOf(CaptureDateEntity(item.sourceVolume, MediaKind.IMAGE, item.sourceId,
            modified, bytes.size.toLong(), wall, false, -4 * 3_600)))
        val published = copied(destination)
        val output = checkNotNull(published.outputId)
        val instant = fixture.database.openHelper.readableDatabase.query(
            "SELECT timelineInstant FROM media_item WHERE volumeName = ? AND mediaStoreId = ?", arrayOf<Any?>(destination.volumeName, output),
        ).use { assertTrue(it.moveToFirst()); it.getLong(0) }
        assertEquals(wall, instant)
        assertEquals(wall, fixture.database.captureDateDao().find(destination.volumeName, MediaKind.IMAGE, output)?.localMillis)
    }

    @Test fun sameLengthCorruptionOfPublishedCopyFailsRemovalVerification() = runBlocking {
        val published = copied()
        val corrupt = bytes.copyOf().also { it[it.lastIndex] = (it.last().toInt() xor 1).toByte() }
        write(Uri.parse(published.outputUri), corrupt)
        assertEquals(Either.Left(TransferFailure.VERIFY), storage.verifyRemoval(published, target))
        assertSourceIntact()
    }

    @Test fun truncatedPublishedCopyFailsRemovalVerification() = runBlocking {
        val published = copied()
        write(Uri.parse(published.outputUri), bytes.copyOf(bytes.size / 2))
        assertEquals(Either.Left(TransferFailure.VERIFY), storage.verifyRemoval(published, target))
        assertSourceIntact()
    }

    @Test fun cancelledCopyStopsBeforeWritingAndKeepsTheOriginal() = runBlocking {
        val output = checkNotNull(storage.create(item, target).getOrNull()).also { uris += Uri.parse(it.uri) }
        assertEquals(Either.Left(TransferFailure.CANCELLED), storage.copy(item, output) { true })
        assertSourceIntact()
    }

    @Test fun missingDestinationAfterVerificationPreventsSourceDeletion() = runBlocking {
        refusesLateChange { resolver.delete(it, null, null) }
    }

    @Test fun truncatedDestinationAfterVerificationPreventsSourceDeletion() = runBlocking {
        refusesLateChange { write(it, bytes.copyOf(bytes.size / 2)) }
    }

    @Test fun renamedDestinationAfterVerificationPreventsSourceDeletion() = runBlocking {
        refusesLateChange { resolver.update(it, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "changed.png")
        }, null, null) }
    }

    @Test fun relocatedDestinationAfterVerificationPreventsSourceDeletion() = runBlocking {
        refusesLateChange { resolver.update(it, ContentValues().apply {
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/mj-transfer-test-$token/Elsewhere/")
        }, null, null) }
    }

    @Test fun pendingDestinationAfterVerificationPreventsSourceDeletion() = runBlocking {
        refusesLateChange { resolver.update(it, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }, null, null) }
    }

    @Test fun trashedDestinationAfterVerificationPreventsSourceDeletion() = runBlocking {
        refusesLateChange { resolver.update(it, ContentValues().apply {
            put(MediaStore.MediaColumns.IS_TRASHED, 1)
        }, null, null) }
    }

    private suspend fun refusesLateChange(change: (Uri) -> Unit) {
        val published = copied()
        val generation = checkNotNull(storage.verifyRemoval(published, target).getOrNull())
        change(Uri.parse(published.outputUri))
        val result = withTimeout(5000) { storage.removeSource(published.copy(sourceGeneration = generation), target) }
        assertEquals(Either.Left(TransferFailure.VERIFY), result)
        assertSourceIntact()
    }

    private suspend fun copied(target: FolderId = this.target): TransferItemEntity {
        val output = checkNotNull(storage.create(item, target).getOrNull()).also { uris += Uri.parse(it.uri) }
        val digest = checkNotNull(storage.copy(item, output) { false }.getOrNull())
        val verified = item.copy(outputUri = output.uri, outputId = output.key.mediaStoreId, outputVersion = output.version,
            bytes = digest.bytes, digest = digest.hash)
        val published = checkNotNull(storage.publish(verified, target).getOrNull())
        assertArrayEquals(bytes, resolver.openInputStream(Uri.parse(output.uri))!!.use { it.readBytes() })
        return verified.copy(phase = "COPIED", outputName = published.displayName, outputGeneration = published.generationModified)
    }

    private fun write(uri: Uri, value: ByteArray) {
        resolver.openFileDescriptor(uri, "wt")!!.use { descriptor ->
            FileOutputStream(descriptor.fileDescriptor).use { output ->
                output.write(value)
                output.flush()
                output.fd.sync()
            }
        }
    }

    private fun assertSourceIntact() = assertArrayEquals(bytes, resolver.openInputStream(source)!!.use { it.readBytes() })
}
