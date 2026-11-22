package com.mudlej.mjgallery.media.edit

import android.media.MediaExtractor
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoProbeParityTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)

    @After fun cleanUp() = fixtures.cleanUp()

    private val renamed = mapOf("video/x-m4v" to "video/mp4", "video/3gpp2" to "video/3gpp")

    private fun compare(file: File, platformAudio: Boolean = true) {
        val uri = fixtures.uri(file)
        val old = checkNotNull(LegacyVideoSourceProbe.probe(context, uri)) { "legacy probe refused ${file.name}" }
        val new = VideoSourceProbe.probe(context, uri, uri)
        val facts = new.facts
        val oldRate = old.frameRate.takeIf { it > 0 } ?: VideoFacts.DEFAULT_FRAME_RATE
        val frameUs = 1_000_000.0 / oldRate
        Log.i(TAG, "${file.name}: legacy $old")
        Log.i(TAG, "${file.name}: media3 $facts ${new.metadata} rate ${new.audioSampleRate} channels ${new.audioChannels}")
        val name = file.name
        assertEquals(name, old.container, renamed[facts.containerMimeType] ?: facts.containerMimeType)
        assertEquals(name, old.videoMimeType, facts.videoMimeType)
        if (platformAudio) assertEquals(name, old.audioMimeType, facts.audioMimeType)
        else assertTrue("$name ${old.audioMimeType} ${facts.audioMimeType}", old.audioMimeType == null && facts.audioMimeType != null)
        assertEquals(name, old.width to old.height, facts.width to facts.height)
        assertEquals(name, old.rotation, facts.rotation)
        Log.i(TAG, "$name duration: platform ${old.durationMs}, media3 ${facts.durationMs}")
        assertTrue("$name duration ${old.durationMs} vs ${facts.durationMs}",
            abs(old.durationMs - facts.durationMs) * 1000 <= maxOf(frameUs, DURATION_SLACK_US))
        if (old.videoDurationUs > 0) {
            assertTrue("$name video duration ${old.videoDurationUs} vs ${facts.videoDurationUs}",
                facts.videoDurationUs == 0L || abs(old.videoDurationUs - facts.videoDurationUs) <= frameUs)
        }
        assertTrue("$name frame rate ${old.frameRate} vs ${facts.frameRate}", abs(oldRate - facts.effectiveFrameRate) <= oldRate * 0.01)
        val measured = videoBytes(file) * 8_000_000.0 / (facts.videoDurationUs.takeIf { it > 0 } ?: (facts.durationMs * 1000))
        Log.i(TAG, "$name bitrate: platform ${old.videoBitrate}, media3 ${facts.videoBitrate}, video samples $measured")
        if (facts.containerMimeType in VideoContainers.ISO) {
            assertTrue("$name bitrate ${facts.videoBitrate} vs samples $measured", abs(facts.videoBitrate - measured) <= measured * 0.02)
            assertTrue("$name bitrate ${old.videoBitrate} under the samples' ${facts.videoBitrate}", old.videoBitrate >= facts.videoBitrate * 0.98)
        } else {
            assertTrue("$name bitrate ${facts.videoBitrate} vs samples $measured", facts.videoBitrate in (measured * 0.9).toLong()..
                (measured * 1.6).toLong())
        }
        assertEquals(name, old.hdr, facts.hdr)
        if (platformAudio) {
            assertEquals(name, old.audioSampleRate, new.audioSampleRate)
            assertEquals(name, old.audioChannels, new.audioChannels)
        }
        assertEquals(name, old.extraTracks, facts.extraTracks)
        assertEquals(name, old.createdMs, new.metadata.createdMs)
        when (val location = old.location) {
            is ContainerLocation.Found -> {
                val found = checkNotNull(new.metadata.location) { name }
                assertTrue("$name $found", abs(found.latitude - location.coordinates.latitude) < 1e-4 &&
                    abs(found.longitude - location.coordinates.longitude) < 1e-4)
            }
            ContainerLocation.Unparsed -> assertTrue(name, !facts.locationReadable)
            ContainerLocation.Absent -> assertNull(name, new.metadata.location)
        }
    }

    private fun videoBytes(file: File): Long {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.path)
            extractor.selectTrack((0 until extractor.trackCount).first { extractor.getTrackFormat(it).mime().startsWith("video/") })
            val buffer = ByteBuffer.allocate(4 shl 20)
            var total = 0L
            while (true) {
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) return total
                total += size
                extractor.advance()
            }
        } finally {
            extractor.release()
        }
    }

    @Test fun generatedClipsMatch() {
        compare(fixtures.clip("plain.mp4"))
        compare(fixtures.clip("silent.mp4", audio = false))
        compare(fixtures.clip("small.mp4", width = 320, height = 240, frames = 48, fps = 24))
        for (rotation in listOf(90, 180, 270)) compare(fixtures.clip("turned-$rotation.mp4", rotation = rotation))
        compare(fixtures.clip("located.mp4", location = 48.8566f to 2.3522f, createdUtcSeconds = 1_710_062_430L))
        compare(fixtures.clip("loci.mp4", createdUtcSeconds = 1_710_062_430L).also { fixtures.injectLoci(it, 48.8566, 2.3522) })
    }

    @Test fun hostClipsMatch() {
        listOf("mov-h264-aac.mov", "m4v-h264-aac.m4v", "3gp-h263-aac.3gp", "3gp-h264-aac.3gp", "mkv-h264-aac.mkv", "mkv-h264-aac-dated.mkv",
            "webm-vp9-opus.webm", "webm-vp9-opus-dated.webm", "webm-vp8-vorbis.webm", "mp4-hevc-hlg.mp4")
            .forEach { compare(VideoAssets.copy(fixtures, it)) }
        compare(VideoAssets.copy(fixtures, "mkv-h264-ac3.mkv"), platformAudio = false)
    }

    @Test fun containersThePlatformProbeRefusedAreRead() {
        for (name in listOf("ts-h264-aac.ts", "ps-mpeg2-mp2.mpg", "avi-h264-mp3.avi", "flv-h264-aac.flv", "flv-h264-aac-noindex.flv")) {
            val file = VideoAssets.copy(fixtures, name)
            assertNull(name, LegacyVideoSourceProbe.probe(context, fixtures.uri(file)))
            val media = RandomAccessFile(file, "r").use { VideoExtraction.read(it.channel) }
            Log.i(TAG, "$name: ${media?.container} ${media?.durationUs} seekable ${media?.seekable} " +
                media?.tracks?.map { "${it.type} ${it.format} ${it.durationUs} ${it.sampleTimesUs.take(12)}" })
            val facts = VideoSourceProbe.probe(context, fixtures.uri(file), fixtures.uri(file)).facts
            Log.i(TAG, "$name: media3 $facts")
            assertEquals(name, 320 to 180, facts.width to facts.height)
            assertTrue("$name ${facts.durationMs}", facts.durationMs in 3900..4100)
            assertTrue("$name ${facts.frameRate}", abs(facts.frameRate - 30.0) < 0.5)
            assertNotNull(name, facts.audioMimeType)
        }
    }

    private companion object {
        const val TAG = "VideoProbeParity"

        const val DURATION_SLACK_US = 100_000.0
    }
}
