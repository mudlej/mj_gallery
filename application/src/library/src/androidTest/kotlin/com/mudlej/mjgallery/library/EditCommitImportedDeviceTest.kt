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
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.EditCommitEntity
import java.io.File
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditCommitImportedDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver get() = context.contentResolver
    private val token = UUID.randomUUID().toString().take(8)
    private val owned = mutableListOf<Uri>()
    private val scopes = mutableListOf<CoroutineScope>()
    private lateinit var fixture: LibraryCoordinatorFixture
    private lateinit var storage: AndroidEditStorage
    private val diagnostics = object : DiagnosticSink { override fun record(event: DiagnosticEvent) = Unit }
    private val pending = Bundle().apply {
        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
    }

    @Before fun setup() {
        fixture = LibraryCoordinatorFixture()
        fixture.volumes.names = setOf(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val media = AndroidMediaStoreGateway(context, Dispatchers.IO, fixture.database.captureDateDao())
        val authority = MutationAuthority(fixture.database, fixture.permission, fixture.volumes, media, fixture.gates)
        storage = AndroidEditStorage(context, authority, media, fixture.volumes, fixture.permission, fixture.gates, fixture.database, Dispatchers.IO)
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

    private fun jpeg(color: Int, dated: Boolean = true): ByteArray {
        val file = File(context.cacheDir, "imported-$token-$color.jpg")
        val bitmap = Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
        } finally { bitmap.recycle() }
        if (dated) ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2020:09:13 12:26:40")
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+00:00")
            saveAttributes()
        }
        return file.readBytes().also { file.delete() }
    }

    private fun subject(name: String, captured: Long? = TAKEN) =
        EditSubject.Imported("/inbox/$token/source.jpg", name, MediaKind.IMAGE, "image/jpeg", 100, 200, captured)

    private fun staged(bytes: ByteArray) = File(context.noBackupFilesDir, "edit-staging/$token-${UUID.randomUUID()}")
        .apply { parentFile!!.mkdirs(); writeBytes(bytes) }

    private suspend fun finished(coordinator: RoomEditCommitCoordinator, id: OperationId): EditCommit = withTimeout(30_000) {
        coordinator.observe(id).first { it != null && it.terminal }!!
    }

    private fun claims(): Int = fixture.database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM mutation_key_claim")
        .use { it.moveToFirst(); it.getInt(0) }

    private fun columns(uri: Uri): List<String?> = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME,
        MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.DATE_TAKEN), pending, null)!!
        .use { assertTrue(it.moveToFirst()); (0..3).map(it::getString) }

    @Test fun anImportedCopyIsPublishedInTheEditAlbumWithItsOwnDateAndClaimsNothing() = runBlocking {
        val bytes = jpeg(0xff3366cc.toInt())
        val name = "mj-edit-import-$token.jpg"
        val coordinator = coordinator()
        val request = EditCommitRequest(subject(name), EditCommitMode.SAVE_COPY, staged(bytes), "image/jpeg", "jpg", bytes.size.toLong(),
            sha(bytes), EditMetadataPolicy.KEEP)
        val id = (coordinator.commit(request) as Either.Right).value
        assertEquals(0, claims())
        val done = finished(coordinator, id)
        assertEquals(done.failure?.name, EditCommitPhase.DONE, done.phase)
        assertNull(done.source)
        val copy = checkNotNull(done.result).shareUri().also(owned::add)
        assertEquals(listOf("mj-edit-import-${token}_edited.jpg", EDIT_COPY_ALBUM_PATH, "0", TAKEN.toString()), columns(copy))
        assertArrayEquals(bytes, resolver.openInputStream(copy)!!.use { it.readBytes() })
        val row = checkNotNull(fixture.database.editDao().get(id.value))
        assertEquals(listOf(null, null, null, null, null), listOf(row.sourceVolume, row.sourceId, row.sourceVersion, row.sourceGeneration,
            row.sourceSize))
        assertFalse(request.staged.exists())
        assertTrue(File(context.noBackupFilesDir, "edit-commit").list().isNullOrEmpty())
    }

    @Test fun anImportedCopyInterruptedAfterItsPendingItemWasCreatedIsRemovedAtTheNextStart() = runBlocking {
        val bytes = jpeg(0xff996633.toInt())
        val id = UUID.randomUUID().toString()
        val directory = File(context.noBackupFilesDir, "edit-commit/$id").apply { mkdirs() }
        val stagedFile = File(directory, "staged").apply { writeBytes(bytes) }
        val entity = EditCommitEntity(id, EditCommitMode.SAVE_COPY.name, EditStep.CREATING.name, null, MediaKind.IMAGE.name, null,
            "mj-edit-crash-$token.jpg", null, null, null, TAKEN, "image/jpeg", "jpg", stagedFile.path, bytes.size.toLong(), sha(bytes),
            createdAtMillis = System.currentTimeMillis(), targetVolume = EDIT_COPY_VOLUME, targetPath = EDIT_COPY_ALBUM_PATH)
        val orphan = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, entity.stagingPrefix() + "jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, EDIT_COPY_ALBUM_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        })).also(owned::add)
        fixture.database.editDao().put(entity)
        val coordinator = coordinator()
        val failed = finished(coordinator, OperationId.create(id).getOrNull()!!)
        assertEquals(EditCommitPhase.FAILED, failed.phase)
        assertEquals(EditCommitFailure.INTERRUPTED, failed.failure)
        assertTrue(failed.originalKept)
        assertNull(failed.source)
        val left = resolver.query(ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentUris.parseId(orphan)), arrayOf(MediaStore.MediaColumns._ID), pending, null)!!.use { it.count }
        assertEquals(0, left)
        assertFalse(directory.exists())
        assertEquals(0, claims())
    }

    @Test fun anImportedCopyAcceptedBeforeDeathFailsCleanlyAndAnotherSucceedsAfterwards() = runBlocking {
        val bytes = jpeg(0xff119944.toInt(), dated = false)
        val id = UUID.randomUUID().toString()
        val directory = File(context.noBackupFilesDir, "edit-commit/$id").apply { mkdirs() }
        val stagedFile = File(directory, "staged").apply { writeBytes(bytes) }
        fixture.database.editDao().put(EditCommitEntity(id, EditCommitMode.SAVE_COPY.name, EditStep.ACCEPTED.name, null,
            MediaKind.IMAGE.name, null, "mj-edit-accepted-$token.jpg", null, null, null, null, "image/jpeg", "jpg", stagedFile.path,
            bytes.size.toLong(), sha(bytes), createdAtMillis = System.currentTimeMillis(), targetVolume = EDIT_COPY_VOLUME,
            targetPath = EDIT_COPY_ALBUM_PATH))
        val coordinator = coordinator()
        assertEquals(EditCommitPhase.FAILED, finished(coordinator, OperationId.create(id).getOrNull()!!).phase)
        assertFalse(directory.exists())
        val again = EditCommitRequest(subject("mj-edit-accepted-$token.jpg", captured = null), EditCommitMode.SAVE_COPY, staged(bytes),
            "image/jpeg", "jpg", bytes.size.toLong(), sha(bytes), EditMetadataPolicy.REMOVE)
        val done = finished(coordinator, (coordinator.commit(again) as Either.Right).value)
        assertEquals(done.failure?.name, EditCommitPhase.DONE, done.phase)
        val copy = checkNotNull(done.result).shareUri().also(owned::add)
        val shown = columns(copy)
        assertTrue(shown[0]!!, shown[0]!!.matches(Regex("MJ_edit_[a-z0-9]{8}\\.jpg")))
        assertNull(shown[3])
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }

    private companion object {
        const val TAKEN = 1_600_000_000_000L
    }
}
