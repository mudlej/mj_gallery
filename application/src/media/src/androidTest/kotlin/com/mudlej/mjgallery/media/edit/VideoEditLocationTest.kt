package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.contentUri
import com.mudlej.mjgallery.media.details.parseIso6709
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoEditLocationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)
    private val engine: VideoEditEngine = AndroidVideoEditEngine(context)
    private val inserted = mutableListOf<Uri>()

    @Before fun grant() {
        listOf(Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.ACCESS_MEDIA_LOCATION).forEach {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it)
        }
    }

    @After fun cleanUp() {
        inserted.forEach { resolver.delete(it, null, null) }
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun location(file: File) = parseIso6709(VideoFixtures.metadata(file, MediaMetadataRetriever.METADATA_KEY_LOCATION))

    private fun assertLocation(latitude: Double, longitude: Double, file: File) {
        val found = checkNotNull(location(file)) { "no location in ${file.name}" }
        assertTrue("$found", VideoFixtures.near(latitude, found.latitude, 1.5e-4) && VideoFixtures.near(longitude, found.longitude, 1.5e-4))
        assertTrue("no ©xyz in ${file.name}", VideoFixtures.hasXyz(file))
    }

    @Test fun lociLocationIsCarriedAsXyz() = runBlocking {
        val source = fixtures.clip("loci.mp4", createdUtcSeconds = 1_710_062_430L)
        fixtures.injectLoci(source, 48.8566, 2.3522)
        assertNull("the retriever does not read loci", location(source))
        val probed = core.probe(fixtures.uri(source), fixtures.uri(source)).value()
        assertTrue(probed.facts.locationReadable)
        val found = checkNotNull(probed.metadata.location)
        assertTrue("$found", VideoFixtures.near(48.8566, found.latitude, 1e-4) && VideoFixtures.near(2.3522, found.longitude, 1e-4))
        val end = probed.facts.durationMs
        for (recipe in listOf(EditRecipe(EditCrop(0, 0, 640, 360), video = VideoEdit(0, end, muted = true)),
            EditRecipe(EditCrop(0, 0, 320, 180), video = VideoEdit(500, end)))) {
            val staged = core.export(fixtures.uri(source), fixtures.uri(source), recipe).value()
            assertLocation(48.8566, 2.3522, staged.file)
            assertEquals(1_710_062_430_000L, VideoContainers.date(VideoFixtures.metadata(staged.file, MediaMetadataRetriever.METADATA_KEY_DATE)))
            core.discard(staged.file)
        }
        val hidden = core.planSave(fixtures.uri(source), null, EditRecipe(EditCrop(0, 0, 640, 360), video = VideoEdit(0, end, muted = true))).value().warnings
        assertTrue("$hidden", EditWarning.LOCATION_NOT_READABLE in hidden)
    }

    @Test fun xyzLocationFromTheMuxerIsKept() = runBlocking {
        val source = fixtures.clip("xyz.mp4", location = -33.8568f to 151.2153f)
        assertTrue(VideoFixtures.hasXyz(source))
        val probed = core.probe(fixtures.uri(source), fixtures.uri(source)).value()
        val staged = core.export(fixtures.uri(source), fixtures.uri(source),
            EditRecipe(EditCrop(0, 0, 640, 360), EditOrientation(1), video = VideoEdit(0, probed.facts.durationMs, muted = true))).value()
        assertLocation(-33.8568, 151.2153, staged.file)
    }

    private fun row(uri: Uri): MediaTile? {
        val projection = arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT, MediaStore.MediaColumns.DURATION, MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.GENERATION_MODIFIED, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_TAKEN)
        return resolver.query(uri, projection, null, null, null)?.use {
            if (!it.moveToFirst()) return null
            val key = checkNotNull(MediaKey.create("external_primary", MediaKind.VIDEO, ContentUris.parseId(uri)).getOrNull())
            MediaTile(key, it.getString(0), it.getString(1), it.getInt(2), it.getInt(3), it.getLong(4), it.getLong(8), it.getLong(5),
                it.getLong(6), it.getLong(7))
        }
    }

    private fun demo(): Uri? {
        val collection = MediaStore.Video.Media.getContentUri("external_primary")
        return resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.OWNER_PACKAGE_NAME),
            "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
            arrayOf(DEMO, "Movies/mj-v1-loc/"), null)?.use {
            if (it.moveToFirst() && it.getString(1) != context.packageName) ContentUris.withAppendedId(collection, it.getLong(0)) else null
        }
    }

    private suspend fun exportKeepsLocation(tile: MediaTile) {
        val end = core.probe(tile.key.contentUri(), null).value().facts.durationMs
        val recipe = EditRecipe(EditCrop(0, 0, tile.width, tile.height), video = VideoEdit(0, end, muted = true))
        val warnings = engine.planSave(tile, recipe).value().warnings
        assertFalse("$warnings", EditWarning.LOCATION_NOT_READABLE in warnings)
        val staged = engine.export(tile, recipe, EditMetadataPolicy.KEEP) {}.value()
        assertLocation(48.8566, 2.3522, staged.file)
        assertEquals(1_710_062_430_000L, VideoContainers.date(VideoFixtures.metadata(staged.file, MediaMetadataRetriever.METADATA_KEY_DATE)))
        assertNull(VideoFixtures.audio(staged.file))
        engine.discard(staged)
    }

    @Test fun demoVideoKeepsLocationWhetherOwnedOrNot() = runBlocking {
        val shared = demo()
        assumeTrue("push $DEMO to /sdcard/Movies/mj-v1-loc/ first; video=${context.checkSelfPermission(Manifest.permission.READ_MEDIA_VIDEO)}" +
            " location=${context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION)}", shared != null)
        val foreign = checkNotNull(row(checkNotNull(shared)))
        exportKeepsLocation(foreign)

        val copy = checkNotNull(resolver.insert(MediaStore.Video.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "mj-v1-loc-${System.nanoTime()}.mp4")
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/mj-edit-test/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        inserted += copy
        val bytes = checkNotNull(resolver.openInputStream(MediaStore.setRequireOriginal(shared))).use { it.readBytes() }
        checkNotNull(resolver.openOutputStream(copy)).use { it.write(bytes) }
        resolver.update(copy, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        val deadline = SystemClock.elapsedRealtime() + 15_000
        var owned = checkNotNull(row(copy))
        while ((owned.durationMillis <= 0 || owned.size != bytes.size.toLong()) && SystemClock.elapsedRealtime() < deadline) {
            Thread.sleep(100)
            owned = checkNotNull(row(copy))
        }
        exportKeepsLocation(owned)
    }

    private companion object {
        const val DEMO = "VID_20240310_092030.mp4"
    }
}
