package com.mudlej.mjgallery.library

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.Either
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.db.EditCommitEntity
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditCommitFrameDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver get() = context.contentResolver
    private val token = UUID.randomUUID().toString().take(8)
    private val folder = "Movies/mj-edit-frame-$token/"
    private val owned = mutableListOf<Uri>()
    private val scopes = mutableListOf<CoroutineScope>()
    private lateinit var fixture: LibraryCoordinatorFixture
    private lateinit var media: AndroidMediaStoreGateway
    private lateinit var storage: AndroidEditStorage
    private val diagnostics = object : DiagnosticSink { override fun record(event: DiagnosticEvent) = Unit }
    private val pending = Bundle().apply {
        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
    }
    private val images = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    @Before fun setup() {
        fixture = LibraryCoordinatorFixture()
        fixture.volumes.names = setOf(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        media = AndroidMediaStoreGateway(context, Dispatchers.IO, fixture.database.captureDateDao())
        val authority = MutationAuthority(fixture.database, fixture.permission, fixture.volumes, media, fixture.gates)
        storage = AndroidEditStorage(context, authority, media, fixture.volumes, fixture.permission, fixture.gates, fixture.database,
            Dispatchers.IO)
    }

    @After fun close() {
        scopes.forEach { it.cancel() }
        try {
            for (uri in owned.asReversed()) try { resolver.delete(uri, pending) } catch (_: SecurityException) {}
        } finally {
            File(context.noBackupFilesDir, "edit-commit").deleteRecursively()
            fixture.close()
        }
    }

    private fun coordinator() = RoomEditCommitCoordinator(RoomEditJournal(fixture.database), storage, MediaOperationAdmission(),
        Dispatchers.IO, diagnostics).also { it.start(CoroutineScope(SupervisorJob() + Dispatchers.IO).also(scopes::add)) }

    private fun frame(color: Int): ByteArray {
        val file = File(context.cacheDir, "frame-$token-$color.jpg")
        val bitmap = Bitmap.createBitmap(64, 36, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            FileOutputStream(file).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
        } finally { bitmap.recycle() }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2020:07:04 01:00:04")
            setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, "567")
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+03:00")
            saveAttributes()
        }
        return file.readBytes().also { file.delete() }
    }

    private suspend fun video(): MediaTile {
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "mj-edit-clip-$token.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            put(MediaStore.MediaColumns.DATE_TAKEN, CAPTURED - 4_567)
        })).also(owned::add)
        resolver.openFileDescriptor(uri, "wt")!!.use { FileOutputStream(it.fileDescriptor).use { out -> out.write(ByteArray(40_000) { i -> (i % 251).toByte() }) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        LibraryCoordinator(fixture.permission, fixture.volumes, media, FakeInvalidations(), fixture.database.libraryDao(), fixture.gates)
            .refreshForTest()
        val key = MediaKey.create(MediaStore.VOLUME_EXTERNAL_PRIMARY, MediaKind.VIDEO, ContentUris.parseId(uri)).getOrNull()!!
        val row = checkNotNull((media.queryExact(key) as Either.Right).value)
        return MediaTile(key, row.displayName, row.mimeType, row.width, row.height, row.durationMillis, row.timelineInstant, row.dateAdded,
            row.generationModified, row.size)
    }

    private fun staged(bytes: ByteArray) = File(context.noBackupFilesDir, "edit-staging/$token-${UUID.randomUUID()}")
        .apply { parentFile!!.mkdirs(); writeBytes(bytes) }

    private fun request(subject: EditSubject, bytes: ByteArray) = EditCommitRequest(subject, EditCommitMode.SAVE_COPY, staged(bytes),
        "image/jpeg", "jpg", bytes.size.toLong(), sha(bytes), EditMetadataPolicy.KEEP, EditFrameOutput(NAME.format(token), CAPTURED))

    private suspend fun finished(coordinator: RoomEditCommitCoordinator, id: OperationId): EditCommit = withTimeout(30_000) {
        coordinator.observe(id).first { it != null && it.terminal }!!
    }

    private fun columns(uri: Uri): List<String?> = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.DATE_TAKEN,
        MediaStore.MediaColumns.MIME_TYPE), pending, null)!!.use { assertTrue(it.moveToFirst()); (0..4).map(it::getString) }

    private suspend fun assertPhoto(done: EditCommit, bytes: ByteArray) {
        assertEquals(done.failure?.name, EditCommitPhase.DONE, done.phase)
        val result = checkNotNull(done.result)
        assertEquals(MediaKind.IMAGE, result.kind)
        val uri = result.shareUri().also(owned::add)
        assertTrue("$uri", uri.toString().startsWith(images.toString()))
        val shown = columns(uri)
        assertEquals(listOf(NAME.format(token), EDIT_COPY_ALBUM_PATH, "0", "image/jpeg"), listOf(shown[0], shown[1], shown[2], shown[4]))
        assertTrue("DATE_TAKEN ${shown[3]}", kotlin.math.abs(shown[3]!!.toLong() - CAPTURED) < 1_000)
        assertArrayEquals(bytes, resolver.openInputStream(uri)!!.use { it.readBytes() })
        val cached = checkNotNull(fixture.database.captureDateDao().find(result.volumeName, MediaKind.IMAGE, result.mediaStoreId))
        assertEquals(LOCAL_SECONDS, cached.localMillis!! / 1000)
        assertEquals(3 * 3600, cached.offsetSeconds)
        assertFalse(cached.weak)
    }

    @Test fun aFrameOfALibraryVideoIsAPhotoInTheEditAlbumDatedByItsOwnCaptureTime() = runBlocking {
        val tile = video()
        val bytes = frame(0xff3366cc.toInt())
        val coordinator = coordinator()
        val request = request(EditSubject.Library(tile), bytes)
        val id = (coordinator.commit(request) as Either.Right).value
        assertPhoto(finished(coordinator, id), bytes)
        val row = checkNotNull(fixture.database.editDao().get(id.value))
        assertEquals(listOf("VIDEO", "IMAGE"), listOf(row.kind, row.outputKind))
        assertFalse(request.staged.exists())
        assertTrue(File(context.noBackupFilesDir, "edit-commit").list().isNullOrEmpty())
    }

    @Test fun aFrameOfAnImportedVideoIsSavedTheSameWay() = runBlocking {
        val bytes = frame(0xff119944.toInt())
        val coordinator = coordinator()
        val subject = EditSubject.Imported("/inbox/$token/source.mp4", "clip.mp4", MediaKind.VIDEO, "video/mp4", 100, 200, null)
        assertPhoto(finished(coordinator, (coordinator.commit(request(subject, bytes)) as Either.Right).value), bytes)
    }

    @Test fun aFrameInterruptedAfterItsPendingPhotoWasCreatedIsRemovedAtTheNextStart() = runBlocking {
        val bytes = frame(0xff996633.toInt())
        val entity = row(EditStep.CREATING, bytes)
        val orphan = checkNotNull(resolver.insert(images, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, entity.stagingPrefix() + "jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, EDIT_COPY_ALBUM_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        })).also(owned::add)
        fixture.database.editDao().put(entity)
        val failed = finished(coordinator(), OperationId.create(entity.operationId).getOrNull()!!)
        assertEquals(EditCommitPhase.FAILED, failed.phase)
        assertEquals(EditCommitFailure.INTERRUPTED, failed.failure)
        val left = resolver.query(ContentUris.withAppendedId(images, ContentUris.parseId(orphan)), arrayOf(MediaStore.MediaColumns._ID),
            pending, null)!!.use { it.count }
        assertEquals(0, left)
        assertFalse(File(context.noBackupFilesDir, "edit-commit/${entity.operationId}").exists())
    }

    @Test fun aFramePublishedBeforeDeathIsConfirmedAsAPhotoAtTheNextStart() = runBlocking {
        val bytes = frame(0xffcc3366.toInt())
        var entity = row(EditStep.ACCEPTED, bytes)
        val output = (storage.createCopy(entity) as Either.Right).value
        entity = entity.copy(phase = EditStep.PUBLISHED.name, outputUri = output.uri, outputId = output.id)
        assertTrue(storage.writeCopy(entity) is Either.Right)
        assertTrue(storage.publishCopy(entity) is Either.Right)
        fixture.database.captureDateDao().delete(MediaStore.VOLUME_EXTERNAL_PRIMARY, MediaKind.IMAGE, listOf(output.id))
        fixture.database.editDao().put(entity)
        assertPhoto(finished(coordinator(), OperationId.create(entity.operationId).getOrNull()!!), bytes)
    }

    private fun row(step: EditStep, bytes: ByteArray): EditCommitEntity {
        val id = UUID.randomUUID().toString()
        val directory = File(context.noBackupFilesDir, "edit-commit/$id").apply { mkdirs() }
        val stagedFile = File(directory, "staged").apply { writeBytes(bytes) }
        return EditCommitEntity(id, EditCommitMode.SAVE_COPY.name, step.name, null, MediaKind.VIDEO.name, null, NAME.format(token), null,
            null, null, CAPTURED, "image/jpeg", "jpg", stagedFile.path, bytes.size.toLong(), sha(bytes),
            createdAtMillis = System.currentTimeMillis(), targetVolume = EDIT_COPY_VOLUME, targetPath = EDIT_COPY_ALBUM_PATH,
            outputKind = MediaKind.IMAGE.name)
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        const val NAME = "mj-edit-clip-%s_0m04s567.jpg"
        const val CAPTURED = 1_593_813_604_567L
        const val LOCAL_SECONDS = 1_593_824_404L
    }
}
