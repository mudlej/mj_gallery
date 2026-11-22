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
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import com.mudlej.mjgallery.library.db.EditCommitEntity
import com.mudlej.mjgallery.library.db.HiddenItemEntity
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
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditCommitDeviceTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver get() = context.contentResolver
    private val token = UUID.randomUUID().toString().take(8)
    private val folder = "Pictures/mj-edit-test-$token/"
    private val owned = mutableListOf<Uri>()
    private val scopes = mutableListOf<CoroutineScope>()
    private lateinit var fixture: LibraryCoordinatorFixture
    private lateinit var media: AndroidMediaStoreGateway
    private lateinit var storage: AndroidEditStorage
    private val diagnostics = object : DiagnosticSink { override fun record(event: DiagnosticEvent) = Unit }

    @Before fun setup() {
        fixture = LibraryCoordinatorFixture()
        fixture.volumes.names = setOf(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        media = AndroidMediaStoreGateway(context, Dispatchers.IO, fixture.database.captureDateDao())
        val authority = MutationAuthority(fixture.database, fixture.permission, fixture.volumes, media, fixture.gates)
        storage = AndroidEditStorage(context, authority, media, fixture.volumes, fixture.permission, fixture.gates,
            fixture.database, Dispatchers.IO)
    }

    @After fun close() {
        scopes.forEach { it.cancel() }
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        try {
            for (uri in owned.asReversed()) try { resolver.delete(uri, args) } catch (_: SecurityException) {}
            resolver.query(MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), arrayOf(MediaStore.MediaColumns._ID),
                Bundle(args).apply {
                    putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ?")
                    putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("mj-edit-%$token%"))
                }, null)?.use { cursor ->
                while (cursor.moveToNext()) resolver.delete(ContentUris.withAppendedId(
                    MediaStore.Files.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), cursor.getLong(0)), args)
            }
        } finally {
            File(context.noBackupFilesDir, "edit-commit").deleteRecursively()
            fixture.close()
        }
    }

    private fun coordinator() = RoomEditCommitCoordinator(RoomEditJournal(fixture.database), storage, MediaOperationAdmission(),
        Dispatchers.IO, diagnostics).also { it.start(CoroutineScope(SupervisorJob() + Dispatchers.IO).also(scopes::add)) }

    private fun jpeg(color: Int, size: Int, date: String = "2020:07:04 01:00:00"): ByteArray {
        val file = File(context.cacheDir, "jpeg-$token-$color")
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            FileOutputStream(file).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
        } finally { bitmap.recycle() }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, date)
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+03:00")
            saveAttributes()
        }
        return file.readBytes().also { file.delete() }
    }

    private fun insert(name: String, mime: String, bytes: ByteArray, kind: MediaKind, taken: Long? = null): Uri {
        val collection = if (kind == MediaKind.IMAGE) MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            else MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = checkNotNull(resolver.insert(collection, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            taken?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
        })).also(owned::add)
        write(uri, bytes)
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }

    private suspend fun source(uri: Uri, kind: MediaKind): MediaTile {
        LibraryCoordinator(fixture.permission, fixture.volumes, media, FakeInvalidations(), fixture.database.libraryDao(),
            fixture.gates).refreshForTest()
        val key = key(MediaStore.VOLUME_EXTERNAL_PRIMARY, kind, ContentUris.parseId(uri))
        val row = checkNotNull((media.queryExact(key) as Either.Right).value)
        return MediaTile(key, row.displayName, row.mimeType, row.width, row.height, row.durationMillis, row.timelineInstant,
            row.dateAdded, row.generationModified, row.size)
    }

    private fun staged(bytes: ByteArray) = File(context.noBackupFilesDir, "edit-staging/$token-${UUID.randomUUID()}")
        .apply { parentFile!!.mkdirs(); writeBytes(bytes) }

    private fun request(tile: MediaTile, mode: EditCommitMode, bytes: ByteArray, mime: String = "image/jpeg", ext: String = "jpg",
        sha: String = sha(bytes), metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP) =
        EditCommitRequest(tile, mode, staged(bytes), mime, ext, bytes.size.toLong(), sha, metadata)

    private suspend fun finished(coordinator: RoomEditCommitCoordinator, id: OperationId): EditCommit = withTimeout(30_000) {
        coordinator.observe(id).first { it != null && (it.terminal || it.phase == EditCommitPhase.NEEDS_RESTORE) }!!
    }

    private suspend fun run(coordinator: RoomEditCommitCoordinator, request: EditCommitRequest): EditCommit {
        val id = coordinator.commit(request)
        assertTrue("$id", id is Either.Right)
        return finished(coordinator, (id as Either.Right).value)
    }

    @Test fun saveCopyOfAJpegLandsInTheEditAlbumWithTheSourceDateAndANumberedSecondName() = runBlocking {
        val original = jpeg(0xff336699.toInt(), 64)
        val tile = source(insert("mj-edit-src-$token.jpg", "image/jpeg", original, MediaKind.IMAGE), MediaKind.IMAGE)
        val edited = jpeg(0xff996633.toInt(), 48)
        val coordinator = coordinator()
        val first = run(coordinator, request(tile, EditCommitMode.SAVE_COPY, edited))
        assertEquals(first.failure?.name, EditCommitPhase.DONE, first.phase)
        val copy = checkNotNull(first.result).also { owned += it.shareUri() }
        assertCopy(copy, "mj-edit-src-${token}_edited.jpg", edited, tile)
        val second = run(coordinator, request(tile, EditCommitMode.SAVE_COPY, edited))
        val again = checkNotNull(second.result).also { owned += it.shareUri() }
        assertCopy(again, "mj-edit-src-${token}_edited (1).jpg", edited, tile)
        assertArrayEquals(original, read(tile.key.shareUri()))
        assertTrue(File(context.noBackupFilesDir, "edit-commit").list().isNullOrEmpty())
    }

    @Test fun saveCopyOfAVideoLandsInTheSameAlbum() = runBlocking {
        val original = ByteArray(40_000) { (it % 251).toByte() }
        val tile = source(insert("mj-edit-clip-$token.mp4", "video/mp4", original, MediaKind.VIDEO, 1_593_824_400_000L), MediaKind.VIDEO)
        val edited = ByteArray(30_000) { (it % 241).toByte() }
        val done = run(coordinator(), request(tile, EditCommitMode.SAVE_COPY, edited, "video/mp4", "mp4"))
        assertEquals(done.failure?.name, EditCommitPhase.DONE, done.phase)
        val copy = checkNotNull(done.result).also { owned += it.shareUri() }
        assertEquals(MediaKind.VIDEO, copy.kind)
        assertCopy(copy, "mj-edit-clip-${token}_edited.mp4", edited, tile)
    }

    @Test fun replaceSwapsTheBytesInPlaceAndCleansUp() = runBlocking {
        val original = jpeg(0xff336699.toInt(), 64)
        val uri = insert("mj-edit-replace-$token.jpg", "image/jpeg", original, MediaKind.IMAGE)
        val tile = source(uri, MediaKind.IMAGE)
        val edited = jpeg(0xff119944.toInt(), 80)
        val request = request(tile, EditCommitMode.REPLACE, edited)
        val coordinator = coordinator()
        val done = run(coordinator, request)
        assertEquals(done.failure?.name, EditCommitPhase.DONE, done.phase)
        assertEquals(tile.key, done.result)
        assertArrayEquals(edited, read(uri))
        val row = checkNotNull((media.queryExact(tile.key) as Either.Right).value)
        assertEquals(edited.size.toLong(), row.size)
        assertTrue(row.generationModified > tile.generationModified)
        assertEquals(checkNotNull(dateTaken(uri)), checkNotNull(fixture.database.editDao().get(done.id.value)).sourceDateTaken)
        val projected = projected(tile.key)
        assertEquals(edited.size.toLong(), projected.first)
        assertTrue(projected.second > tile.generationModified)
        assertFalse(request.staged.exists())
        assertTrue(File(context.noBackupFilesDir, "edit-commit").list().isNullOrEmpty())
    }

    @Test fun aStagedFileWhoseDigestDoesNotMatchFailsAndKeepsTheOriginal() = runBlocking {
        val original = jpeg(0xff336699.toInt(), 64)
        val uri = insert("mj-edit-wrong-$token.jpg", "image/jpeg", original, MediaKind.IMAGE)
        val tile = source(uri, MediaKind.IMAGE)
        val edited = jpeg(0xff119944.toInt(), 80)
        val failed = run(coordinator(), request(tile, EditCommitMode.REPLACE, edited, sha = sha(original)))
        assertEquals(EditCommitPhase.FAILED, failed.phase)
        assertEquals(EditCommitFailure.VERIFY_FAILED, failed.failure)
        assertTrue(failed.originalKept)
        assertArrayEquals(original, read(uri))
        assertEquals(tile.generationModified, checkNotNull((media.queryExact(tile.key) as Either.Right).value).generationModified)
    }

    @Test fun deathWhileWritingIsRecoveredByARestore() = runBlocking {
        val original = jpeg(0xff336699.toInt(), 64)
        val uri = insert("mj-edit-torn-$token.jpg", "image/jpeg", original, MediaKind.IMAGE)
        val tile = source(uri, MediaKind.IMAGE)
        val edited = jpeg(0xff119944.toInt(), 80)
        diedWhileWriting(tile, edited, original)
        write(uri, edited.copyOf(edited.size / 3))
        val coordinator = coordinator()
        val stuck = withTimeout(30_000) { coordinator.interrupted().first { list -> list.any { it.phase == EditCommitPhase.NEEDS_RESTORE } } }.single()
        assertEquals(EditCommitPhase.NEEDS_RESTORE, stuck.phase)
        assertFalse(stuck.originalKept)
        assertEquals(Either.Right(Unit), coordinator.restore(stuck.id))
        val restored = finished(coordinator, stuck.id)
        assertEquals(EditCommitPhase.FAILED, restored.phase)
        assertEquals(EditCommitFailure.INTERRUPTED, restored.failure)
        assertTrue(restored.originalKept)
        assertArrayEquals(original, read(uri))
        assertTrue(File(context.noBackupFilesDir, "edit-commit").list().isNullOrEmpty())
    }

    @Test fun deathAfterTheStagedBytesLandedFinishesTheReplacement() = runBlocking {
        val original = jpeg(0xff336699.toInt(), 64)
        val uri = insert("mj-edit-landed-$token.jpg", "image/jpeg", original, MediaKind.IMAGE)
        val tile = source(uri, MediaKind.IMAGE)
        val edited = jpeg(0xff119944.toInt(), 80)
        val id = diedWhileWriting(tile, edited, original)
        write(uri, edited)
        val done = finished(coordinator(), id)
        assertEquals(EditCommitPhase.DONE, done.phase)
        assertArrayEquals(edited, read(uri))
    }

    @Test fun theVolumeGateIsFreeWhileTheReplacementBytesAreCopied() = runBlocking {
        val uri = insert("mj-edit-gate-$token.jpg", "image/jpeg", jpeg(0xff336699.toInt(), 64), MediaKind.IMAGE)
        val tile = source(uri, MediaKind.IMAGE)
        val edited = ByteArray(8 * 1024 * 1024) { (it * 31).toByte() }
        var gateFree: Boolean? = null
        storage.onChunk = {
            if (gateFree == null) gateFree = withTimeoutOrNull(5_000) { fixture.gates.withVolume(MediaStore.VOLUME_EXTERNAL_PRIMARY) { true } } ?: false
        }
        val done = run(coordinator(), request(tile, EditCommitMode.REPLACE, edited))
        storage.onChunk = null
        assertEquals(done.failure?.name, EditCommitPhase.DONE, done.phase)
        assertEquals(true, gateFree)
        assertArrayEquals(edited, read(uri))
    }

    @Test fun aSourceDeletedAfterACrashIsRestoredAsANewItem() = runBlocking {
        val original = jpeg(0xff336699.toInt(), 64)
        val uri = insert("mj-edit-gone-$token.jpg", "image/jpeg", original, MediaKind.IMAGE)
        val tile = source(uri, MediaKind.IMAGE)
        diedWhileWriting(tile, jpeg(0xff119944.toInt(), 80), original)
        resolver.delete(uri, null, null)
        val coordinator = coordinator()
        val stuck = withTimeout(30_000) { coordinator.interrupted().first { list -> list.any { it.phase == EditCommitPhase.NEEDS_RESTORE } } }.single()
        assertEquals(EditCommitPhase.NEEDS_RESTORE, stuck.phase)
        assertEquals(EditCommitFailure.SOURCE_UNAVAILABLE, stuck.failure)
        assertEquals(Either.Right(Unit), coordinator.restore(stuck.id))
        val kept = finished(coordinator, stuck.id)
        assertEquals(EditCommitPhase.FAILED, kept.phase)
        assertTrue(kept.originalKept)
        val copy = checkNotNull(kept.result).also { owned += it.shareUri() }
        resolver.query(copy.shareUri(), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)!!.use {
            assertTrue(it.moveToFirst())
            assertEquals("mj-edit-gone-$token.jpg", it.getString(0))
            assertEquals(EDIT_COPY_ALBUM_PATH, it.getString(1))
        }
        assertArrayEquals(original, read(copy.shareUri()))
        assertTrue(File(context.noBackupFilesDir, "edit-commit").list().isNullOrEmpty())
    }

    @Test fun aConversionIsPublishedBesideTheSourceWithItsDateAndTheOriginalUntouched() = runBlocking {
        val original = jpeg(0xff336699.toInt(), 64)
        val uri = insert("mj-edit-conv-$token.heic", "image/heic", original, MediaKind.IMAGE, 1_593_824_400_000L)
        val tile = source(uri, MediaKind.IMAGE)
        val edited = jpeg(0xff996633.toInt(), 48)
        val done = run(coordinator(), request(tile, EditCommitMode.CONVERT, edited))
        assertEquals(done.failure?.name, EditCommitPhase.DONE, done.phase)
        assertTrue(done.originalKept)
        val converted = checkNotNull(done.result).also { owned += it.shareUri() }
        assertEquals(tile.key.volumeName, converted.volumeName)
        assertNew(converted, "mj-edit-conv-$token.jpg", folder, edited)
        assertEquals(dateTaken(uri), dateTaken(converted.shareUri()))
        assertArrayEquals(original, read(uri))
        assertEquals(tile.generationModified, checkNotNull((media.queryExact(tile.key) as Either.Right).value).generationModified)
        assertTrue(File(context.noBackupFilesDir, "edit-commit").list().isNullOrEmpty())
    }

    @Test fun aConversionOfAnItemHiddenOnItsOwnIsHiddenAndANameTakenInTheFolderIsNumbered() = runBlocking {
        insert("mj-edit-coll-$token.jpg", "image/jpeg", jpeg(0xff112233.toInt(), 32), MediaKind.IMAGE)
        val uri = insert("mj-edit-coll-$token.heic", "image/heic", jpeg(0xff336699.toInt(), 64), MediaKind.IMAGE, 1_593_824_400_000L)
        val tile = source(uri, MediaKind.IMAGE)
        fixture.database.hiddenDao().upsert(HiddenItemEntity(tile.key.volumeName, MediaKind.IMAGE, tile.key.mediaStoreId, tile.dateAdded, 1))
        val edited = jpeg(0xff996633.toInt(), 48)
        val done = run(coordinator(), request(tile, EditCommitMode.CONVERT, edited))
        assertEquals(done.failure?.name, EditCommitPhase.DONE, done.phase)
        val converted = checkNotNull(done.result).also { owned += it.shareUri() }
        assertNew(converted, "mj-edit-coll-$token (1).jpg", folder, edited)
        fixture.database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM hidden_item AS h JOIN media_item AS m " +
            "ON m.volumeName = h.volumeName AND m.kind = h.kind AND m.mediaStoreId = h.mediaStoreId AND m.dateAdded = h.dateAdded " +
            "WHERE m.volumeName = ? AND m.mediaStoreId = ?", arrayOf<Any?>(converted.volumeName, converted.mediaStoreId)).use {
            assertTrue(it.moveToFirst())
            assertEquals("the converted item is not hidden", 1, it.getInt(0))
        }
    }

    @Test fun aCopyWithoutMetadataHasANeutralNameNoDateTakenAndNoCachedCaptureDate() = runBlocking {
        val tile = source(insert("IMG_20200704_010000-$token.jpg", "image/jpeg", jpeg(0xff336699.toInt(), 64), MediaKind.IMAGE,
            1_593_824_400_000L), MediaKind.IMAGE)
        val edited = plain(0xff996633.toInt(), 48)
        val done = run(coordinator(), request(tile, EditCommitMode.SAVE_COPY, edited, metadata = EditMetadataPolicy.REMOVE))
        assertEquals(done.failure?.name, EditCommitPhase.DONE, done.phase)
        val copy = checkNotNull(done.result).also { owned += it.shareUri() }
        assertNew(copy, "MJ_edit_${done.id.value.take(8)}.jpg", EDIT_COPY_ALBUM_PATH, edited)
        assertNull(dateTaken(copy.shareUri()))
        assertNull(fixture.database.captureDateDao().find(copy.volumeName, MediaKind.IMAGE, copy.mediaStoreId))
        assertEquals("REMOVE", checkNotNull(fixture.database.editDao().get(done.id.value)).metadataPolicy)
    }

    @Test fun aReplacementWithoutMetadataDropsTheCachedCaptureDateAndDoesNotPinTheDate() = runBlocking {
        val uri = insert("mj-edit-plain-$token.jpg", "image/jpeg", jpeg(0xff336699.toInt(), 64), MediaKind.IMAGE)
        val tile = source(uri, MediaKind.IMAGE)
        val pinned = dateTaken(uri)
        fixture.database.captureDateDao().upsert(listOf(CaptureDateEntity(tile.key.volumeName, MediaKind.IMAGE, tile.key.mediaStoreId,
            1, tile.size, 1_593_824_400_000L, false, 10_800)))
        val edited = plain(0xff119944.toInt(), 80)
        val done = run(coordinator(), request(tile, EditCommitMode.REPLACE, edited, metadata = EditMetadataPolicy.REMOVE))
        assertEquals(done.failure?.name, EditCommitPhase.DONE, done.phase)
        assertArrayEquals(edited, read(uri))
        assertNull(fixture.database.captureDateDao().find(tile.key.volumeName, MediaKind.IMAGE, tile.key.mediaStoreId))
        android.util.Log.i("EditCommitDeviceTest", "DATE_TAKEN before $pinned after ${dateTaken(uri)}")
        assertTrue("DATE_TAKEN was pinned again", pinned == null || dateTaken(uri) != pinned)
    }

    private fun plain(color: Int, size: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        return try {
            bitmap.eraseColor(color)
            java.io.ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }.toByteArray()
        } finally { bitmap.recycle() }
    }

    private fun assertNew(key: MediaKey, name: String, path: String, bytes: ByteArray) {
        resolver.query(key.shareUri(), arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.IS_PENDING), null, null, null)!!.use {
            assertTrue(it.moveToFirst())
            assertEquals(name, it.getString(0))
            assertEquals(path, it.getString(1))
            assertEquals(0, it.getInt(2))
        }
        assertArrayEquals(bytes, read(key.shareUri()))
        assertEquals(bytes.size.toLong(), projected(key).first)
    }

    private suspend fun diedWhileWriting(tile: MediaTile, edited: ByteArray, original: ByteArray): OperationId {
        val id = UUID.randomUUID().toString()
        val directory = File(context.noBackupFilesDir, "edit-commit/$id").apply { mkdirs() }
        val stagedFile = File(directory, "staged").apply { writeBytes(edited) }
        val backupFile = File(directory, "backup").apply { writeBytes(original) }
        val version = checkNotNull(media.currentFence(setOf(tile.key.volumeName)).getOrNull()?.volumes?.get(tile.key.volumeName)).opaqueVersion
        fixture.database.editDao().put(EditCommitEntity(id, EditCommitMode.REPLACE.name, EditStep.WRITING.name, tile.key.volumeName,
            tile.key.kind.name, tile.key.mediaStoreId, tile.displayName, version, tile.generationModified, tile.size,
            dateTaken(tile.key.shareUri()), "image/jpeg", "jpg", stagedFile.path, edited.size.toLong(), sha(edited),
            backupFile.path, sha(original), createdAtMillis = System.currentTimeMillis(), observedGeneration = tile.generationModified))
        return OperationId.create(id).getOrNull()!!
    }

    private fun assertCopy(copy: MediaKey, name: String, bytes: ByteArray, source: MediaTile) {
        val uri = copy.shareUri()
        resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.IS_PENDING), null, null, null)!!.use {
            assertTrue(it.moveToFirst())
            assertEquals(name, it.getString(0))
            assertEquals(EDIT_COPY_ALBUM_PATH, it.getString(1))
            assertEquals(0, it.getInt(2))
        }
        assertArrayEquals(bytes, read(uri))
        assertEquals(dateTaken(source.key.shareUri()), dateTaken(uri))
        if (copy.kind == MediaKind.IMAGE) assertNotNull(dateTaken(uri))
        assertEquals(bytes.size.toLong(), projected(copy).first)
    }

    private fun projected(key: MediaKey): Pair<Long, Long> = fixture.database.openHelper.readableDatabase.query(
        "SELECT size, generationModified FROM media_item WHERE volumeName = ? AND kind = ? AND mediaStoreId = ?",
        arrayOf<Any?>(key.volumeName, key.kind.name, key.mediaStoreId),
    ).use { assertTrue("no media_item row for $key", it.moveToFirst()); it.getLong(0) to it.getLong(1) }

    private fun dateTaken(uri: Uri): Long? = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_TAKEN), null, null, null)
        ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }

    private fun read(uri: Uri) = resolver.openInputStream(uri)!!.use { it.readBytes() }

    private fun write(uri: Uri, value: ByteArray) {
        resolver.openFileDescriptor(uri, "wt")!!.use { descriptor ->
            FileOutputStream(descriptor.fileDescriptor).use { output ->
                output.write(value)
                output.flush()
                output.fd.sync()
            }
        }
    }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
}
