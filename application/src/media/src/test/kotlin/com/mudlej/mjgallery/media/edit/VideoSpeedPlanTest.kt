package com.mudlej.mjgallery.media.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoSpeedPlanTest {
    private val encoders = VideoOutputFormat.entries.flatMap { it.video + it.audio }.toSet()
    private val facts = VideoFacts(
        containerMimeType = "video/mp4", videoMimeType = "video/avc", audioMimeType = "audio/mp4a-latm",
        width = 640, height = 360, codedWidth = 640, codedHeight = 360, rotation = 0, durationMs = 4000, videoDurationUs = 4_000_000,
        frameRate = 30.0, videoBitrate = 2_000_000, hdr = false, hdrEncoderAvailable = false, encoders = encoders,
        sizeBytes = 10_000_000, audioDurationUs = 4_000_000,
    )
    private val pictures = LongArray(120) { it * 1_000_000L / 30 }
    private val full = EditCrop(0, 0, 640, 360)

    private fun recipe(speed: Int, vararg parts: Pair<Long, Long> = arrayOf(0L to 4000L), muted: Boolean = false, volume: Int = 100) =
        EditRecipe(full, video = VideoEdit(parts.map { VideoRange(it.first, it.second) }, muted, volume, VideoSpeed(speed)))

    private fun plan(recipe: EditRecipe, source: VideoFacts = facts, step: Int = 1) =
        VideoExportPlanner.plan(source, recipe, pictures = pictures, frameStep = step).fold({ throw AssertionError("$it") }, { it })

    @Test fun `a speed maps source time to the result's, rounded down as Media3 rounds it`() {
        assertEquals(1_000_000L, VideoSpeed(100).outputUs(1_000_000))
        assertEquals(4_000_000L, VideoSpeed(25).outputUs(1_000_000))
        assertEquals(1_333_333L, VideoSpeed(75).outputUs(1_000_000))
        assertEquals(666_666L, VideoSpeed(150).outputUs(1_000_000))
        assertEquals(333_333L, VideoSpeed(300).outputUs(1_000_000))
        assertEquals(800_000L, VideoSpeed(125).outputUs(1_000_000))
    }

    @Test fun `any speed re-encodes picture and sound and names it, and is never the identity`() {
        for (speed in VideoSpeed.STEPS.filter { it != 100 }) {
            val plan = plan(recipe(speed))
            assertEquals(VideoPictures.REENCODED, plan.pictures, "$speed")
            assertEquals(VideoAudioMode.TRANSCODED, plan.audio, "$speed")
            assertFalse(plan.isIdentity)
            assertTrue(EditWarning.SPEED_REENCODED in plan.warnings)
            assertFalse(EditWarning.VIDEO_REENCODED in plan.warnings, "the codec is kept, so only the speed is named")
            assertFalse(EditWarning.AUDIO_REENCODED in plan.warnings)
            assertNull(plan.gain)
            assertEquals(VideoSpeed(speed), plan.speed)
        }
        val unchanged = plan(recipe(100))
        assertTrue(unchanged.isIdentity)
        assertFalse(EditWarning.SPEED_REENCODED in unchanged.warnings)
        assertEquals(VideoAudioMode.REMOVED, plan(recipe(200, muted = true)).audio)
        assertEquals(volumeGain(150), plan(recipe(200, volume = 150)).gain)
    }

    @Test fun `lengths, tolerance and staging are the result's`() {
        val half = plan(recipe(50))
        val double = plan(recipe(200))
        assertEquals(8_000_000L, half.rangeUs)
        assertEquals(8_000_000L, half.expectedVideoDurationUs)
        assertEquals(2_000_000L, double.rangeUs)
        assertEquals(2_000_000L, double.expectedVideoDurationUs)
        assertEquals(66_667L, half.outputFrameUs)
        assertEquals(16_667L, double.outputFrameUs)
        assertEquals(100_000L, half.durationToleranceUs)
        assertEquals(50_000L, double.durationToleranceUs)
        val quarter = plan(recipe(25))
        assertEquals(16_000_000L, quarter.rangeUs)
        assertEquals(200_000L, quarter.durationToleranceUs)
        val trimmed = plan(recipe(200, 1000L to 3000L))
        assertEquals(1_000_000L, trimmed.rangeUs)
        assertEquals(1_000_000L, trimmed.expectedVideoDurationUs)
        assertEquals(VideoExportPlanner.transcodeStaging(checkNotNull(half.videoBitrate), 8_000_000, VideoSpeed(50)), half.stagingBytes)
        assertEquals(VideoExportPlanner.transcodeStaging(checkNotNull(double.videoBitrate), 2_000_000, VideoSpeed(200)), double.stagingBytes)
    }

    @Test fun `the bitrate keeps the bits of each written frame`() {
        val normal = checkNotNull(plan(EditRecipe(full, EditOrientation(mirrored = true), video = VideoEdit(0, 4000))).videoBitrate)
        assertEquals(2_000_000, normal)
        assertEquals(normal / 2.0, checkNotNull(plan(recipe(50)).videoBitrate).toDouble(), 1.0)
        assertEquals(normal * 2.0, checkNotNull(plan(recipe(200)).videoBitrate).toDouble(), 1.0)
        assertEquals(normal * 2.0, checkNotNull(plan(recipe(400), step = 2).videoBitrate).toDouble(), 1.0)
        val sparse = facts.copy(videoBitrate = 0)
        val floor = 640.0 * 360 * 15 * VideoExportPlanner.BITS_PER_PIXEL
        assertEquals(floor, checkNotNull(plan(recipe(50), sparse).videoBitrate).toDouble(), 1.0)
    }

    @Test fun `the minimum length is a result of 100 ms and two pictures`() {
        assertEquals(400L, minimumTrimMs(1000.0 / 30, VideoSpeed(400)))
        assertEquals(67L, minimumTrimMs(1000.0 / 30, VideoSpeed(25)))
        assertEquals(100L, minimumTrimMs(1000.0 / 30))
        assertEquals(EditFailure.UNSUPPORTED, VideoExportPlanner.plan(facts, recipe(400, 1000L to 1300L), pictures = pictures).leftOrNull()?.failure)
        assertTrue(VideoExportPlanner.plan(facts, recipe(400, 1000L to 1400L), pictures = pictures).isRight())
        assertTrue(VideoExportPlanner.plan(facts, recipe(25, 1000L to 1070L), pictures = pictures).isRight())
        assertEquals(EditFailure.UNSUPPORTED,
            VideoExportPlanner.plan(facts, recipe(400, 0L to 1000L, 2000L to 2300L), pictures = pictures).leftOrNull()?.failure)
    }

    @Test fun `a speed past the encoder's rate keeps every n-th picture and names the rate`() {
        assertEquals(1, VideoExportPlanner.frameStep(facts, VideoSpeed(400), 240.0))
        assertEquals(2, VideoExportPlanner.frameStep(facts, VideoSpeed(400), 60.0))
        assertEquals(2, VideoExportPlanner.frameStep(facts, VideoSpeed(300), 60.0))
        assertEquals(1, VideoExportPlanner.frameStep(facts, VideoSpeed(200), 60.0))
        assertEquals(1, VideoExportPlanner.frameStep(facts, VideoSpeed(25), 10.0), "slowing never drops pictures")
        assertEquals(1, VideoExportPlanner.frameStep(facts.copy(frameRate = 60.0), VideoSpeed(100), 30.0), "the source's own rate is kept")
        assertEquals(2, VideoExportPlanner.frameStep(facts.copy(frameRate = 60.0), VideoSpeed(200), 30.0))
        val capped = plan(recipe(400), step = 2)
        assertEquals(60, capped.frameRate)
        assertTrue(EditWarning.FRAMES_DROPPED in capped.warnings)
        assertEquals(60, capped.expectedPictures)
        assertEquals(16_667L, capped.outputFrameUs)
        assertNull(plan(recipe(400)).frameRate)
        assertEquals(120, plan(recipe(400)).expectedPictures)
        assertEquals(45, plan(recipe(300, 0L to 3000L), step = 2).expectedPictures)
    }

    @Test fun `several parts at a speed add the result's lengths of each part`() {
        val plan = plan(recipe(200, 0L to 1000L, 2000L to 2500L, 3000L to 4000L))
        assertEquals(3, plan.clips.size)
        assertEquals(listOf(0L, 500_000L, 750_000L), plan.clips.map { it.outputOffsetUs })
        assertEquals(listOf(0L, 1_000_000L, 1_500_000L), plan.clips.map { it.offsetUs })
        assertEquals(1_250_000L, plan.rangeUs)
        assertEquals(1_250_000L, plan.expectedVideoDurationUs)
        assertTrue(EditWarning.SPEED_REENCODED in plan.warnings)
        assertFalse(EditWarning.VIDEO_REENCODED in plan.warnings)
        val slow = plan(recipe(75, 0L to 1000L, 2000L to 2500L))
        assertEquals(listOf(0L, 1_333_333L), slow.clips.map { it.outputOffsetUs })
        assertEquals(1_333_333L + 666_666L, slow.rangeUs)
        val stepped = plan(recipe(400, 0L to 1000L, 2000L to 2500L), step = 2)
        assertEquals(listOf(15, 8), stepped.clips.map { it.pictures })
        assertEquals(listOf(28 * 1_000_000L / 30, 74 * 1_000_000L / 30), stepped.clips.map { it.lastUs })
        assertNotEquals(plan(recipe(200, 0L to 1000L, 2000L to 2500L)), plan(recipe(150, 0L to 1000L, 2000L to 2500L)))
    }
}
