package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoEditMediaStoreTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val fixtures = VideoFixtures(context)
    private val engine: VideoEditEngine = AndroidVideoEditEngine(context)
    private val inserted = mutableListOf<Uri>()

    @After fun cleanUp() {
        inserted.forEach { resolver.delete(it, null, null) }
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private class Row(val tile: MediaTile, val dateTaken: Long?)

    private fun row(uri: Uri): Row? {
        val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.GENERATION_MODIFIED, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_TAKEN)
        return resolver.query(uri, projection, null, null, null)?.use {
            if (!it.moveToFirst()) return null
            val key = checkNotNull(MediaKey.create("external_primary", MediaKind.VIDEO, ContentUris.parseId(uri)).getOrNull())
            val taken = if (it.isNull(8)) null else it.getLong(8)
            Row(MediaTile(key, it.getString(0), it.getString(1), it.getInt(2), it.getInt(3), it.getLong(4), taken ?: 0L, it.getLong(5),
                it.getLong(6), it.getLong(7)), taken)
        }
    }

    private fun insert(file: File, expectedTaken: Long?): Row {
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "mj-video-edit-${System.nanoTime()}.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/mj-edit-test/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        inserted += uri
        checkNotNull(resolver.openOutputStream(uri)).use { output -> file.inputStream().use { it.copyTo(output) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        val deadline = SystemClock.elapsedRealtime() + 15_000
        var row = checkNotNull(row(uri))
        while ((row.dateTaken != expectedTaken || row.tile.size != file.length() || row.tile.durationMillis <= 0) &&
            SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(100)
            row = checkNotNull(row(uri))
        }
        return row
    }

    @Test fun exportsKeepTheTimelineDateAndDetectStaleTiles() = runBlocking {
        val created = 1_614_834_367L
        val source = fixtures.clip("store.mp4", location = 37.4220f to -122.0841f, createdUtcSeconds = created)
        val row = insert(source, created * 1000)
        assertEquals("scanner DATE_TAKEN", created * 1000, row.dateTaken)
        val tile = row.tile
        assertTrue(engine.supports(tile.mimeType))
        assertTrue(engine.supports("video/x-matroska") && engine.supports("VIDEO/QUICKTIME") && engine.supports("video/avi"))
        assertFalse(engine.supports("image/jpeg"))
        assertNull(engine.check(tile))

        val session = engine.open(tile).value()
        try {
            assertEquals(640 to 360, session.source.width to session.source.height)
            assertEquals("video/mp4", session.source.sourceMimeType)
        } finally {
            withContext(Dispatchers.Main) { session.close() }
        }
        val duration = session.source.durationMs
        val trim = EditRecipe(EditCrop(0, 0, 640, 360), video = VideoEdit(0, 3000))
        val plan = engine.planSave(tile, trim).value()
        assertTrue("$plan", plan.warnings - EditWarning.LOCATION_NOT_READABLE == emptySet<EditWarning>())
        assertEquals("video/mp4", plan.mimeType)
        assertEquals(EditFailure.UNSUPPORTED, engine.planSave(tile, trim.copy(video = VideoEdit(0, 50))).failure())

        assertEquals(EditFailure.SOURCE_CHANGED, engine.export(tile.copy(generationModified = tile.generationModified - 1), trim, EditMetadataPolicy.KEEP) {}.failure())
        assertEquals(EditFailure.SOURCE_CHANGED, engine.export(tile.copy(size = tile.size + 1), trim, EditMetadataPolicy.KEEP) {}.failure())
        assertEquals(emptyList<File>(), fixtures.stagedFiles())

        for (recipe in listOf(trim, EditRecipe(EditCrop(0, 0, 320, 180), video = VideoEdit(500, duration)))) {
            val progress = mutableListOf<Int?>()
            val staged = engine.export(tile, recipe, EditMetadataPolicy.KEEP) { progress += it }.value()
            assertTrue(EditExports.activity.value.idle)
            assertTrue("$progress", progress.isNotEmpty() && progress.filterNotNull().all { it in 0..100 })
            val copy = insert(staged.file, created * 1000)
            assertEquals("$recipe DATE_TAKEN", row.dateTaken, copy.dateTaken)
            assertEquals(staged.width to staged.height, copy.tile.width to copy.tile.height)
            engine.discard(staged)
        }
        assertEquals(emptyList<File>(), fixtures.stagedFiles())
    }
}
