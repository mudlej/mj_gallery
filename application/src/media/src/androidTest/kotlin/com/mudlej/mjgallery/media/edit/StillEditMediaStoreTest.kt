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
