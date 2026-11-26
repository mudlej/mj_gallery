package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.media.edit.VideoCodecs.AAC
import com.mudlej.mjgallery.media.edit.VideoCodecs.AMR_NB
import com.mudlej.mjgallery.media.edit.VideoCodecs.AV1
import com.mudlej.mjgallery.media.edit.VideoCodecs.AVC
import com.mudlej.mjgallery.media.edit.VideoCodecs.H263
import com.mudlej.mjgallery.media.edit.VideoCodecs.HEVC
import com.mudlej.mjgallery.media.edit.VideoCodecs.OPUS
import com.mudlej.mjgallery.media.edit.VideoCodecs.VORBIS
import com.mudlej.mjgallery.media.edit.VideoCodecs.VP8
import com.mudlej.mjgallery.media.edit.VideoCodecs.VP9
import com.mudlej.mjgallery.media.edit.VideoOutputFormat.MP4
import com.mudlej.mjgallery.media.edit.VideoOutputFormat.THREE_GPP
import com.mudlej.mjgallery.media.edit.VideoOutputFormat.WEBM
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoContainerPlanTest {
    private val encoders = setOf(AVC, HEVC, H263, VP8, VP9, AV1, AAC, AMR_NB, OPUS)

    private fun source(container: String, video: String, audio: String?, rotation: Int = 0) = VideoFacts(
        containerMimeType = container, videoMimeType = video, audioMimeType = audio, width = 320, height = 180, codedWidth = 320,
        codedHeight = 180, rotation = rotation, durationMs = 4000, videoDurationUs = 4_000_000, frameRate = 30.0, videoBitrate = 500_000,
        hdr = false, hdrEncoderAvailable = false, encoders = encoders, sizeBytes = 200_000,
    )

    private val webm = source("video/webm", VP9, OPUS)
    private val endTrim = EditRecipe(EditCrop(0, 0, 320, 180), video = VideoEdit(0, 3000))
    private val crop = EditRecipe(EditCrop(0, 0, 160, 90), video = VideoEdit(0, 3000))
    private val louder = EditRecipe(EditCrop(0, 0, 320, 180), video = VideoEdit(0, 3000, volume = 150))
    private val start = EditRecipe(EditCrop(0, 0, 320, 180), video = VideoEdit(1000, 3000))
    private val turned = EditRecipe(EditCrop(0, 0, 320, 180), EditOrientation(1), video = VideoEdit(0, 4000))

    private fun plan(facts: VideoFacts, recipe: EditRecipe, unavailable: Set<String> = emptySet()) =
        VideoExportPlanner.plan(facts, recipe, unavailable).fold({ throw AssertionError("$it") }, { it })

    private fun failure(facts: VideoFacts, recipe: EditRecipe) =
        VideoExportPlanner.plan(facts, recipe).fold({ it.failure }, { throw AssertionError("Expected failure, got $it") })

    private class Row(val format: VideoOutputFormat, val transcode: Boolean, val video: String, val audio: VideoAudioMode,
        val audioMime: String?, val warnings: Set<EditWarning>)

    private fun assertRow(expected: Row, plan: VideoExportPlan, label: String) {
        assertEquals(expected.format, plan.format, label)
        assertEquals(expected.transcode, plan.transcodeVideo, label)
        assertEquals(expected.video, plan.videoMimeType, label)
        assertEquals(expected.audio, plan.audio, label)
        assertEquals(expected.audioMime, plan.audioMimeType, label)
        assertEquals(expected.warnings, plan.warnings, label)
        assertEquals(plan.format == WEBM, plan.portrait, label)
    }

    @Test fun `WebM stays WebM within its own codecs`() {
        assertRow(Row(WEBM, false, VP9, VideoAudioMode.KEPT, OPUS, emptySet()), plan(webm, endTrim), "end trim")
        assertRow(Row(WEBM, true, VP9, VideoAudioMode.KEPT, OPUS, emptySet()), plan(webm, crop), "crop")
        assertRow(Row(WEBM, false, VP9, VideoAudioMode.TRANSCODED, OPUS, emptySet()), plan(webm, louder), "volume")
        val vorbis = source("video/webm", VP8, VORBIS)
        assertRow(Row(WEBM, false, VP8, VideoAudioMode.KEPT, VORBIS, emptySet()), plan(vorbis, endTrim), "vp8 end trim")
        assertRow(Row(WEBM, false, VP8, VideoAudioMode.TRANSCODED, OPUS, setOf(EditWarning.AUDIO_REENCODED)), plan(vorbis, louder),
            "vorbis has no encoder here")
        assertRow(Row(WEBM, false, VP8, VideoAudioMode.TRANSCODED, VORBIS, emptySet()),
            plan(vorbis.copy(encoders = encoders + VORBIS), louder), "vorbis encoder")
        assertRow(Row(WEBM, true, VP8, VideoAudioMode.KEPT, OPUS, setOf(EditWarning.VIDEO_REENCODED)),
            plan(webm.copy(encoders = encoders - VP9), crop), "only VP8 can be encoded")
        assertRow(Row(WEBM, true, VP9, VideoAudioMode.KEPT, OPUS, setOf(EditWarning.VIDEO_REENCODED)),
            plan(source("video/webm", AV1, OPUS), endTrim), "AV1 is not written in WebM here")
    }

    @Test fun `a WebM that cannot be written within WebM codecs is saved as MP4 and named`() {
        val none = encoders - VP8 - VP9
        assertRow(Row(MP4, true, AVC, VideoAudioMode.KEPT, OPUS, setOf(EditWarning.FORMAT_CONVERSION, EditWarning.VIDEO_REENCODED)),
            plan(webm.copy(encoders = none), crop), "crop")
        assertRow(Row(MP4, true, AVC, VideoAudioMode.TRANSCODED, AAC, setOf(EditWarning.FORMAT_CONVERSION, EditWarning.VIDEO_REENCODED,
            EditWarning.AUDIO_REENCODED)), plan(source("video/webm", VP9, VORBIS).copy(encoders = none), crop), "vorbis is not kept in MP4")
        assertRow(Row(MP4, false, AV1, VideoAudioMode.KEPT, OPUS, setOf(EditWarning.FORMAT_CONVERSION)),
            plan(source("video/webm", AV1, OPUS).copy(encoders = none), endTrim), "AV1 copied into MP4")
        assertRow(Row(WEBM, false, VP9, VideoAudioMode.KEPT, OPUS, emptySet()), plan(webm.copy(encoders = none), endTrim),
            "a copy needs no encoder")
    }

    @Test fun `WebM has no rotation so a turn is drawn into the pixels`() {
        assertRow(Row(WEBM, true, VP9, VideoAudioMode.KEPT, OPUS, setOf(EditWarning.VIDEO_REENCODED)), plan(webm, turned), "quarter turn")
        val upright = source("video/webm", VP9, OPUS, rotation = 90).copy(width = 180, height = 320)
        assertRow(Row(WEBM, true, VP9, VideoAudioMode.KEPT, OPUS, setOf(EditWarning.VIDEO_REENCODED)),
            plan(upright, EditRecipe(EditCrop(0, 0, 180, 320), video = VideoEdit(0, 3000))), "turned source")
        assertFalse(plan(source("video/mp4", AVC, AAC), turned).transcodeVideo)
    }

    @Test fun `3GP stays 3GP and other codecs fall back within 3GP or to MP4`() {
        val clip = source("video/3gpp", H263, AMR_NB)
        assertRow(Row(THREE_GPP, false, H263, VideoAudioMode.KEPT, AMR_NB, emptySet()), plan(clip, endTrim), "end trim")
        assertRow(Row(THREE_GPP, false, H263, VideoAudioMode.TRANSCODED, AMR_NB, emptySet()), plan(clip, louder), "volume")
        assertRow(Row(THREE_GPP, true, H263, VideoAudioMode.KEPT, AMR_NB, emptySet()), plan(clip, crop), "crop")
        assertRow(Row(THREE_GPP, true, AVC, VideoAudioMode.KEPT, AMR_NB, setOf(EditWarning.VIDEO_REENCODED)),
            plan(clip, crop, unavailable = setOf(H263)), "the H.263 encoder cannot write this size")
        assertRow(Row(THREE_GPP, false, H263, VideoAudioMode.TRANSCODED, AAC, setOf(EditWarning.AUDIO_REENCODED)),
            plan(clip.copy(encoders = encoders - AMR_NB), louder), "no AMR encoder")
        assertRow(Row(THREE_GPP, true, AVC, VideoAudioMode.KEPT, AAC, emptySet()), plan(source("video/3gpp", AVC, AAC), start), "AVC")
        assertRow(Row(THREE_GPP, true, AVC, VideoAudioMode.KEPT, AAC, setOf(EditWarning.VIDEO_REENCODED)),
            plan(source("video/3gpp", HEVC, AAC), endTrim), "HEVC is not 3GP")
        assertRow(Row(MP4, false, HEVC, VideoAudioMode.KEPT, AAC, setOf(EditWarning.FORMAT_CONVERSION)),
            plan(source("video/3gpp", HEVC, AAC).copy(encoders = setOf(AAC)), endTrim), "nothing 3GP can be encoded")
    }

    @Test fun `every other container becomes MP4 and the conversion is named`() {
        val converted = setOf(EditWarning.FORMAT_CONVERSION)
        for (container in listOf("video/x-matroska", "video/mp2t", "video/x-msvideo", "video/x-flv", "video/quicktime", "video/x-m4v",
            "video/3gpp2")) {
            assertRow(Row(MP4, false, AVC, VideoAudioMode.KEPT, AAC, converted), plan(source(container, AVC, AAC), endTrim), container)
            assertTrue(EditWarning.FORMAT_CONVERSION in VideoExportPlanner.sourceWarnings(source(container, AVC, AAC)), container)
        }
        assertRow(Row(MP4, false, AVC, VideoAudioMode.TRANSCODED, AAC, converted + EditWarning.AUDIO_REENCODED),
            plan(source("video/x-msvideo", AVC, "audio/mpeg"), endTrim), "MP3 is not kept in MP4")
        assertRow(Row(MP4, true, AVC, VideoAudioMode.KEPT, AAC, converted + EditWarning.VIDEO_REENCODED),
            plan(source("video/mp2p", "video/mpeg2", AAC), endTrim), "MPEG-2 is re-encoded")
        assertRow(Row(MP4, false, VP9, VideoAudioMode.KEPT, OPUS, converted), plan(source("video/x-matroska", VP9, OPUS), endTrim), "MKV")
        assertRow(Row(MP4, true, AVC, VideoAudioMode.KEPT, AAC, converted + EditWarning.VIDEO_REENCODED),
            plan(source("video/x-msvideo", AVC, AAC).copy(videoCopyable = false), endTrim), "no parameter sets up front")
        assertRow(Row(MP4, true, AVC, VideoAudioMode.KEPT, AAC, converted),
            plan(source("video/x-msvideo", AVC, AAC).copy(videoCopyable = false), crop), "a crop re-encodes anyway")
        for (container in listOf("video/mp4", "video/webm", "video/3gpp")) {
            assertEquals(emptySet<EditWarning>(), VideoExportPlanner.sourceWarnings(source(container, AVC, AAC)), container)
        }
    }

    @Test fun `what cannot be decoded or written is refused with a reason`() {
        assertEquals(EditFailure.UNDECODABLE, failure(source("video/mp2p", "video/mpeg2", "audio/mpeg-L2").copy(videoDecodable = false), endTrim))
        val ac3 = source("video/x-matroska", AVC, "audio/ac3").copy(audioDecodable = false)
        assertEquals(EditFailure.AUDIO_UNDECODABLE, failure(ac3, endTrim))
        assertEquals(VideoAudioMode.REMOVED, plan(ac3, EditRecipe(EditCrop(0, 0, 320, 180), video = VideoEdit(0, 3000, muted = true))).audio)
        val opus = source("video/webm", VP9, OPUS).copy(audioDecodable = false)
        assertEquals(VideoAudioMode.KEPT, plan(opus, endTrim).audio)
        assertEquals(EditFailure.AUDIO_UNDECODABLE, failure(opus, louder))
        assertEquals(EditFailure.UNSUPPORTED, failure(source("video/x-matroska", "video/mpeg2", AAC).copy(encoders = setOf(AAC)), endTrim))
        assertEquals(EditFailure.UNSUPPORTED, failure(source("video/mp4", AVC, AAC).copy(encoders = emptySet()), crop))
    }

    @Test fun `WebM names the creation time and location it cannot hold`() {
        assertEquals(setOf(EditWarning.DATE_NOT_KEPT, EditWarning.LOCATION_NOT_KEPT), plan(webm.copy(dated = true, located = true), endTrim).warnings)
        assertEquals(setOf(EditWarning.DATE_NOT_KEPT), plan(webm.copy(dated = true), crop).warnings)
        assertEquals(emptySet<EditWarning>(), plan(source("video/mp4", AVC, AAC).copy(dated = true, located = true), endTrim).warnings)
        val fallback = webm.copy(dated = true, encoders = encoders - VP8 - VP9)
        assertEquals(setOf(EditWarning.FORMAT_CONVERSION, EditWarning.VIDEO_REENCODED), plan(fallback, crop).warnings)
    }

    @Test fun `the 3GP writer replaces exactly the file type box the MP4 writer reserves`() {
        val isom = VideoMuxers.ftyp("isom", 0x20000, "isom", "iso2", "mp41")
        assertEquals(28, isom.size)
        assertArrayEquals(byteArrayOf(0, 0, 0, 28) + "ftypisom".toByteArray() + byteArrayOf(0, 2, 0, 0) + "isomiso2mp41".toByteArray(), isom)
        val threeGpp = VideoMuxers.ftyp("3gp6")
        assertArrayEquals(byteArrayOf(0, 0, 0, 28) + "ftyp3gp6".toByteArray() + byteArrayOf(0, 0, 0, 0) + "3gp6isomiso2".toByteArray(), threeGpp)
        assertEquals("video/3gpp", VideoContainers.sniff(threeGpp))
    }

    @Test fun `a stated length that clock references estimate is the end the export keeps`() {
        val ts = source("video/mp2t", AVC, AAC).copy(durationMs = 3900, videoDurationUs = 0, durationEstimated = true, videoStartUs = 66_666)
        val toEnd = EditRecipe(EditCrop(0, 0, 320, 180), video = VideoEdit(200, 3900))
        plan(ts, toEnd).let {
            assertEquals(3_900_000L, it.clipEndUs)
            assertEquals(3_700_000L, it.expectedVideoDurationUs)
            assertEquals(3_700_000L, it.rangeUs)
            assertEquals(0L, it.firstVideoUs)
        }
        plan(ts, EditRecipe(EditCrop(0, 0, 160, 90), video = VideoEdit(0, 3900))).let {
            assertEquals(3_900_000L, it.clipEndUs)
            assertEquals(3_900_000L, it.expectedVideoDurationUs)
            assertEquals(0L, it.firstVideoUs)
        }
        plan(ts, EditRecipe(EditCrop(0, 0, 160, 90), video = VideoEdit(0, 3900, muted = true))).let {
            assertEquals(3_900_000L - 66_666, it.expectedVideoDurationUs)
            assertEquals(66_666L, it.firstVideoUs)
        }
        plan(ts, EditRecipe(EditCrop(0, 0, 320, 180), video = VideoEdit(34, 3900))).let {
            assertEquals(3_900_000L - 66_666, it.expectedVideoDurationUs)
            assertEquals(66_666L - 34_000, it.firstVideoUs)
        }
        assertTrue(plan(ts, EditRecipe(EditCrop(0, 0, 320, 180), video = VideoEdit(0, 3900))).isIdentity)
        assertEquals(null, plan(source("video/mp4", AVC, AAC), EditRecipe(EditCrop(0, 0, 320, 180), video = VideoEdit(200, 4000))).clipEndUs)
    }

    @Test fun `formats and codecs have short names for the save sheet`() {
        assertEquals(listOf("MP4", "WebM", "3GP", "H.264", "VP9", "Opus", "AAC"),
            listOf("video/mp4", "video/webm", "video/3gpp", AVC, VP9, OPUS, AAC).map(::videoFormatName))
    }
}
