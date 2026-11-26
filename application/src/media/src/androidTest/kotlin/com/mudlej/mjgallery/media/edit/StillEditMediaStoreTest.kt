package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillEditMediaStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val fixtures = StillFixtures(context)
    private val engine: StillEditEngine = AndroidStillEditEngine(context)
    private val inserted = mutableListOf<Uri>()

    @After fun cleanUp() {
        inserted.forEach { resolver.delete(it, null, null) }
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private class Row(val tile: MediaTile, val dateTaken: Long?)

    private fun row(uri: Uri): Row? {
        val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_TAKEN)
        return resolver.query(uri, projection, null, null, null)?.use {
            if (!it.moveToFirst()) return null
            val key = checkNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, ContentUris.parseId(uri)).getOrNull())
            val taken = if (it.isNull(7)) null else it.getLong(7)
            Row(MediaTile(key, it.getString(0), it.getString(1), it.getInt(2), it.getInt(3), 0L, taken ?: 0L, it.getLong(4),
                it.getLong(5), it.getLong(6)), taken)
        }
    }

    private fun insert(file: java.io.File): MediaTile {
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "mj-edit-${System.nanoTime()}.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/mj-edit-test/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        inserted += uri
        checkNotNull(resolver.openOutputStream(uri)).use { output -> file.inputStream().use { it.copyTo(output) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var row = checkNotNull(row(uri))
        while (row.tile.size != file.length() && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(100)
            row = checkNotNull(row(uri))
        }
        return row.tile
    }

    @Test fun aPhotoExportRunsUnderTheExportServiceAndItsCancelActionRemovesTheStagedFile() = runBlocking {
        val bitmap = Bitmap.createBitmap(6000, 4000, Bitmap.Config.ARGB_8888)
        val rows = fixtures.photo(6000, 50, 33)
        for (y in 0 until 4000 step 50) bitmap.setPixels(rows, 0, 6000, 0, y, 6000, 50)
        val file = fixtures.file("large.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        bitmap.recycle()
        val tile = insert(file)
        val recipe = EditRecipe(EditCrop(0, 0, 6000, 4000), EditOrientation(1), ToneColor(exposure = 10))
        val seen = mutableListOf<Int?>()
        var photo: Boolean? = null
        val outcome = runCatching {
            engine.export(tile, recipe, EditMetadataPolicy.KEEP) { percent ->
                seen += percent
                if (seen.size == 1) {
                    photo = EditExports.activity.value.export?.photo
                    context.startService(android.content.Intent(context, EditExportService::class.java).setAction(EditExportService.ACTION_CANCEL))
                    val deadline = SystemClock.elapsedRealtime() + 10_000
                    while (EditExports.activity.value.export?.job?.isCancelled != true && SystemClock.elapsedRealtime() < deadline) Thread.sleep(20)
                }
            }
        }
        org.junit.Assert.assertTrue("$outcome", outcome.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(true, photo)
        assertEquals(1, seen.size)
        assertEquals(emptyList<java.io.File>(), fixtures.stagedFiles())
        assertEquals(true, EditExports.activity.value.idle)

        val done = mutableListOf<Int?>()
        val staged = engine.export(tile, recipe, EditMetadataPolicy.KEEP) { done += it }.value()
        assertEquals(4000 to 6000, staged.width to staged.height)
        org.junit.Assert.assertTrue("$done", done.size > 3 && done.zipWithNext().all { (a, b) -> a!! < b!! } && done.last()!! < 100)
        engine.discard(staged)
    }

    @Test fun mediaStoreItemExportsWithInferredOffsetAndDetectsStaleTiles() = runBlocking {
        val instant = Instant.ofEpochSecond(System.currentTimeMillis() / 1000 - 120)
        val local = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss").format(instant.atOffset(ZoneOffset.ofHoursMinutes(5, 30)))
        val file = fixtures.write("store.jpg", 320, 240, fixtures.photo(320, 240, 30), Bitmap.CompressFormat.JPEG, 92)
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, local)
            setAttribute(ExifInterface.TAG_MAKE, "MJ Camera")
            saveAttributes()
        }
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "mj-edit-${System.nanoTime()}.jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/mj-edit-test/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        inserted += uri
        checkNotNull(resolver.openOutputStream(uri)).use { output -> file.inputStream().use { it.copyTo(output) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        val deadline = SystemClock.elapsedRealtime() + 10_000
        var row = checkNotNull(row(uri))
        while ((row.dateTaken == null || row.tile.size != file.length()) && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(100)
            row = checkNotNull(row(uri))
        }
        assertEquals("scanner DATE_TAKEN", instant.toEpochMilli(), row.dateTaken)
        val tile = row.tile

        engine.open(tile, 1000, 1000).value().use {
            assertEquals(320 to 240, it.source.width to it.source.height)
            assertEquals("image/jpeg", it.source.sourceMimeType)
        }
        assertEquals(EditFailure.SOURCE_CHANGED, engine.export(tile.copy(generationModified = tile.generationModified - 1),
            EditRecipe(EditCrop(0, 0, 320, 240), tone = ToneColor(exposure = 5)), EditMetadataPolicy.KEEP).failure())
        assertEquals(EditFailure.SOURCE_CHANGED, engine.export(tile.copy(size = tile.size + 1),
            EditRecipe(EditCrop(0, 0, 320, 240), tone = ToneColor(exposure = 5)), EditMetadataPolicy.KEEP).failure())
        assertEquals(emptyList<java.io.File>(), fixtures.stagedFiles())

        val staged = engine.export(tile, EditRecipe(EditCrop(10, 20, 310, 220), EditOrientation(1)), EditMetadataPolicy.KEEP).value()
        assertEquals(200 to 300, staged.width to staged.height)
        val exif = ExifInterface(staged.file)
        assertEquals(local, exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals("+05:30", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
        assertEquals("MJ Camera", exif.getAttribute(ExifInterface.TAG_MAKE))
        assertNull(exif.latLong)
        engine.discard(staged)
        assertEquals(emptyList<java.io.File>(), fixtures.stagedFiles())

        val withOffset = fixtures.write("offset.jpg", 64, 48, fixtures.photo(64, 48, 31), Bitmap.CompressFormat.JPEG, 90)
        ExifInterface(withOffset).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, local)
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "-02:00")
            saveAttributes()
        }
        val kept = StillEditCore(context).export(fixtures.uri(withOffset), null, EditRecipe(EditCrop(0, 0, 64, 48), EditOrientation(2)),
            instant.toEpochMilli()).value()
        assertEquals("-02:00", ExifInterface(kept.file).getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
        val noTaken = StillEditCore(context).export(fixtures.uri(file), null, EditRecipe(EditCrop(0, 0, 320, 240), EditOrientation(2)), null).value()
        assertNull(ExifInterface(noTaken.file).getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
        val implausible = StillEditCore(context).export(fixtures.uri(file), null, EditRecipe(EditCrop(0, 0, 320, 240), EditOrientation(2)),
            instant.toEpochMilli() + 7 * 60_000).value()
        assertNull(ExifInterface(implausible.file).getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
    }
}
