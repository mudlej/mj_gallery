package com.mudlej.mjgallery.media.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoExportPlanTest {
    private val facts = VideoFacts(
        containerMimeType = "video/mp4", videoMimeType = "video/avc", audioMimeType = "audio/mp4a-latm",
        width = 640, height = 360, codedWidth = 640, codedHeight = 360, rotation = 0, durationMs = 4000, videoDurationUs = 4_000_000,
        frameRate = 30.0, videoBitrate = 2_000_000, hdr = false, hdrEncoderAvailable = false, encoders = ALL, sizeBytes = 10_000_000,
    )
    private val full = EditCrop(0, 0, 640, 360)
    private val orientations = (0..3).flatMap { listOf(EditOrientation(it, false), EditOrientation(it, true)) }

    private enum class Audio(val volume: Int = 100) { KEPT, MUTED, HALF(50), BOOSTED(150), MAX(200), NONE }

    private fun plan(recipe: EditRecipe, source: VideoFacts = facts) = VideoExportPlanner.plan(source, recipe).fold({ throw AssertionError("$it") }, { it })

    private fun failure(recipe: EditRecipe, source: VideoFacts = facts) =
        VideoExportPlanner.plan(source, recipe).fold({ it.failure }, { throw AssertionError("Expected failure, got $it") })

    private fun recipe(crop: EditCrop = full, orientation: EditOrientation = EditOrientation(), start: Long = 0, end: Long = 4000,
        muted: Boolean = false, volume: Int = 100) = EditRecipe(crop, orientation, video = VideoEdit(start, end, muted, volume))

    @Test fun `every crop, orientation, range and audio combination gives the documented decision`() {
        var cases = 0
        for (crop in listOf(full, EditCrop(100, 40, 420, 280))) for (orientation in orientations) for (start in listOf(0L, 1050L))
            for (end in listOf(4000L, 3000L)) for (audio in Audio.entries) {
                val source = if (audio == Audio.NONE) facts.copy(audioMimeType = null) else facts
                val plan = plan(recipe(crop, orientation, start, end, audio == Audio.MUTED, audio.volume), source)
                val label = "$crop $orientation $start..$end $audio"
                val cropped = crop != full
                val transcode = cropped || orientation.mirrored || start > 0
                assertEquals(transcode, plan.transcodeVideo, label)
                val mode = when (audio) {
                    Audio.KEPT -> VideoAudioMode.KEPT
                    Audio.MUTED, Audio.NONE -> VideoAudioMode.REMOVED
                    Audio.HALF, Audio.BOOSTED, Audio.MAX -> VideoAudioMode.TRANSCODED
                }
                assertEquals(mode, plan.audio, label)
                assertEquals(if (mode == VideoAudioMode.TRANSCODED) audio.volume / 100f else null, plan.gain, label)
                assertEquals(if (mode == VideoAudioMode.REMOVED) null else "audio/mp4a-latm", plan.audioMimeType, label)
                val size = EditGeometry.displaySize(crop.width, crop.height, orientation)
                assertEquals(size, PixelSize(plan.width, plan.height), label)
                val effects = buildList {
                    if (cropped) add(VideoExportPlanner.ndc(crop, 640, 360))
                    if (orientation.mirrored) add(VideoEffectStep.Mirror)
                    if (orientation.quarterTurns != 0) add(VideoEffectStep.Rotate(listOf(0, 270, 180, 90)[orientation.quarterTurns]))
                    if (transcode) add(VideoEffectStep.Size(size.width, size.height))
                }
                assertEquals(effects, plan.effects, label)
                assertEquals(transcode, plan.videoBitrate != null, label)
                assertEquals("video/avc", plan.videoMimeType, label)
                assertEquals(VideoHdrMode.KEEP, plan.hdr, label)
                assertEquals(start * 1000, plan.clipStartUs, label)
                assertEquals(if (end == 4000L) null else end * 1000, plan.clipEndUs, label)
                assertEquals((end - start) * 1000, plan.expectedVideoDurationUs, label)
                assertEquals(emptySet<EditWarning>(), plan.warnings, label)
                val identity = !cropped && orientation.isIdentity && start == 0L && end == 4000L && (audio == Audio.KEPT || audio == Audio.NONE)
                assertEquals(identity, plan.isIdentity, label)
                cases++
            }
        assertEquals(2 * 8 * 2 * 2 * 6, cases)
    }

    @Test fun `every volume other than full re-encodes the audio with its own gain`() {
        for (volume in listOf(0, 1, 35, 99, 101, 150, 199, 200)) {
            val plan = plan(recipe(volume = volume))
            assertEquals(VideoAudioMode.TRANSCODED, plan.audio, "$volume")
            assertEquals(volume / 100f, plan.gain, "$volume")
            assertFalse(plan.transcodeVideo, "$volume")
            assertFalse(plan.isIdentity, "$volume")
            assertEquals(emptySet<EditWarning>(), plan.warnings, "$volume")
        }
        plan(recipe(volume = 180), facts.copy(audioMimeType = "audio/ac3")).let {
            assertEquals(1.8f, it.gain)
            assertEquals("audio/mp4a-latm", it.audioMimeType)
            assertEquals(setOf(EditWarning.AUDIO_REENCODED), it.warnings)
        }
        assertEquals(VideoAudioMode.REMOVED, plan(recipe(volume = 200, muted = true)).audio)
        assertNull(plan(recipe(volume = 200, muted = true)).gain)
        assertTrue(plan(recipe(volume = 200, end = 4000), facts.copy(audioMimeType = null)).isIdentity)
        assertThrows(IllegalArgumentException::class.java) { VideoEdit(0, 4000, volume = 201) }
        assertThrows(IllegalArgumentException::class.java) { VideoEdit(0, 4000, volume = -1) }
        assertEquals(200, VideoEdit(0, 4000, volume = VIDEO_MAX_VOLUME).volume)
    }

    @Test fun `a pure rotation keeps the video transmuxed with one counter-clockwise rotation`() {
        listOf(1 to 270, 2 to 180, 3 to 90).forEach { (turns, degrees) ->
            val plan = plan(recipe(orientation = EditOrientation(turns)))
            assertFalse(plan.transcodeVideo)
            assertEquals(listOf(VideoEffectStep.Rotate(degrees)), plan.effects)
            assertNull(plan.videoBitrate)
            assertEquals(if (turns % 2 == 1) 360 to 640 else 640 to 360, plan.width to plan.height)
        }
    }

    @Test fun `crop edges are normalised device coordinates with y up`() {
        assertEquals(VideoEffectStep.Crop(-1f, 1f, -1f, 1f), VideoExportPlanner.ndc(full, 640, 360))
        assertEquals(VideoEffectStep.Crop(-0.5f, 0.5f, -0.5f, 0.5f), VideoExportPlanner.ndc(EditCrop(160, 90, 480, 270), 640, 360))
        assertEquals(VideoEffectStep.Crop(-1f, 0f, 0f, 1f), VideoExportPlanner.ndc(EditCrop(0, 0, 320, 180), 640, 360))
        assertEquals(VideoEffectStep.Crop(0f, 1f, -1f, 0f), VideoExportPlanner.ndc(EditCrop(320, 180, 640, 360), 640, 360))
        val edge = VideoExportPlanner.ndc(EditCrop(64, 36, 576, 324), 640, 360)
        assertEquals(VideoEffectStep.Crop(-0.8f, 0.8f, -0.8f, 0.8f), edge)
        val crop = VideoExportPlanner.ndc(EditCrop(2, 2, 1918, 1078), 1920, 1080)
        assertEquals(1916, Math.round(1920 * (crop.right - crop.left) / 2))
        assertEquals(1076, Math.round(1080 * (crop.top - crop.bottom) / 2))
    }

    @Test fun `odd crop sizes are refused but an odd full frame is accepted`() {
        assertEquals(EditFailure.UNSUPPORTED, failure(recipe(crop = EditCrop(0, 0, 321, 180))))
        assertEquals(EditFailure.UNSUPPORTED, failure(recipe(crop = EditCrop(0, 0, 320, 181))))
        val odd = facts.copy(width = 641, height = 361, codedWidth = 641, codedHeight = 361)
        assertEquals(641 to 361, plan(recipe(crop = EditCrop(0, 0, 641, 361), start = 500), odd).let { it.width to it.height })
    }

    @Test fun `a recipe that no longer fits the source is a source change`() {
        assertEquals(EditFailure.SOURCE_CHANGED, failure(recipe(end = 4001)))
        assertEquals(EditFailure.SOURCE_CHANGED, failure(recipe(crop = EditCrop(0, 0, 642, 360))))
        assertEquals(EditFailure.SOURCE_CHANGED, failure(recipe(crop = EditCrop(-2, 0, 320, 360))))
        assertEquals(EditFailure.UNSUPPORTED, failure(EditRecipe(full, tone = ToneColor(exposure = 1), video = VideoEdit(0, 4000))))
    }

    @Test fun `the minimum length is two frames or one tenth of a second`() {
        assertEquals(EditFailure.UNSUPPORTED, failure(recipe(start = 1000, end = 1099)))
        assertEquals(100_000L, plan(recipe(start = 1000, end = 1100)).expectedVideoDurationUs)
        val slow = facts.copy(frameRate = 10.0)
        assertEquals(EditFailure.UNSUPPORTED, failure(recipe(start = 0, end = 199), slow))
        assertEquals(200_000L, plan(recipe(start = 0, end = 200), slow).expectedVideoDurationUs)
        val unknown = facts.copy(frameRate = 0.0)
        assertEquals(100_000L, plan(recipe(end = 100), unknown).expectedVideoDurationUs)
    }

    @Test fun `a missing video edit means the whole range`() {
        val plan = plan(EditRecipe(full, EditOrientation(1)))
        assertNull(plan.clipEndUs)
        assertEquals(0L, plan.clipStartUs)
        assertFalse(plan.isIdentity)
        assertTrue(plan(EditRecipe(full)).isIdentity)
    }

    @Test fun `warnings name every loss before the export starts`() {
        assertEquals(setOf(EditWarning.FORMAT_CONVERSION), plan(recipe(end = 3000), facts.copy(containerMimeType = "video/quicktime")).warnings)
        assertEquals(setOf(EditWarning.LOCATION_NOT_READABLE), plan(recipe(end = 3000), facts.copy(locationReadable = false)).warnings)
        assertEquals(setOf(EditWarning.EXTRA_METADATA_NOT_KEPT), plan(recipe(end = 3000), facts.copy(extraTracks = true)).warnings)
        val hdr = facts.copy(hdr = true)
        plan(recipe(start = 500), hdr).let {
            assertEquals(VideoHdrMode.TONE_MAP_TO_SDR, it.hdr)
            assertEquals(setOf(EditWarning.HDR_NOT_KEPT), it.warnings)
        }
        plan(recipe(orientation = EditOrientation(1)), hdr).let {
            assertEquals(VideoHdrMode.KEEP, it.hdr)
            assertEquals(emptySet<EditWarning>(), it.warnings)
        }
        plan(recipe(start = 500), hdr.copy(hdrEncoderAvailable = true)).let {
            assertEquals(VideoHdrMode.KEEP, it.hdr)
            assertEquals(emptySet<EditWarning>(), it.warnings)
        }
        plan(recipe(end = 3000), facts.copy(videoMimeType = "video/x-vnd.on2.vp8", containerMimeType = "video/x-matroska")).let {
            assertTrue(it.transcodeVideo)
            assertEquals("video/avc", it.videoMimeType)
            assertEquals(setOf(EditWarning.FORMAT_CONVERSION, EditWarning.VIDEO_REENCODED), it.warnings)
        }
        plan(recipe(start = 500), facts.copy(videoMimeType = "video/hevc", encoders = ALL - "video/hevc")).let {
            assertEquals("video/avc", it.videoMimeType)
            assertEquals(setOf(EditWarning.VIDEO_REENCODED), it.warnings)
        }
        plan(recipe(end = 3000), facts.copy(audioMimeType = "audio/ac3")).let {
            assertEquals(VideoAudioMode.TRANSCODED, it.audio)
            assertNull(it.gain)
            assertEquals("audio/mp4a-latm", it.audioMimeType)
            assertEquals(setOf(EditWarning.AUDIO_REENCODED), it.warnings)
        }
        plan(recipe(end = 3000, muted = true), facts.copy(audioMimeType = "audio/ac3")).let {
            assertEquals(VideoAudioMode.REMOVED, it.audio)
            assertEquals(emptySet<EditWarning>(), it.warnings)
        }
        plan(recipe(end = 3000, volume = 50), facts.copy(audioMimeType = "audio/opus")).let {
            assertEquals("audio/opus", it.audioMimeType)
            assertEquals(emptySet<EditWarning>(), it.warnings)
        }
    }

    @Test fun `bitrate is the higher of the density floor and the scaled source rate`() {
        assertEquals(666_667, plan(recipe(crop = EditCrop(100, 40, 420, 280))).videoBitrate)
        assertEquals(322_560, plan(recipe(crop = EditCrop(100, 40, 420, 280)), facts.copy(videoBitrate = 0)).videoBitrate)
        assertEquals(967_680, plan(recipe(start = 10), facts.copy(videoBitrate = 500_000)).videoBitrate)
        assertEquals(2_000_000, plan(recipe(start = 10)).videoBitrate)
    }

    @Test fun `the encoder's bitrate range is applied in the plan`() {
        val plan = plan(recipe(start = 10))
        val margin = 16L shl 20
        VideoExportPlanner.forEncoder(plan, 64_000..1_500_000).let {
            assertEquals(1_500_000, it.videoBitrate)
            assertEquals(Math.round((1_500_000 + 192_000) * (3.99) / 8 * 1.2) + margin, it.stagingBytes)
        }
        assertEquals(3_000_000, VideoExportPlanner.forEncoder(plan, 3_000_000..9_000_000).videoBitrate)
        assertEquals(plan, VideoExportPlanner.forEncoder(plan, 1..Int.MAX_VALUE))
        val transmux = plan(recipe(end = 3000))
        assertEquals(transmux, VideoExportPlanner.forEncoder(transmux, 1..2))
    }

    @Test fun `staging estimates follow the source size for a transmux and the bitrate for a transcode`() {
        val margin = 16L shl 20
        assertEquals(8_250_000 + margin, plan(recipe(end = 3000)).stagingBytes)
        val transcode = plan(recipe(start = 1000, end = 3000))
        assertEquals(Math.round((2_000_000 + 192_000) * 2.0 / 8 * 1.2) + margin, transcode.stagingBytes)
    }

    @Test fun `duration tolerance is one and a half frames or fifty milliseconds`() {
        assertEquals(50_000L, plan(recipe(end = 3000)).durationToleranceUs)
        assertEquals(62_500L, plan(recipe(end = 3000), facts.copy(frameRate = 24.0)).durationToleranceUs)
        assertEquals(1_000_000L, plan(recipe(start = 500, end = 3000), facts.copy(videoDurationUs = 1_500_000)).expectedVideoDurationUs)
        assertEquals(EditFailure.UNSUPPORTED, failure(recipe(start = 2000, end = 3000), facts.copy(videoDurationUs = 1_500_000)))
    }

    @Test fun `containers are sniffed from the first bytes`() {
        fun ftyp(brand: String) = byteArrayOf(0, 0, 0, 24) + "ftyp$brand".toByteArray(Charsets.ISO_8859_1)
        assertEquals("video/mp4", VideoContainers.sniff(ftyp("isom")))
        assertEquals("video/mp4", VideoContainers.sniff(ftyp("mp42")))
        assertEquals("video/quicktime", VideoContainers.sniff(ftyp("qt  ")))
        assertEquals("video/3gpp", VideoContainers.sniff(ftyp("3gp4")))
        assertEquals("video/3gpp", VideoContainers.sniff(ftyp("3gp6")))
        assertEquals("video/3gpp2", VideoContainers.sniff(ftyp("3g2a")))
        assertEquals("video/x-m4v", VideoContainers.sniff(ftyp("M4V ")))
        assertEquals("video/quicktime", VideoContainers.sniff(byteArrayOf(0, 0, 0, 8) + "moov".toByteArray()))
        val ebml = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte(), 0x9F.toByte(), 0x42, 0x82.toByte(), 0x84.toByte())
        assertEquals("video/webm", VideoContainers.sniff(ebml + "webm".toByteArray()))
        assertEquals("video/x-matroska", VideoContainers.sniff(ebml + "matroska".toByteArray()))
        assertNull(VideoContainers.sniff("RIFF....AVI ".toByteArray()))
        assertNull(VideoContainers.sniff(ByteArray(3)))
    }

    @Test fun `retriever dates parse in UTC and pre-1970 values count as absent`() {
        assertEquals(1_614_834_367_000L, VideoContainers.date("20210304T050607.000Z"))
        assertEquals(1_614_834_367_000L, VideoContainers.date("20210304T050607"))
        assertNull(VideoContainers.date("19040101T000000.000Z"))
        assertNull(VideoContainers.date(""))
        assertNull(VideoContainers.date("garbage"))
        assertEquals(1_614_834_367_000L, VideoContainers.mp4Date(1_614_834_367L + 2_082_844_800L))
        assertNull(VideoContainers.mp4Date(0))
    }

    private companion object {
        val ALL = VideoOutputFormat.entries.flatMap { it.video + it.audio }.toSet() + setOf("audio/ac3", "audio/mpeg")
    }
}
