package com.mudlej.mjgallery.media.edit

import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.RandomAccessFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoKeyFrameProofTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)

    @After fun cleanUp() = fixtures.cleanUp()

    private fun prove(file: File) {
        val name = file.name
        val (format, coded) = VideoSampleTables.platform(file)
        val media3 = VideoSampleTables.media3(file)
        assertEquals("$name sample count", coded.size, media3.size)
        val rank = coded.map { it.timeUs }.sorted().withIndex().associate { (index, time) -> time to index }
        val syncs = coded.indices.filter { coded[it].sync }
        assertEquals("$name key flags", syncs, media3.indices.filter { media3[it].sync })
        val candidates = (syncs + syncs.take(2).map { it + 1 }).filter { it < coded.size }.distinct().sorted()
        val reference = VideoSampleTables.pictures(format, coded)
        assertTrue("$name decodes whole", coded.all { reference[it.timeUs]?.get(0) == rank.getValue(it.timeUs) % 256 })
        var safe = 0
        for (index in candidates) {
            val end = syncs.firstOrNull { it > index } ?: coded.size
            val run = coded.subList(index, end)
            val decoded = VideoSampleTables.pictures(format, run)
            val proven = run.all { VideoSampleTables.same(decoded[it.timeUs], reference[it.timeUs]) }
            val cut = RandomAccessFile(file, "r").use { VideoExtraction.cut(it.channel, media3[index].timeUs) }
            val answer = cut != null && cut.firstKeptUs == media3[index].timeUs && cut.firstKeptClean
            val wrong = run.filter { !VideoSampleTables.same(decoded[it.timeUs], reference[it.timeUs]) }
                .map { "${rank[it.timeUs]}->${decoded[it.timeUs]?.get(0)}" }
            Log.i(TAG, "$name picture $index at ${media3[index].timeUs} key ${coded[index].sync}: probe clean $answer, seek lands " +
                "${cut?.firstKeptLands}, decoding " +
                "${if (proven) "exact" else "wrong ${wrong.take(6)}"} over ${run.size}")
            assertEquals("$name picture $index", proven, answer)
            if (answer && cut?.firstKeptLands == true) safe++
        }
        Log.i(TAG, "$name: ${candidates.size} starts, $safe safe cuts, ${syncs.size} key frames")
        assertTrue("$name has key frames", syncs.isNotEmpty())
    }

    private fun asset(name: String) = prove(VideoAssets.copy(fixtures, name))

    @Test fun closedGroupsWithBFramesAndEditList() = asset("mp4-h264-bframes.mp4")

    @Test fun closedGroupsWithBFramesWithoutEditList() = asset("mp4-h264-bframes-noedit.mp4")

    @Test fun openGroups() = asset("mp4-h264-opengop.mp4")

    @Test fun longGroup() = asset("mp4-h264-longgop.mp4")

    @Test fun everyPictureKey() = asset("mp4-h264-intra.mp4")

    @Test fun hevcOpenGroups() = asset("mp4-hevc-opengop.mp4")

    @Test fun hevcClosedGroups() = asset("mp4-hevc-closed.mp4")

    @Test fun matroska() = asset("mkv-h264-aac.mkv")

    @Test fun webm() = asset("webm-vp9-opus.webm")

    @Test fun threeGpp() = asset("3gp-h264-aac.3gp")

    @Test fun deviceAvc() = prove(fixtures.clip("device-avc.mp4"))

    @Test fun deviceAvcHigh() = prove(fixtures.clip("device-avc-high.mp4", encoding = HIGH))

    @Test fun deviceAvcRotated() = prove(fixtures.clip("device-avc-rotated.mp4", rotation = 90, encoding = HIGH))

    @Test fun deviceHevc() = prove(fixtures.clip("device-hevc.mp4", width = 480, height = 270, encoding = HEVC))

    internal companion object {
        const val TAG = "VideoKeyFrameProof"
        val HIGH = VideoFixtures.Encoding(profile = MediaCodecInfo.CodecProfileLevel.AVCProfileHigh, colour = true)
        val HEVC = VideoFixtures.Encoding(mime = MediaFormat.MIMETYPE_VIDEO_HEVC, colour = true)
    }
}
