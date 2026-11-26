package com.mudlej.mjgallery.library

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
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
class EditCommitTimelineTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val resolver get() = context.contentResolver
    private val token = UUID.randomUUID().toString().take(8)
    private val folder = "Pictures/mj-edit-time-$token/"
    private val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
    private val owned = mutableListOf<Uri>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var fixture: LibraryCoordinatorFixture
    private lateinit var media: AndroidMediaStoreGateway
    private lateinit var storage: AndroidEditStorage
    private val diagnostics = object : DiagnosticSink { override fun record(event: DiagnosticEvent) = Unit }

    @Before fun setup() {
        fixture = LibraryCoordinatorFixture()
        fixture.volumes.names = setOf(volume)
        media = AndroidMediaStoreGateway(context, Dispatchers.IO, fixture.database.captureDateDao())
        val authority = MutationAuthority(fixture.database, fixture.permission, fixture.volumes, media, fixture.gates)
        storage = AndroidEditStorage(context, authority, media, fixture.volumes, fixture.permission, fixture.gates, fixture.database, Dispatchers.IO)
    }

    @After fun close() {
        scope.cancel()
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }
        try {
            for (uri in owned.asReversed()) try { resolver.delete(uri, args) } catch (_: SecurityException) {}
        } finally {
            File(context.noBackupFilesDir, "edit-commit").deleteRecursively()
            fixture.close()
        }
    }

    @Test fun replaceKeepsTheTimelinePositionWithAnExifOffset() = runBlocking { replaceKeepsPosition(offset = "+03:00") }

    @Test fun replaceKeepsTheTimelinePositionWithoutAnExifOffset() = runBlocking { replaceKeepsPosition(offset = null) }

    @Test fun saveCopyTakesTheSourcesTimelinePosition() = runBlocking {
        val source = indexed(insert("mj-edit-time-copy-$token.jpg", jpeg(0xff336699.toInt(), 64, "+03:00")))
        val before = instant(source.key)
        val done = run(EditCommitMode.SAVE_COPY, source, jpeg(0xff119944.toInt(), 80, "+03:00"))
        val copy = checkNotNull(done.result).also { owned += it.shareUri() }
        assertEquals(before, instant(copy))
        val rescanned = afterRescan(copy)
        assertEquals(before, instant(copy))
        report("copy", source.key, copy, rescanned)
    }

    @Test fun replaceGivesTheItemTheNewGenerationAndSizeTheThumbnailCachesKeyItBy() = runBlocking {
        val source = indexed(insert("mj-edit-thumb-$token.jpg", jpeg(0xff336699.toInt(), 64, null)))
        val generation = checkNotNull(projected(source.key, "generationModified"))
        val size = checkNotNull(projected(source.key, "size"))
        assertEquals(source.generationModified to source.size, generation to size)
        val replacement = jpeg(0xff000000.toInt(), 96, null)
        run(EditCommitMode.REPLACE, source, replacement)
        withTimeout(10_000) { while (projectedGeneration(source.key) != generation(source.key)) delay(50) }
        val after = checkNotNull(projected(source.key, "generationModified")) to checkNotNull(projected(source.key, "size"))
        assertTrue("generation $generation -> ${after.first}", after.first > generation)
        assertEquals(replacement.size.toLong(), after.second)
        assertEquals(size(source.key), after.second)
        assertNotEquals(size, after.second)
    }

    private suspend fun replaceKeepsPosition(offset: String?) {
        val source = indexed(insert("mj-edit-time-$token.jpg", jpeg(0xff336699.toInt(), 64, offset)))
        val before = instant(source.key)
        val takenBefore = dateTaken(source.key)
        run(EditCommitMode.REPLACE, source, jpeg(0xff119944.toInt(), 80, offset))
        assertEquals(before, instant(source.key))
        val rescanned = afterRescan(source.key)
        assertEquals(before, instant(source.key))
        val cached = checkNotNull(fixture.database.captureDateDao().find(volume, MediaKind.IMAGE, source.key.mediaStoreId))
        assertTrue("capture date cache no longer matches the rescanned file", cached.matches(modified(source.key), size(source.key)))
        report("replace offset=$offset takenBefore=$takenBefore", source.key, source.key, rescanned)
    }

    private suspend fun run(mode: EditCommitMode, source: MediaTile, bytes: ByteArray): EditCommit {
        val coordinator = RoomEditCommitCoordinator(RoomEditJournal(fixture.database), storage, MediaOperationAdmission(),
            Dispatchers.IO, diagnostics).also { it.start(scope) }
        val staged = File(context.noBackupFilesDir, "edit-staging/$token-${UUID.randomUUID()}").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        val id = (coordinator.commit(EditCommitRequest(source, mode, staged, "image/jpeg", "jpg", bytes.size.toLong(), sha(bytes),
            EditMetadataPolicy.KEEP)) as Either.Right).value
        val done = withTimeout(30_000) { coordinator.observe(id).first { it?.terminal == true }!! }
        assertEquals(done.failure?.name, EditCommitPhase.DONE, done.phase)
        return done
    }

    private suspend fun afterRescan(key: MediaKey): Boolean {
        val generation = generation(key)
        val rescanned = withTimeoutOrNull(6_000) { while (generation(key) == generation) delay(50); true } == true
        withTimeout(10_000) { while (projectedGeneration(key) != generation(key)) delay(50) }
        return rescanned
    }

    private suspend fun indexed(uri: Uri): MediaTile {
        val key = key(volume, MediaKind.IMAGE, ContentUris.parseId(uri))
        val probe = AndroidCaptureDateSource(context).probe(volume, key.mediaStoreId) as CaptureProbe.Read
        val date = checkNotNull(probe.date)
        fixture.database.captureDateDao().upsert(listOf(CaptureDateEntity(volume, MediaKind.IMAGE, key.mediaStoreId,
            modified(key), size(key), date.localMillis, date.weak, date.offsetSeconds)))
        LibraryCoordinator(fixture.permission, fixture.volumes, media, AndroidLibraryInvalidationSource(context),
            fixture.database.libraryDao(), fixture.gates).start(scope)
        withTimeout(20_000) { while (projectedGeneration(key) != generation(key)) delay(50) }
        assertEquals(date.localMillis, instant(key))
        val row = checkNotNull((media.queryExact(key) as Either.Right).value)
        return MediaTile(key, row.displayName, row.mimeType, row.width, row.height, row.durationMillis, row.timelineInstant,
            row.dateAdded, row.generationModified, row.size)
    }

    private fun report(case: String, source: MediaKey, item: MediaKey, rescanned: Boolean) {
        Log.i("EditCommitTimeline", "$case source.dateTaken=${dateTaken(source)} item.dateTaken=${dateTaken(item)} " +
            "instant=${instant(item)} laterRescan=$rescanned")
    }

    private fun jpeg(color: Int, size: Int, offset: String?): ByteArray {
        val file = File(context.cacheDir, "jpeg-$token-$color")
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(color)
            FileOutputStream(file).use { assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) }
        } finally { bitmap.recycle() }
        ExifInterface(file.path).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2016:05:06 07:08:09")
            offset?.let { setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, it) }
            saveAttributes()
        }
        return file.readBytes().also { file.delete() }
    }

    private fun insert(name: String, bytes: ByteArray): Uri {
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(volume), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        })).also(owned::add)
        resolver.openFileDescriptor(uri, "wt")!!.use { descriptor ->
            FileOutputStream(descriptor.fileDescriptor).use { it.write(bytes); it.flush(); it.fd.sync() }
        }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        return uri
    }

    private fun column(key: MediaKey, name: String): Long? = resolver.query(key.shareUri(), arrayOf(name), null, null, null)
        ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }
    private fun generation(key: MediaKey) = checkNotNull(column(key, MediaStore.MediaColumns.GENERATION_MODIFIED))
    private fun modified(key: MediaKey) = checkNotNull(column(key, MediaStore.MediaColumns.DATE_MODIFIED))
    private fun size(key: MediaKey) = checkNotNull(column(key, MediaStore.MediaColumns.SIZE))
    private fun dateTaken(key: MediaKey) = column(key, MediaStore.MediaColumns.DATE_TAKEN)

    private fun projected(key: MediaKey, name: String): Long? = fixture.database.openHelper.readableDatabase.query(
        "SELECT $name FROM media_item WHERE volumeName = ? AND kind = ? AND mediaStoreId = ?",
        arrayOf<Any?>(key.volumeName, key.kind.name, key.mediaStoreId),
    ).use { if (it.moveToFirst()) it.getLong(0) else null }
    private fun projectedGeneration(key: MediaKey) = projected(key, "generationModified")
    private fun instant(key: MediaKey) = checkNotNull(projected(key, "timelineInstant")) { "no media_item row for $key" }

    private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
}
