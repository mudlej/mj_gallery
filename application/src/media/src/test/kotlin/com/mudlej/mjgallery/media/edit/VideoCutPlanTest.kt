package com.mudlej.mjgallery.media.edit

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoCutPlanTest {
    private val frame = 33_333L
    private val facts = VideoFacts(
        containerMimeType = "video/mp4", videoMimeType = "video/avc", audioMimeType = "audio/mp4a-latm",
        width = 640, height = 360, codedWidth = 640, codedHeight = 360, rotation = 0, durationMs = 4000, videoDurationUs = 4_000_000,
        frameRate = 30.0, videoBitrate = 2_000_000, hdr = false, hdrEncoderAvailable = false, encoders = ALL, sizeBytes = 10_000_000,
        audioSampleRate = 48_000,
    )
    private val full = EditCrop(0, 0, 640, 360)

    private fun stream(count: Int = 120, gop: Int = 30, leading: Int = 0, bFrames: Boolean = false): List<CutSample> = buildList {
        for (start in 0 until count step gop) {
            add(CutSample(start * frame, true))
            if (start > 0) for (index in start - leading until start) add(CutSample(index * frame, false))
            val end = minOf(count, start + gop) - if (start + gop < count) leading else 0
            var index = start + 1
            while (index < end) {
                if (bFrames && index + 2 < end) {
                    add(CutSample((index + 2) * frame, false))
                    add(CutSample(index * frame, false))
                    add(CutSample((index + 1) * frame, false))
                    index += 3
                } else add(CutSample(index++ * frame, false))
            }
        }
    }

    private fun window(samples: List<CutSample>, startUs: Long): List<CutSample> {
        val seek = samples.indexOfLast { it.sync && it.timeUs <= startUs }.coerceAtLeast(0)
        return samples.drop(seek)
    }

    private fun cut(samples: List<CutSample>, startUs: Long, lands: Boolean = true) =
        checkNotNull(VideoCuts.analyse(window(samples, startUs), startUs, ended = true, landsOnFirst = lands))

    @Test fun `a start on a key frame of a closed group is a safe cut`() {
        val cut = cut(stream(), 30 * frame)
        assertEquals(30 * frame, cut.firstKeptUs)
        assertTrue(cut.firstKeptKey)
        assertTrue(cut.firstKeptSafe)
        assertEquals(60 * frame, cut.nextKeyUs)
        assertTrue(cut.nextKeySafe)
    }

    @Test fun `the first kept picture is the first shown at or after the start, whatever the decode order`() {
        val samples = stream(bFrames = true)
        for (index in listOf(31, 32, 33, 45, 59)) {
            val cut = cut(samples, index * frame - 10)
            assertEquals(index * frame, cut.firstKeptUs, "$index")
            assertFalse(cut.firstKeptKey, "$index")
            assertEquals(60 * frame, cut.nextKeyUs, "$index")
            assertTrue(cut.nextKeySafe, "$index")
            assertEquals((index until 120).map { it * frame }, cut.timesUs, "$index")
        }
    }

    @Test fun `a key frame with pictures shown before it, as in an open group, is not a safe cut`() {
        val samples = stream(leading = 2, bFrames = true)
        val on = cut(samples, 30 * frame)
        assertTrue(on.firstKeptKey)
        assertFalse(on.firstKeptSafe)
        val before = cut(samples, 28 * frame)
        assertEquals(28 * frame, before.firstKeptUs)
        assertEquals(30 * frame, before.nextKeyUs)
        assertFalse(before.nextKeySafe)
    }

    @Test fun `a key frame the container does not seek to exactly is not a safe cut`() {
        assertFalse(cut(stream(), 30 * frame, lands = false).firstKeptSafe)
    }

    @Test fun `every picture a key frame cuts anywhere`() {
        val cut = cut(stream(gop = 1), 47 * frame - 5)
        assertTrue(cut.firstKeptSafe)
        assertEquals(47 * frame, cut.firstKeptUs)
    }

    @Test fun `a window that stops short keeps only the times it saw complete`() {
        val samples = window(stream(bFrames = true), 40 * frame).take(50)
        assertTrue(VideoCuts.complete(samples, 40 * frame))
        val cut = checkNotNull(VideoCuts.analyse(samples, 40 * frame, ended = false, landsOnFirst = true))
        assertTrue(cut.completeUs in 60 * frame until 90 * frame)
        assertEquals((40 until 120).map { it * frame }.filter { it < cut.completeUs }, cut.timesUs)
        assertFalse(VideoCuts.complete(samples.take(25), 40 * frame))
    }

    @Test fun `no picture at or after the start gives no cut`() {
        assertNull(VideoCuts.analyse(stream().take(10), 20 * frame, ended = true, landsOnFirst = true))
    }

    private fun recipe(start: Long, end: Long = 4000, volume: Int = 100, muted: Boolean = false, crop: EditCrop = full,
        orientation: EditOrientation = EditOrientation()) = EditRecipe(crop, orientation, video = VideoEdit(start, end, muted, volume))

    private fun plan(recipe: EditRecipe, cut: VideoCut?, source: VideoFacts = facts) =
        VideoExportPlanner.plan(source, recipe, cut = cut).fold({ throw AssertionError("$it") }, { it })

    private fun media3(cut: VideoCut) = cut.copy(media3NextKeyUs = cut.nextKeyUs)

    @Test fun `a start on a safe key frame copies every picture from it in every container that copies`() {
        val cut = cut(stream(), 999_000)
        for (container in listOf("video/mp4", "video/quicktime", "video/x-matroska", "video/webm", "video/3gpp")) {
            val video = if (container == "video/webm") "video/x-vnd.on2.vp9" else "video/avc"
            val audio = if (container == "video/webm") "audio/opus" else "audio/mp4a-latm"
            val plan = plan(recipe(999), cut, facts.copy(containerMimeType = container, videoMimeType = video, audioMimeType = audio))
            assertEquals(VideoPictures.COPIED, plan.pictures, container)
            assertTrue(plan.startsAtKeyFrame, container)
            assertEquals(30 * frame, plan.clipStartUs, container)
            assertEquals(emptyList<VideoEffectStep>(), plan.effects, container)
            assertNull(plan.videoBitrate, container)
            assertEquals(emptySet<EditWarning>(), plan.warnings - EditWarning.FORMAT_CONVERSION, container)
        }
    }

    @Test fun `a start inside a group joins at the next key frame in the MP4 family only`() {
        val cut = media3(cut(stream(bFrames = true), 1050_000))
        val plan = plan(recipe(1050), cut)
        assertEquals(VideoPictures.JOINED, plan.pictures)
        assertEquals(32 * frame, plan.clipStartUs)
        assertFalse(plan.startsAtKeyFrame)
        assertEquals(emptyList<VideoEffectStep>(), plan.effects)
        assertEquals(2_000_000, plan.videoBitrate)
        assertEquals("video/avc", plan.videoMimeType)
        assertEquals(VideoHdrMode.KEEP, plan.hdr)
        assertEquals(emptySet<EditWarning>(), plan.warnings)
        assertEquals(4_000_000 - 32 * frame, plan.rangeUs)
        assertEquals(4_000_000 - 32 * frame, plan.expectedVideoDurationUs)
        assertEquals(VideoPictures.JOINED, plan(recipe(1050, muted = true), cut).pictures)
        assertEquals(VideoPictures.JOINED, plan(recipe(1050), cut, facts.copy(containerMimeType = "video/3gpp")).pictures)
        assertEquals(VideoPictures.JOINED,
            plan(recipe(1050, crop = EditCrop(0, 0, 360, 640)), cut, facts.copy(rotation = 90, width = 360, height = 640)).pictures)
        assertEquals(VideoPictures.REENCODED, plan(recipe(1050), cut, facts.copy(containerMimeType = "video/x-matroska")).pictures)
        val webm = facts.copy(containerMimeType = "video/webm", videoMimeType = "video/x-vnd.on2.vp9", audioMimeType = "audio/opus")
        assertEquals(VideoPictures.REENCODED, plan(recipe(1050), cut, webm).pictures)
    }

    @Test fun `a join that would not keep the same pictures and sound re-encodes every picture`() {
        val cut = media3(cut(stream(bFrames = true), 1050_000))
        val cases = mapOf(
            "unknown table" to plan(recipe(1050), null),
            "open group" to plan(recipe(1050), media3(cut(stream(leading = 2, bFrames = true), 1050_000))),
            "media3 moves the start" to plan(recipe(1050), cut.copy(media3Snaps = true)),
            "media3 joins elsewhere" to plan(recipe(1050), cut.copy(media3NextKeyUs = 90 * frame)),
            "range ends before the key frame" to plan(recipe(1050, end = 1900), cut),
            "louder" to plan(recipe(1050, volume = 150), cut),
            "cropped" to plan(recipe(1050, crop = EditCrop(0, 0, 320, 180)), cut),
            "turned" to plan(recipe(1050, orientation = EditOrientation(1, false)), cut),
            "mirrored" to plan(recipe(1050, orientation = EditOrientation(0, true)), cut),
            "no encoder" to plan(recipe(1050), cut, facts.copy(videoMimeType = "video/hevc", encoders = ALL - "video/hevc")),
            "HDR without HDR encoder" to plan(recipe(1050), cut, facts.copy(hdr = true, videoMimeType = "video/hevc")),
            "transport stream" to plan(recipe(1050), cut, facts.copy(containerMimeType = "video/mp2t", durationEstimated = true)),
        )
        cases.forEach { (label, plan) ->
            assertEquals(VideoPictures.REENCODED, plan.pictures, label)
            assertTrue(plan.effects.last() is VideoEffectStep.Size, label)
            assertFalse(EditWarning.VIDEO_REENCODED in plan.warnings && label != "no encoder", label)
        }
        assertEquals(1050_000L, cases.getValue("transport stream").clipStartUs)
        assertEquals(32 * frame, cases.getValue("open group").clipStartUs)
        assertEquals(VideoHdrMode.TONE_MAP_TO_SDR, cases.getValue("HDR without HDR encoder").hdr)
        val hdr = plan(recipe(1050), cut, facts.copy(hdr = true, hdrEncoderAvailable = true, videoMimeType = "video/hevc"))
        assertEquals(VideoPictures.JOINED, hdr.pictures)
        assertEquals(VideoHdrMode.KEEP, hdr.hdr)
    }

    @Test fun `a key frame within one sound packet of the start is left to a full re-encode, because Media3 would move the start`() {
        val sixty = facts.copy(frameRate = 60.0)
        val step = 16_667L
        val samples = List(240) { CutSample(it * step, it % 60 == 0) }
        val near = checkNotNull(VideoCuts.analyse(samples, 59 * step - 5, ended = true, landsOnFirst = true)).let(::media3)
        assertEquals(59 * step, near.firstKeptUs)
        assertEquals(VideoPictures.REENCODED, plan(recipe(59 * step / 1000), near, sixty).pictures)
        val far = checkNotNull(VideoCuts.analyse(samples, 58 * step - 5, ended = true, landsOnFirst = true)).let(::media3)
        assertEquals(VideoPictures.JOINED, plan(recipe(58 * step / 1000), far, sixty).pictures)
        assertEquals(VideoPictures.JOINED, plan(recipe(59 * step / 1000), near, sixty.copy(audioMimeType = null)).pictures)
    }

    @Test fun `a join keeps the staging bound of the full re-encode it may become`() {
        val cut = media3(cut(stream(bFrames = true), 1050_000))
        val joined = plan(recipe(1050), cut)
        val reencoded = plan(recipe(1050), null)
        assertTrue(joined.stagingBytes >= reencoded.stagingBytes)
        val clamped = VideoExportPlanner.forEncoder(joined, 1..500_000)
        assertEquals(500_000, clamped.videoBitrate)
        assertEquals(joined.stagingBytes, clamped.stagingBytes)
    }

    private val hiddenFacts = facts.copy(videoHidden = true, durationMs = 2500, videoDurationUs = 2_500_000)
    private val hiddenSamples = stream(bFrames = true).map { CutSample(it.timeUs - 45 * frame, it.sync) }.filter { it.timeUs >= -15 * frame }

    private fun hiddenCut(startUs: Long) = checkNotNull(VideoCuts.analyse(window(hiddenSamples, startUs), startUs, true, true))

    @Test fun `a source that hides pictures is never copied from its hidden pictures`() {
        val cut = hiddenCut(0)
        assertEquals(0L, cut.firstKeptUs)
        assertFalse(cut.firstKeptKey)
        val endTrim = plan(recipe(0, end = 2300), cut, hiddenFacts)
        assertEquals(VideoPictures.REENCODED, endTrim.pictures)
        assertEquals(0L, endTrim.clipStartUs)
        assertTrue(endTrim.dropsEarlySound)
        assertEquals(setOf(EditWarning.VIDEO_REENCODED), endTrim.warnings)
        for (recipe in listOf(recipe(0, end = 2500, muted = true), EditRecipe(EditCrop(0, 0, 640, 360), EditOrientation(1, false),
            video = VideoEdit(0, 2500)))) {
            val plan = plan(recipe, cut, hiddenFacts)
            assertEquals(VideoPictures.REENCODED, plan.pictures, "$recipe")
            assertEquals(setOf(EditWarning.VIDEO_REENCODED), plan.warnings, "$recipe")
        }
        assertEquals(VideoPictures.REENCODED, plan(recipe(0, end = 2300), null, hiddenFacts).pictures)
        assertTrue(plan(recipe(0, end = 2500), cut, hiddenFacts).isIdentity)
    }

    @Test fun `a start trim of a hiding source copies from a safe key frame and otherwise re-encodes, never joins`() {
        val onKey = plan(recipe(499, end = 2500), hiddenCut(499_000).let(::media3), hiddenFacts)
        assertEquals(VideoPictures.COPIED, onKey.pictures)
        assertEquals(15 * frame, onKey.clipStartUs)
        assertTrue(onKey.startsAtKeyFrame)
        assertEquals(emptySet<EditWarning>(), onKey.warnings)
        val inside = plan(recipe(600, end = 2500), hiddenCut(600_000).let(::media3), hiddenFacts)
        assertEquals(VideoPictures.REENCODED, inside.pictures)
        assertEquals(emptySet<EditWarning>(), inside.warnings)
    }

    @Test fun `a hiding source whose shown start is a safe key frame after zero is copied from it`() {
        val shifted = stream().map { CutSample(it.timeUs - 30 * frame + 10_000, it.sync) }
        val cut = checkNotNull(VideoCuts.analyse(window(shifted, 0), 0, ended = true, landsOnFirst = true))
        assertEquals(10_000L, cut.firstKeptUs)
        val plan = plan(recipe(0, end = 2300), cut, hiddenFacts)
        assertEquals(VideoPictures.COPIED, plan.pictures)
        assertEquals(10_000L, plan.clipStartUs)
        assertTrue(plan.startsAtKeyFrame)
        assertEquals(emptySet<EditWarning>(), plan.warnings)
        val atZero = checkNotNull(VideoCuts.analyse(window(stream().map { CutSample(it.timeUs - 30 * frame, it.sync) }, 0), 0, true, true))
        assertEquals(VideoPictures.REENCODED, plan(recipe(0, end = 2300), atZero, hiddenFacts).pictures)
    }

    @Test fun `sound hidden before the start is dropped while the pictures are copied`() {
        val plan = plan(recipe(0, end = 3000), null, facts.copy(audioHidden = true))
        assertEquals(VideoPictures.COPIED, plan.pictures)
        assertTrue(plan.dropsEarlySound)
        assertFalse(plan(recipe(0, end = 3000), null).dropsEarlySound)
    }

    private companion object {
        val ALL = VideoOutputFormat.entries.flatMap { it.video + it.audio }.toSet()
    }
}
