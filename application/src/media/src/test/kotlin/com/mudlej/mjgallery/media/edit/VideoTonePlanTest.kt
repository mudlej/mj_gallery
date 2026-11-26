package com.mudlej.mjgallery.media.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoTonePlanTest {
    private val encoders = VideoOutputFormat.entries.flatMap { it.video + it.audio }.toSet()
    private val facts = VideoFacts(
        containerMimeType = "video/mp4", videoMimeType = "video/avc", audioMimeType = "audio/mp4a-latm",
        width = 640, height = 360, codedWidth = 640, codedHeight = 360, rotation = 0, durationMs = 4000, videoDurationUs = 4_000_000,
        frameRate = 30.0, videoBitrate = 2_000_000, hdr = false, hdrEncoderAvailable = false, encoders = encoders, sizeBytes = 10_000_000,
    )
    private val full = EditCrop(0, 0, 640, 360)
    private val warm = ToneColor(brightness = 20, warmth = 40)
    private val pictures = LongArray(120) { it * 1_000_000L / 30 }

    private fun plan(recipe: EditRecipe, source: VideoFacts = facts) =
        VideoExportPlanner.plan(source, recipe, pictures = pictures).fold({ throw AssertionError("$it") }, { it })

    @Test fun `light and colour alone re-encode the whole clip with the table first and name the re-encode`() {
        val plan = plan(EditRecipe(full, tone = warm, video = VideoEdit(0, 4000)))
        assertEquals(VideoPictures.REENCODED, plan.pictures)
        assertFalse(plan.isIdentity)
        assertEquals(listOf(VideoEffectStep.Tone(warm), VideoEffectStep.Size(640, 360)), plan.effects)
        assertEquals(VideoAudioMode.KEPT, plan.audio)
        assertEquals(setOf(EditWarning.VIDEO_REENCODED), plan.warnings)
        assertEquals("video/avc", plan.videoMimeType)
        assertNull(videoRecipeRefusal(EditRecipe(full, tone = warm, video = VideoEdit(0, 4000))))
    }

    @Test fun `no change in light and colour plans exactly as before`() {
        for (recipe in listOf(EditRecipe(full, video = VideoEdit(0, 3000)), EditRecipe(full, video = VideoEdit(1050, 3000)),
            EditRecipe(EditCrop(100, 40, 420, 280), EditOrientation(1, true), video = VideoEdit(0, 4000, muted = true)))) {
            val plan = plan(recipe)
            assertTrue(plan.effects.none { it is VideoEffectStep.Tone }, recipe.toString())
            assertFalse(EditWarning.VIDEO_REENCODED in plan.warnings, recipe.toString())
        }
        assertEquals(VideoPictures.COPIED, plan(EditRecipe(full, video = VideoEdit(0, 3000))).pictures)
    }

    @Test fun `the table comes before crop, turn and size, and a copy or a join is never chosen`() {
        val plan = plan(EditRecipe(EditCrop(100, 40, 420, 280), EditOrientation(1, true), warm, video = VideoEdit(1050, 3000)))
        assertEquals(VideoEffectStep.Tone(warm), plan.effects.first())
        assertEquals(VideoPictures.REENCODED, plan.pictures)
        val cut = VideoCut(firstKeptUs = 1_066_666, firstKeptKey = true, firstKeptClean = true, firstKeptLands = true,
            nextKeyUs = 2_000_000, nextKeySafe = true, timesUs = emptyList(), completeUs = 4_000_000, media3NextKeyUs = 2_000_000)
        val copied = VideoExportPlanner.plan(facts, EditRecipe(full, video = VideoEdit(1050, 3000)), cut = cut)
            .fold({ throw AssertionError("$it") }, { it })
        val toned = VideoExportPlanner.plan(facts, EditRecipe(full, tone = warm, video = VideoEdit(1050, 3000)), cut = cut)
            .fold({ throw AssertionError("$it") }, { it })
        assertEquals(VideoPictures.COPIED, copied.pictures)
        assertEquals(VideoPictures.REENCODED, toned.pictures)
    }

    @Test fun `an HDR source with light or colour is tone-mapped to standard range and says so, even with an HDR encoder`() {
        for (source in listOf(facts.copy(hdr = true), facts.copy(hdr = true, hdrEncoderAvailable = true))) {
            val plan = plan(EditRecipe(full, tone = warm, video = VideoEdit(0, 4000)), source)
            assertEquals(VideoHdrMode.TONE_MAP_TO_SDR, plan.hdr)
            assertTrue(EditWarning.HDR_NOT_KEPT in plan.warnings)
            val parts = plan(EditRecipe(full, tone = warm, video = VideoEdit(listOf(VideoRange(0, 1000), VideoRange(2000, 4000)))), source)
            assertEquals(VideoHdrMode.TONE_MAP_TO_SDR, parts.hdr)
            assertTrue(EditWarning.HDR_NOT_KEPT in parts.warnings)
        }
        assertEquals(VideoHdrMode.KEEP,
            plan(EditRecipe(full, video = VideoEdit(listOf(VideoRange(0, 1000), VideoRange(2000, 4000)))),
                facts.copy(hdr = true, hdrEncoderAvailable = true)).hdr)
    }

    @Test fun `several parts carry the table first and stay one re-encode`() {
        val plan = plan(EditRecipe(full, tone = warm, video = VideoEdit(listOf(VideoRange(0, 1000), VideoRange(2000, 4000)))))
        assertEquals(VideoPictures.REENCODED, plan.pictures)
        assertEquals(listOf(VideoEffectStep.Tone(warm), VideoEffectStep.Size(640, 360)), plan.effects)
        assertEquals(2, plan.clips.size)
        assertEquals(setOf(EditWarning.VIDEO_REENCODED, EditWarning.AUDIO_REENCODED), plan.warnings)
    }

    @Test fun `a WebM source with light and colour stays WebM`() {
        val webm = facts.copy(containerMimeType = "video/webm", videoMimeType = "video/x-vnd.on2.vp9", audioMimeType = "audio/opus")
        val plan = plan(EditRecipe(full, tone = warm, video = VideoEdit(0, 4000)), webm)
        assertEquals("video/webm", plan.format.mimeType)
        assertEquals("video/x-vnd.on2.vp9", plan.videoMimeType)
    }
}
