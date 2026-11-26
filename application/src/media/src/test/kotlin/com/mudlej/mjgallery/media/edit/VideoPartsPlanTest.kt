package com.mudlej.mjgallery.media.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoPartsPlanTest {
    private val facts = VideoFacts(
        containerMimeType = "video/mp4", videoMimeType = "video/avc", audioMimeType = "audio/mp4a-latm",
        width = 640, height = 360, codedWidth = 640, codedHeight = 360, rotation = 0, durationMs = 4000, videoDurationUs = 4_000_000,
        frameRate = 30.0, videoBitrate = 2_000_000, hdr = false, hdrEncoderAvailable = false, encoders = ALL,
        sizeBytes = 10_000_000,
    )
    private val pictures = LongArray(120) { it * 1_000_000L / 30 }
    private val full = EditCrop(0, 0, 640, 360)

    private fun edit(vararg parts: Pair<Long, Long>, muted: Boolean = false, volume: Int = 100) =
        VideoEdit(parts.map { VideoRange(it.first, it.second) }, muted, volume)

    private fun plan(edit: VideoEdit, source: VideoFacts = facts, crop: EditCrop = full, orientation: EditOrientation = EditOrientation(),
        times: LongArray? = pictures) =
        VideoExportPlanner.plan(source, EditRecipe(crop, orientation, video = edit), pictures = times).fold({ throw AssertionError("$it") }, { it })

    private fun failure(edit: VideoEdit, source: VideoFacts = facts, times: LongArray? = pictures) =
        VideoExportPlanner.plan(source, EditRecipe(full, video = edit), pictures = times).fold({ it.failure }, { throw AssertionError("$it") })

    @Test fun `parts are ordered, never overlap, hold at most twenty and touching parts are one stretch`() {
        assertThrows(IllegalArgumentException::class.java) { edit(1000L to 2000L, 1500L to 3000L) }
        assertThrows(IllegalArgumentException::class.java) { edit(2000L to 3000L, 0L to 1000L) }
        assertThrows(IllegalArgumentException::class.java) { VideoEdit(List(21) { VideoRange(it * 100L, it * 100L + 50) }) }
        assertThrows(IllegalArgumentException::class.java) { VideoEdit(emptyList()) }
        VideoEdit(List(20) { VideoRange(it * 100L, it * 100L + 50) })
        val split = edit(0L to 1500L, 1500L to 4000L)
        assertEquals(listOf(VideoRange(0, 4000)), split.kept)
        assertTrue(split.isIdentity(4000))
        assertEquals(4000, split.lengthMs)
        val cut = edit(0L to 1000L, 1000L to 2000L, 3000L to 4000L)
        assertEquals(listOf(VideoRange(0, 2000), VideoRange(3000, 4000)), cut.kept)
        assertEquals(3000, cut.lengthMs)
        assertFalse(cut.isIdentity(4000))
        assertEquals(VideoEdit(500, 3000), VideoEdit(listOf(VideoRange(500, 3000))))
    }

    @Test fun `a split that removes nothing is planned as the single range it was`() {
        val one = VideoExportPlanner.plan(facts, EditRecipe(full, video = VideoEdit(1050, 3000))).fold({ throw AssertionError() }, { it })
        val split = plan(edit(1050L to 2000L, 2000L to 3000L))
        assertEquals(one, split)
        assertTrue(split.clips.isEmpty())
    }

    @Test fun `several stretches re-encode picture and sound from their first pictures, end to end`() {
        val plan = plan(edit(0L to 1000L, 2000L to 2500L, 3000L to 4000L))
        assertEquals(VideoPictures.REENCODED, plan.pictures)
        assertEquals(VideoAudioMode.TRANSCODED, plan.audio)
        assertEquals("video/avc", plan.videoMimeType)
        assertEquals("audio/mp4a-latm", plan.audioMimeType)
        assertNull(plan.gain)
        assertEquals(listOf(VideoEffectStep.Size(640, 360)), plan.effects)
        assertEquals(setOf(EditWarning.VIDEO_REENCODED, EditWarning.AUDIO_REENCODED), plan.warnings)
        assertEquals(listOf(
            VideoClip(0, 1_000_000, 0, 0, 966_666, 30, null, 1_000_000, 0),
            VideoClip(2_000_000, 2_500_000, 1_000_000, 2_000_000, 2_466_666, 15, 1_966_666, 2_500_000, 60),
            VideoClip(3_000_000, null, 1_500_000, 3_000_000, 3_966_666, 30, 2_966_666, null, 90),
        ), plan.clips)
        assertEquals(2_500_000, plan.rangeUs)
        assertEquals(2_500_000, plan.expectedVideoDurationUs)
        assertEquals(0, plan.firstVideoUs)
        assertEquals(0, plan.clipStartUs)
        assertNull(plan.clipEndUs)
        assertEquals(50_000 + 2 * VideoPartsPlanner.JOIN_TOLERANCE_US, plan.durationToleranceUs)
        assertEquals(VideoExportPlanner.transcodeStaging(checkNotNull(plan.videoBitrate), 2_500_000), plan.stagingBytes)
        assertFalse(plan.isIdentity)
        assertFalse(plan.dropsEarlySound)
        assertNull(plan.cut)
        assertEquals(120, plan.sourcePictures)
    }

    @Test fun `a stretch starts at its first picture, which a start between frames moves forward`() {
        val plan = plan(edit(1010L to 2000L, 2990L to 3500L))
        assertEquals(listOf(1_033_333L, 3_000_000L), plan.clips.map { it.startUs })
        assertEquals(listOf(29, 15), plan.clips.map { it.pictures })
        assertEquals(listOf(0L, 966_667L), plan.clips.map { it.offsetUs })
        assertEquals(966_667 + 500_000, plan.rangeUs)
        assertTrue(plan.dropsEarlySound)
        assertEquals(3_500_000, plan.clips.last().endUs)
    }

    @Test fun `each stretch knows the first sound packet Media3 hands it, so its sound is placed exactly`() {
        val sounds = LongArray(180) { it * 23_220L }
        val plan = VideoExportPlanner.plan(facts, EditRecipe(full, video = edit(0L to 1000L, 2000L to 2500L, 3010L to 4000L)),
            pictures = pictures, sounds = sounds).fold({ throw AssertionError("$it") }, { it })
        assertEquals(listOf(0L, 2_020_140L, 3_041_820L), plan.clips.map { it.soundUs })
        assertEquals(3_033_333L, plan.clips.last().startUs)
        val trimmed = VideoExportPlanner.plan(facts, EditRecipe(full, video = edit(100L to 1000L, 2000L to 2500L)), pictures = pictures,
            sounds = sounds).fold({ throw AssertionError("$it") }, { it })
        assertEquals(listOf(116_100L, 2_020_140L), trimmed.clips.map { it.soundUs })
    }

    @Test fun `mute, volume, crop and turns apply to every stretch`() {
        val muted = plan(edit(0L to 1000L, 2000L to 3000L, muted = true))
        assertEquals(VideoAudioMode.REMOVED, muted.audio)
        assertNull(muted.audioMimeType)
        assertEquals(setOf(EditWarning.VIDEO_REENCODED), muted.warnings)
        val louder = plan(edit(0L to 1000L, 2000L to 3000L, volume = 150))
        assertEquals(1.5f, louder.gain)
        assertEquals(setOf(EditWarning.VIDEO_REENCODED), louder.warnings)
        val turned = plan(edit(0L to 1000L, 2000L to 3000L), crop = EditCrop(100, 40, 420, 280), orientation = EditOrientation(1, true))
        assertEquals(listOf(VideoExportPlanner.ndc(EditCrop(100, 40, 420, 280), 640, 360), VideoEffectStep.Mirror,
            VideoEffectStep.Rotate(270), VideoEffectStep.Size(240, 320)), turned.effects)
        assertEquals(240 to 320, turned.width to turned.height)
    }

    @Test fun `the output container follows the source as for one range`() {
        val webm = plan(edit(0L to 1000L, 2000L to 3000L), facts.copy(containerMimeType = "video/webm", videoMimeType = VideoCodecs.VP9,
            audioMimeType = VideoCodecs.OPUS))
        assertEquals(VideoOutputFormat.WEBM, webm.format)
        assertEquals(VideoCodecs.VP9 to VideoCodecs.OPUS, webm.videoMimeType to webm.audioMimeType)
        assertTrue(webm.portrait)
        val vorbis = plan(edit(0L to 1000L, 2000L to 3000L), facts.copy(containerMimeType = "video/webm", videoMimeType = VideoCodecs.VP8,
            audioMimeType = VideoCodecs.VORBIS, dated = true, encoders = ALL - VideoCodecs.VORBIS))
        assertEquals(VideoCodecs.VP8 to VideoCodecs.OPUS, vorbis.videoMimeType to vorbis.audioMimeType)
        assertTrue(EditWarning.DATE_NOT_KEPT in vorbis.warnings)
        val threeGpp = plan(edit(0L to 1000L, 2000L to 3000L), facts.copy(containerMimeType = "video/3gpp"))
        assertEquals(VideoOutputFormat.THREE_GPP, threeGpp.format)
        val ts = plan(edit(0L to 1000L, 2000L to 3900L), facts.copy(containerMimeType = VideoExtraction.MP2T, durationMs = 3900,
            durationEstimated = true, audioMimeType = "audio/mpeg"))
        assertEquals(VideoOutputFormat.MP4, ts.format)
        assertEquals(3_900_000, ts.clipEndUs)
        assertTrue(EditWarning.FORMAT_CONVERSION in ts.warnings)
        assertEquals(EditFailure.AUDIO_UNDECODABLE, failure(edit(0L to 1000L, 2000L to 3000L), facts.copy(audioDecodable = false)))
        assertEquals(VideoAudioMode.REMOVED, plan(edit(0L to 1000L, 2000L to 3000L, muted = true), facts.copy(audioDecodable = false)).audio)
    }

    @Test fun `a source that hides pictures starts at its first shown picture`() {
        val hidden = LongArray(135) { (it - 15) * 1_000_000L / 30 }
        val plan = plan(edit(0L to 1000L, 2000L to 3000L), facts.copy(videoHidden = true), times = hidden)
        assertEquals(0L, plan.clips.first().startUs)
        assertEquals(30, plan.clips.first().pictures)
        assertNull(plan.clips.first().beforeUs)
        assertTrue(plan.dropsEarlySound)
    }

    @Test fun `stretches shorter than the minimum, without pictures or without the source's picture times are refused`() {
        assertEquals(EditFailure.UNSUPPORTED, failure(edit(0L to 50L, 2000L to 3000L)))
        assertEquals(EditFailure.UNSUPPORTED, failure(edit(0L to 1000L, 2000L to 3000L), times = null))
        assertEquals(EditFailure.UNSUPPORTED, failure(edit(0L to 1000L, 2000L to 3000L), times = LongArray(30) { it * 33_333L }))
        assertEquals(EditFailure.SOURCE_CHANGED, failure(edit(0L to 1000L, 2000L to 4100L)))
    }
}

private val ALL = VideoOutputFormat.entries.flatMap { it.video + it.audio }.toSet() + setOf("audio/mpeg")
