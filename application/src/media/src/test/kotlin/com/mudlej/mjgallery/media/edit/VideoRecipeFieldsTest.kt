package com.mudlej.mjgallery.media.edit

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VideoRecipeFieldsTest {
    private val frame = 33_333L
    private val facts = VideoFacts(
        containerMimeType = "video/mp4", videoMimeType = "video/avc", audioMimeType = "audio/mp4a-latm",
        width = 640, height = 360, codedWidth = 640, codedHeight = 360, rotation = 0, durationMs = 4000, videoDurationUs = 4_000_000,
        frameRate = 30.0, videoBitrate = 2_000_000, hdr = false, hdrEncoderAvailable = false, encoders = ENCODERS,
        sizeBytes = 10_000_000, audioSampleRate = 48_000,
    )
    private val full = EditCrop(0, 0, 640, 360)
    private val pictures = LongArray(120) { it * frame }

    private fun roundTrip(recipe: EditRecipe): EditRecipe? = EditStateFormat.decode(EditStateFormat.encode(recipe))?.recipe

    private fun twenty() = List(VIDEO_MAX_PARTS) { VideoRange(it * 200L, it * 200L + 150) }

    private val every = EditRecipe(EditCrop(2, 4, 600, 340), EditOrientation(1, true), ToneColor(5, -5, 10, -10, 20, -20, 30, -30, 40, -40),
        video = VideoEdit(twenty(), muted = true, volume = 0, speed = VideoSpeed(400)))

    @Test fun `every video field round trips, up to twenty parts and every speed`() {
        assertEquals(every, roundTrip(every))
        val base = EditRecipe(full, video = VideoEdit(0, 4000))
        val cases = listOf(
            base,
            base.copy(video = VideoEdit(twenty())),
            base.copy(video = VideoEdit(listOf(VideoRange(0, 1000), VideoRange(1000, 2000), VideoRange(3000, 4000)))),
            base.copy(video = VideoEdit(0, 4000, muted = true)),
            base.copy(video = VideoEdit(0, 4000, volume = VIDEO_MAX_VOLUME)),
            base.copy(video = VideoEdit(1, Long.MAX_VALUE, volume = 37)),
            base.copy(tone = ToneColor(exposure = 100)),
            base.copy(tone = ToneColor(tint = -100, saturation = 3)),
            base.copy(crop = EditCrop(100, 40, 420, 280)),
            base.copy(orientation = EditOrientation(3)),
            base.copy(orientation = EditOrientation(2, true)),
        ) + VideoSpeed.STEPS.map { base.copy(video = VideoEdit(listOf(VideoRange(0, 4000)), speed = VideoSpeed(it))) }
        cases.forEach { recipe -> assertEquals(recipe, roundTrip(recipe), recipe.toString()) }
    }

    @Test fun `a photo recipe has no video section and a video recipe always has one`() {
        assertNull(roundTrip(EditRecipe(full))?.video)
        val bytes = EditStateFormat.encode(EditRecipe(full, video = VideoEdit(0, 4000)))
        val plain = EditStateFormat.encode(EditRecipe(full))
        assertEquals(plain.size + 6 + 4 + (4 + 16) + 1 + 4 + 4, bytes.size)
        assertArrayEquals(bytes, EditStateFormat.encode(EditRecipe(full, video = VideoEdit(listOf(VideoRange(0, 4000)), speed = VideoSpeed.NORMAL))))
    }

    @Test fun `unknown tags are skipped and editor sections stay readable beside the video section`() {
        val bytes = EditStateFormat.encode(every) {
            section(0x0004) { long(9) }
            section(0x0F00) { string("later") }
            section(EditStateTags.EDITOR_FIRST + 2) { int(7) }
        }
        val record = checkNotNull(EditStateFormat.decode(bytes))
        assertEquals(every, record.recipe)
        assertEquals(7, record.section(EditStateTags.EDITOR_FIRST + 2) { int() })
    }

    @Test fun `fields a later version appends are ignored and fields an earlier one lacks are defaults`() {
        val parts = listOf(VideoRange(0, 1000), VideoRange(2000, 3000))
        val older = sections(CORE to core(), VIDEO to video(parts))
        assertEquals(EditRecipe(full, video = VideoEdit(parts)), EditStateFormat.decode(older)?.recipe)
        val newer = sections(CORE to core(), VIDEO to video(parts, muted = 0, volume = 50, speed = 200, extra = 99))
        assertEquals(EditRecipe(full, video = VideoEdit(parts, volume = 50, speed = VideoSpeed(200))), EditStateFormat.decode(newer)?.recipe)
    }

    @Test fun `a video value no editor can set makes the record unreadable`() {
        val one = listOf(VideoRange(0, 1000))
        listOf(
            sections(CORE to core(), VIDEO to video(emptyList())),
            sections(CORE to core(), VIDEO to video(List(VIDEO_MAX_PARTS + 1) { VideoRange(it * 100L, it * 100L + 50) })),
            sections(CORE to core(), VIDEO to video(listOf(VideoRange(0, 2000), VideoRange(1000, 3000)))),
            sections(CORE to core(), VIDEO to video(listOf(VideoRange(2000, 3000), VideoRange(0, 1000)))),
            sections(CORE to core(), VIDEO to rawParts(500, 500)),
            sections(CORE to core(), VIDEO to rawParts(-1, 500)),
            sections(CORE to core(), VIDEO to video(one, muted = 2)),
            sections(CORE to core(), VIDEO to video(one, volume = VIDEO_MAX_VOLUME + 1)),
            sections(CORE to core(), VIDEO to video(one, volume = -1)),
            sections(CORE to core(), VIDEO to video(one, speed = 0)),
            sections(CORE to core(), VIDEO to video(one, speed = 110)),
            sections(CORE to core(), VIDEO to video(one), VIDEO to video(one)),
        ).forEachIndexed { index, bytes -> assertNull(EditStateFormat.decode(bytes), "case $index") }
        assertThrows(IllegalArgumentException::class.java) { VideoSpeed(110) }
    }

    @Test fun `defaults are no change and the recipe at its defaults is the recipe of before`() {
        val old = EditRecipe(full, video = VideoEdit(0, 4000))
        val explicit = EditRecipe(full, tone = ToneColor.IDENTITY, video = VideoEdit(listOf(VideoRange(0, 4000)), false, VIDEO_FULL_VOLUME,
            VideoSpeed.NORMAL))
        assertEquals(old, explicit)
        assertEquals(old.hashCode(), explicit.hashCode())
        assertTrue(explicit.isIdentity(source()))
        assertTrue(checkNotNull(roundTrip(explicit)).isIdentity(source()))
        assertFalse(old.copy(video = VideoEdit(listOf(VideoRange(0, 4000)), speed = VideoSpeed(50))).isIdentity(source()))
        assertFalse(old.copy(tone = ToneColor(warmth = 1)).isIdentity(source()))
        assertFalse(old.copy(detail = EditDetail(sharpness = 1)).isIdentity(source()))
        assertNull(videoRecipeRefusal(explicit))
    }

    @Test fun `plans of recipes at their defaults are the plans of before, in every mode`() {
        val samples = (0 until 120).map { CutSample(it * frame, it % 30 == 0) }
        val ranges = listOf(0L to 4000L, 0L to 3000L, 1000L to 4000L, 1010L to 3500L)
        var cases = 0
        for ((start, end) in ranges) for (muted in listOf(false, true)) for (volume in listOf(100, 50)) for (crop in listOf(full, EditCrop(100, 40, 420, 280))) {
            val startUs = start * 1000
            val cut = if (start > 0) VideoCuts.analyse(samples.drop(samples.indexOfLast { it.sync && it.timeUs <= startUs }), startUs,
                ended = true, landsOnFirst = true) else null
            val before = EditRecipe(crop, video = VideoEdit(start, end, muted, volume))
            val now = checkNotNull(roundTrip(EditRecipe(crop, tone = ToneColor(), video = VideoEdit(listOf(VideoRange(start, end)), muted,
                volume, VideoSpeed.NORMAL))))
            val a = VideoExportPlanner.plan(facts, before, cut = cut)
            val b = VideoExportPlanner.plan(facts, now, cut = cut)
            assertEquals(a, b, "$start..$end $muted $volume $crop")
            assertTrue(a.isRight())
            cases++
        }
        val parted = VideoEdit(listOf(VideoRange(0, 1000), VideoRange(2000, 3000), VideoRange(3500, 4000)))
        val partedNow = checkNotNull(roundTrip(EditRecipe(full, video = parted)))
        assertEquals(VideoExportPlanner.plan(facts, EditRecipe(full, video = parted), pictures = pictures),
            VideoExportPlanner.plan(facts, partedNow, pictures = pictures))
        assertTrue(VideoExportPlanner.plan(facts, partedNow, pictures = pictures).isRight())
        assertEquals(32, cases)
    }

    @Test fun `the video export refuses every field it cannot write yet, loudly`() {
        val base = EditRecipe(full, video = VideoEdit(500, 3500))
        val single = listOf(base, base.copy(video = VideoEdit(listOf(VideoRange(0, 1000), VideoRange(2000, 3000)))))
        val hash = ContentHash("2".repeat(64))
        val area = ImageRect(1f, 1f, 9f, 9f)
        for (recipe in single) {
            val unbuilt = listOf(
                    recipe.copy(warp = EditWarp(straighten = 1)),
                    recipe.copy(detail = EditDetail(clarity = -1)),
                    recipe.copy(finish = EditFinish(grain = 1)),
                    recipe.copy(hides = listOf(HideArea(1, EditShape.RECTANGLE, area, HideStyle.REDACT))),
                    recipe.copy(marks = listOf(ShapeMark(1, EditShape.ELLIPSE, area, 0.01f, -1))),
                    recipe.copy(patches = listOf(ErasePatch(1, EditCrop(0, 0, 4, 4), hash))),
                )
            unbuilt.forEach { changed ->
                assertEquals(EditError(EditFailure.UNSUPPORTED), videoRecipeRefusal(changed), changed.toString())
                assertEquals(EditError(EditFailure.UNSUPPORTED), VideoExportPlanner.plan(facts, changed, pictures = pictures).leftOrNull(),
                    changed.toString())
            }
            assertTrue(VideoExportPlanner.plan(facts, recipe, pictures = pictures).isRight())
            assertTrue(VideoExportPlanner.plan(facts, recipe.copy(finish = EditFinish(grainSeed = 5)), pictures = pictures).isRight())
            VideoSpeed.STEPS.map { recipe.copy(video = checkNotNull(recipe.video).copy(speed = VideoSpeed(it))) }.forEach { sped ->
                assertNull(videoRecipeRefusal(sped))
                assertTrue(VideoExportPlanner.plan(facts, sped, pictures = pictures).isRight(), sped.toString())
            }
            assertTrue(VideoExportPlanner.plan(facts, recipe.copy(tone = ToneColor(tint = -1)), pictures = pictures).isRight())
        }
    }

    private fun source() = VideoSource(640, 360, 4000, 33.3, true, "video/mp4", emptySet())

    private fun core(): ByteArray = bytes {
        writeInt(EDIT_RECIPE_VERSION); writeInt(full.left); writeInt(full.top); writeInt(full.right); writeInt(full.bottom)
        writeByte(0); writeByte(0)
    }

    private fun video(parts: List<VideoRange>, muted: Int? = null, volume: Int? = null, speed: Int? = null, extra: Int? = null) = bytes {
        writeInt(parts.size)
        parts.forEach { writeInt(16); writeLong(it.startMs); writeLong(it.endMs) }
        val fields = listOf(muted, volume, speed, extra)
        val last = fields.indexOfLast { it != null }
        if (last >= 0) writeByte(muted ?: 0)
        if (last >= 1) writeInt(volume ?: VIDEO_FULL_VOLUME)
        if (last >= 2) writeInt(speed ?: VideoSpeed.NORMAL.hundredths)
        if (last >= 3) writeInt(checkNotNull(extra))
    }

    private fun rawParts(start: Long, end: Long) = bytes {
        writeInt(1); writeInt(16); writeLong(start); writeLong(end)
    }

    private fun sections(vararg sections: Pair<Int, ByteArray>): ByteArray = bytes {
        writeInt(0x4D4A4553); writeShort(EditStateFormat.VERSION)
        sections.forEach { (tag, payload) -> writeShort(tag); writeInt(payload.size); write(payload) }
    }

    private fun bytes(body: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).apply(body).flush() }.toByteArray()

    private companion object {
        const val CORE = EditStateTags.CORE
        const val VIDEO = EditStateTags.VIDEO
        val ENCODERS = VideoOutputFormat.entries.flatMap { it.video + it.audio }.toSet()
    }
}
