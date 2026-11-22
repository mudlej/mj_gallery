package com.mudlej.mjgallery.media.edit

import android.content.ContentValues
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.media3.common.C
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.media.edit.VideoAssets.has
import com.mudlej.mjgallery.media.privacy.Mp4Inspect
import com.mudlej.mjgallery.media.privacy.WebmInspect
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoContainerExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun recipe(width: Int = 320, height: Int = 180, crop: EditCrop = EditCrop(0, 0, width, height),
        orientation: EditOrientation = EditOrientation(), start: Long = 0, end: Long = 3000, muted: Boolean = false, volume: Int = 100) =
        EditRecipe(crop, orientation, video = VideoEdit(start, end, muted, volume))

    private suspend fun export(file: File, recipe: EditRecipe, policy: EditMetadataPolicy = EditMetadataPolicy.KEEP) =
        core.export(fixtures.uri(file), fixtures.uri(file), recipe, policy = policy).value()

    private suspend fun plan(file: File, recipe: EditRecipe) = core.planSave(fixtures.uri(file), fixtures.uri(file), recipe)

    private fun durationMs(file: File) = VideoFixtures.video(file).getLong(MediaFormat.KEY_DURATION) / 1000

    private fun codeAt(file: File, timeUs: Long) = VideoFixtures.code(VideoFixtures.frameAt(file, timeUs))

    private fun videoSamples(file: File): List<Pair<Long, Int>> {
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            extractor.selectTrack((0 until extractor.trackCount).first { extractor.getTrackFormat(it).mime().startsWith("video/") })
            val buffer = java.nio.ByteBuffer.allocate(1 shl 20)
            return buildList {
                while (extractor.sampleTrackIndex >= 0) {
                    val size = extractor.readSampleData(buffer, 0)
                    val bytes = ByteArray(size).also { buffer.position(0); buffer.get(it) }
                    add(extractor.sampleTime / 1000 to bytes.contentHashCode())
                    extractor.advance()
                }
            }
        } finally {
            extractor.release()
        }
    }

    private fun times(file: File): List<Long> {
        val extractor = android.media.MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            extractor.selectTrack((0 until extractor.trackCount).first { extractor.getTrackFormat(it).mime().startsWith("video/") })
            return buildList {
                while (extractor.sampleTrackIndex >= 0 && size < 60) {
                    add(extractor.sampleTime / 1000)
                    extractor.advance()
                }
            }
        } finally {
            extractor.release()
        }
    }

    private fun inspectWebm(file: File) = RandomAccessFile(file, "r").use { WebmInspect.inspect(it.channel) }

    @Test fun webmTrimIsCopiedIntoWebmThatPlaysAndPassesTheInspector() = runBlocking {
        val source = VideoAssets.copy(fixtures, "webm-vp9-opus.webm")
        val saved = plan(source, recipe()).value()
        assertEquals(VideoSavePlan(emptySet(), "video/webm", VideoCodecs.VP9, VideoCodecs.OPUS), saved)
        for (policy in EditMetadataPolicy.entries) {
            val staged = export(source, recipe(), policy)
            assertEquals("video/webm" to "webm", staged.mimeType to staged.extension)
            assertTrue(staged.file.name.endsWith(".webm"))
            inspectWebm(staged.file)
            assertEquals(VideoCodecs.VP9, VideoFixtures.video(staged.file).mime())
            assertEquals(VideoCodecs.OPUS, checkNotNull(VideoFixtures.audio(staged.file)).mime())
            assertTrue("${durationMs(staged.file)}", durationMs(staged.file) in 2950..3060)
            assertArrayEquals(VideoFixtures.firstVideoSample(source), VideoFixtures.firstVideoSample(staged.file))
            Log.i(TAG, "WebM copy video times ${times(staged.file)}; source ${times(source)}")
            assertEquals(0, codeAt(staged.file, 0))
            val copied = videoSamples(staged.file).map { it.second }
            assertTrue("${copied.size}", copied.size in 89..91)
            assertEquals(videoSamples(source).map { it.second }.take(copied.size), copied)
            assertNull(VideoFixtures.metadata(staged.file, MediaMetadataRetriever.METADATA_KEY_DATE))
            val played = VideoAssets.play(context, staged.file)
            assertTrue("${played.durationMs}", played.durationMs in 2900..3100)
            assertTrue(played.tracks.has(C.TRACK_TYPE_VIDEO) && played.tracks.has(C.TRACK_TYPE_AUDIO))
            core.discard(staged.file)
        }
    }

    @Test fun webmReencodeStaysWithinWebmCodecs() = runBlocking {
        val source = VideoAssets.copy(fixtures, "webm-vp9-opus.webm")
        val facts = core.probe(fixtures.uri(source), null).value().facts
        Log.i(TAG, "encoders ${facts.encoders}")
        val start = recipe(start = 1050)
        val saved = plan(source, start).value()
        assertEquals("video/webm", saved.mimeType)
        val staged = export(source, start, EditMetadataPolicy.REMOVE)
        assertEquals("video/webm", staged.mimeType)
        inspectWebm(staged.file)
        assertEquals(saved.videoMimeType, VideoFixtures.video(staged.file).mime())
        assertEquals(32, codeAt(staged.file, 0))
        assertTrue("${durationMs(staged.file)}", durationMs(staged.file) in 1900..2010)
        assertTrue(VideoAssets.play(context, staged.file).tracks.has(C.TRACK_TYPE_VIDEO))
        val turned = export(source, recipe(orientation = EditOrientation(1), end = facts.durationMs))
        assertEquals(180 to 320, turned.width to turned.height)
        val format = VideoFixtures.video(turned.file)
        assertEquals(180 to 320, format.getInteger(MediaFormat.KEY_WIDTH) to format.getInteger(MediaFormat.KEY_HEIGHT))
        assertEquals(0, format.int(MediaFormat.KEY_ROTATION) ?: 0)
        val frame = VideoFixtures.frameAt(turned.file, 500_000)
        assertEquals(listOf(Swatch.BLUE, Swatch.RED, Swatch.YELLOW, Swatch.GREEN), listOf(VideoFixtures.swatch(frame, 22, 40),
            VideoFixtures.swatch(frame, 158, 40), VideoFixtures.swatch(frame, 22, 280), VideoFixtures.swatch(frame, 158, 280)))
    }

    @Test fun webmVorbisSoundChangeIsReencodedAsAWebmCodecAndNamed() = runBlocking {
        val source = VideoAssets.copy(fixtures, "webm-vp8-vorbis.webm")
        val louder = recipe(volume = 150)
        val saved = plan(source, louder).value()
        assertEquals("video/webm", saved.mimeType)
        assertEquals(VideoCodecs.VP8, saved.videoMimeType)
        if (saved.audioMimeType != VideoCodecs.VORBIS) assertTrue("$saved", EditWarning.AUDIO_REENCODED in saved.warnings)
        val staged = export(source, louder, EditMetadataPolicy.REMOVE)
        inspectWebm(staged.file)
        assertEquals(saved.audioMimeType, checkNotNull(VideoFixtures.audio(staged.file)).mime())
        assertArrayEquals(VideoFixtures.firstVideoSample(source), VideoFixtures.firstVideoSample(staged.file))
        assertTrue(VideoAssets.play(context, staged.file).tracks.has(C.TRACK_TYPE_AUDIO))
    }

    @Test fun threeGppStaysThreeGppAndMediaStoreFilesItSo() = runBlocking {
        val h263 = VideoAssets.copy(fixtures, "3gp-h263-aac.3gp")
        val copied = export(h263, recipe(176, 144))
        assertEquals("video/3gpp" to "3gp", copied.mimeType to copied.extension)
        assertEquals("ftyp3gp4", VideoAssets.brand(copied.file))
        assertArrayEquals(VideoFixtures.firstVideoSample(h263), VideoFixtures.firstVideoSample(copied.file))
        val avc = VideoAssets.copy(fixtures, "3gp-h264-aac.3gp")
        val trimmed = export(avc, recipe(start = 1050), EditMetadataPolicy.REMOVE)
        assertEquals("ftyp3gp6", VideoAssets.brand(trimmed.file))
        RandomAccessFile(trimmed.file, "r").use { Mp4Inspect.inspect(it.channel) }
        assertEquals(32, VideoFixtures.code(VideoFixtures.frame(trimmed.file, 0)))
        val louder = export(h263, recipe(176, 144, volume = 50))
        assertEquals("video/3gpp", louder.mimeType)
        assertEquals(VideoCodecs.AAC, checkNotNull(VideoFixtures.audio(louder.file)).mime())
        val cropped = recipe(176, 144, crop = EditCrop(0, 0, 160, 96))
        val saved = plan(h263, cropped).value()
        val reencoded = export(h263, cropped)
        assertEquals("video/3gpp", reencoded.mimeType)
        assertEquals(saved.videoMimeType, VideoFixtures.video(reencoded.file).mime())
        assertEquals(saved.videoMimeType != VideoCodecs.H263, EditWarning.VIDEO_REENCODED in saved.warnings)
        Log.i(TAG, "H.263 crop is written as ${saved.videoMimeType}; retriever MIME " +
            VideoFixtures.metadata(trimmed.file, MediaMetadataRetriever.METADATA_KEY_MIMETYPE))
        for (file in listOf(h263, avc, copied.file, trimmed.file)) {
            Log.i(TAG, "${file.name} brand ${VideoAssets.brand(file)}: retriever " +
                "${VideoFixtures.metadata(file, MediaMetadataRetriever.METADATA_KEY_MIMETYPE)}, MediaStore ${scannedMimeType(file, "3gp")}")
        }
        assertEquals(scannedMimeType(avc, "3gp"), scannedMimeType(trimmed.file, "3gp"))
        assertEquals(scannedMimeType(h263, "3gp"), scannedMimeType(copied.file, "3gp"))
    }

    private fun scannedMimeType(file: File, extension: String): String? {
        val resolver = context.contentResolver
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "mj-container-${System.nanoTime()}.$extension")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/mj-edit-test/")
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            checkNotNull(resolver.openOutputStream(uri)).use { output -> file.inputStream().use { it.copyTo(output) } }
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            val deadline = SystemClock.elapsedRealtime() + 15_000
            while (true) {
                val row = resolver.query(uri, arrayOf(MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DURATION), null, null, null)
                    ?.use { if (it.moveToFirst()) it.getString(0) to it.getLong(1) else null }
                if (row != null && row.second > 0 || SystemClock.elapsedRealtime() > deadline) return row?.first
                Thread.sleep(100)
            }
        } finally {
            resolver.delete(uri, null, null)
        }
    }

    @Test fun everyOtherContainerIsSavedAsMp4AndTheConversionIsNamed() = runBlocking {
        for (name in listOf("ts-h264-aac.ts", "avi-h264-mp3.avi", "flv-h264-aac.flv", "flv-h264-aac-noindex.flv", "mkv-h264-aac.mkv",
            "m4v-h264-aac.m4v", "mov-h264-aac.mov")) {
            val source = VideoAssets.copy(fixtures, name)
            val saved = plan(source, recipe()).value()
            Log.i(TAG, "$name: $saved")
            assertEquals(name, "video/mp4", saved.mimeType)
            assertTrue("$name $saved", EditWarning.FORMAT_CONVERSION in saved.warnings)
            assertEquals(name, name.startsWith("avi"), EditWarning.AUDIO_REENCODED in saved.warnings)
            val staged = export(source, recipe(), EditMetadataPolicy.REMOVE)
            assertEquals(name, "video/mp4" to "mp4", staged.mimeType to staged.extension)
            assertEquals(name, VideoCodecs.AVC, VideoFixtures.video(staged.file).mime())
            assertEquals(name, VideoCodecs.AAC, checkNotNull(VideoFixtures.audio(staged.file)).mime())
            assertEquals(name, 0, VideoFixtures.code(VideoFixtures.frame(staged.file, 0)))
            assertTrue("$name ${durationMs(staged.file)}", durationMs(staged.file) in 2950..3060)
            assertTrue(name, VideoAssets.play(context, staged.file).tracks.has(C.TRACK_TYPE_VIDEO))
            core.discard(staged.file)
        }
    }

    @Test fun whatTheDeviceCannotDecodeIsRefusedWithAReason() = runBlocking {
        for (name in listOf("ps-mpeg2-mp2.mpg", "avi-mjpeg-pcm.avi")) {
            val source = VideoAssets.copy(fixtures, name)
            val probed = core.probe(fixtures.uri(source), null).value()
            Log.i(TAG, "$name decodable ${probed.facts.videoDecodable} ${probed.facts.videoMimeType}")
            val size = probed.facts.width to probed.facts.height
            val trim = recipe(size.first, size.second)
            if (probed.facts.videoDecodable) {
                assertEquals(name, "video/mp4", export(source, trim.copy(video = trim.video?.copy(muted = true))).mimeType)
                continue
            }
            assertEquals(name, EditFailure.UNDECODABLE, core.open(fixtures.uri(source), null).failure())
            assertEquals(name, EditFailure.UNDECODABLE, plan(source, trim).failure())
            assertEquals(name, EditFailure.UNDECODABLE, core.export(fixtures.uri(source), null, trim).failure())
        }
        val ac3 = VideoAssets.copy(fixtures, "mkv-h264-ac3.mkv")
        val facts = core.probe(fixtures.uri(ac3), null).value().facts
        Log.i(TAG, "AC-3 decodable ${facts.audioDecodable}")
        if (!facts.audioDecodable) {
            assertEquals(EditFailure.AUDIO_UNDECODABLE, plan(ac3, recipe()).failure())
            assertEquals(EditFailure.AUDIO_UNDECODABLE, core.export(fixtures.uri(ac3), null, recipe()).failure())
        }
        val muted = export(ac3, recipe(muted = true))
        assertEquals("video/mp4", muted.mimeType)
        assertNull(VideoFixtures.audio(muted.file))
        assertEquals(emptyList<File>(), fixtures.stagedFiles() - muted.file)
    }

    private companion object {
        const val TAG = "VideoContainerExport"
    }
}
