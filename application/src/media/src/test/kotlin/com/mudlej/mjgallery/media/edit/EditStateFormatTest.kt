package com.mudlej.mjgallery.media.edit

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class EditStateFormatTest {
    private val crop = EditCrop(10, 20, 3000, 2000)
    private val hash = ContentHash("0123456789abcdef".repeat(4))
    private val other = ContentHash("f".repeat(64))
    private val frame = ImageRect(1.5f, 2.25f, 100f, 200.75f)

    private fun roundTrip(recipe: EditRecipe): EditRecipe? = EditStateFormat.decode(EditStateFormat.encode(recipe))?.recipe

    private val every = EditRecipe(crop, EditOrientation(3, true),
        ToneColor(1, -2, 3, -4, 5, -6, 7, -8, 9, -100),
        warp = EditWarp(-450, 17, -100),
        detail = EditDetail(100, -33, 1),
        finish = EditFinish(-100, 100, Long.MIN_VALUE + 7),
        hides = listOf(
            HideArea(1, EditShape.RECTANGLE, frame, HideStyle.REDACT, 0, 0x7f102030),
            HideArea(Long.MAX_VALUE, EditShape.ELLIPSE, ImageRect(-5f, -5f, 0f, 0f), HideStyle.PIXELATE, 40),
            HideArea(-3, EditShape.RECTANGLE, frame, HideStyle.BLUR, 100, -1),
        ),
        marks = listOf(
            StrokeMark(10, false, hash, frame, 0.01f, -16776961),
            StrokeMark(11, true, other, frame, 0.2f, 0x40ffff00),
            LineMark(12, false, ImagePoint(0f, 0f), ImagePoint(3000f, 2000f), 0.005f, -1),
            LineMark(13, true, ImagePoint(-1f, 2f), ImagePoint(4f, -8f), 0f, 0),
            ShapeMark(14, EditShape.RECTANGLE, frame, 0.03f, 5),
            ShapeMark(15, EditShape.ELLIPSE, frame, 0.04f, 6),
            TextMark(16, hash, ImagePoint(500f, 600f), 0.08f, 7, "rubik", TextLook.OUTLINE, MarkTextAlign.END),
            TextMark(17, other, ImagePoint(1f, 1f), 1f, 8, "عربي", TextLook.PLATE, MarkTextAlign.START),
        ),
        patches = listOf(ErasePatch(20, EditCrop(0, 0, 64, 32), hash), ErasePatch(21, EditCrop(5, 6, 7, 8), other)),
    )

    @Test fun `every field round trips exactly`() {
        assertEquals(every, roundTrip(every))
    }

    @Test fun `each field round trips on its own and leaves the others at their default`() {
        val base = EditRecipe(crop)
        listOf(
            base.copy(orientation = EditOrientation(1)),
            base.copy(orientation = EditOrientation(0, true)),
            base.copy(tone = ToneColor(tint = 100)),
            base.copy(tone = ToneColor(exposure = -100)),
            base.copy(warp = EditWarp(straighten = 1)),
            base.copy(warp = EditWarp(vertical = -1)),
            base.copy(warp = EditWarp(horizontal = 100)),
            base.copy(detail = EditDetail(sharpness = 5)),
            base.copy(detail = EditDetail(clarity = -5)),
            base.copy(detail = EditDetail(noiseReduction = 5)),
            base.copy(finish = EditFinish(vignette = 3)),
            base.copy(finish = EditFinish(grain = 3, grainSeed = 99)),
            base.copy(finish = EditFinish(grainSeed = 42)),
            base.copy(hides = every.hides.take(1)),
            base.copy(marks = every.marks.takeLast(1)),
            base.copy(patches = every.patches.take(1)),
        ).forEach { recipe -> assertEquals(recipe, roundTrip(recipe), recipe.toString()) }
    }

    @Test fun `a recipe at its defaults keeps only the core section and reads back equal`() {
        val plain = EditRecipe(crop)
        val bytes = EditStateFormat.encode(plain)
        assertEquals(6 + 6 + 4 * 5 + 2, bytes.size)
        assertEquals(plain, EditStateFormat.decode(bytes)?.recipe)
        assertArrayEquals(bytes, EditStateFormat.encode(EditRecipe(crop, warp = EditWarp(), hides = listOf(), finish = EditFinish())))
    }

    @Test fun `an unknown tag is skipped and an editor section is kept for its reader`() {
        val bytes = EditStateFormat.encode(every) {
            section(0x0F00) { int(1); long(2); string("later") }
            section(EditStateTags.EDITOR_FIRST) { string("SQUARE") }
            section(0x0099) { }
        }
        val record = checkNotNull(EditStateFormat.decode(bytes))
        assertEquals(every, record.recipe)
        assertEquals("SQUARE", record.section(EditStateTags.EDITOR_FIRST) { string() })
        assertNull(record.section(EditStateTags.EDITOR_FIRST + 1) { string() })
    }

    @Test fun `fields appended by a later version are ignored and fields it lacks read as defaults`() {
        val longer = sections(EditStateTags.CORE to core(extra = 99), EditStateTags.TONE to ints(1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 77))
        assertEquals(EditRecipe(crop, tone = ToneColor(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)), EditStateFormat.decode(longer)?.recipe)
        val shorter = sections(EditStateTags.CORE to core(), EditStateTags.TONE to ints(1, 2, 3))
        assertEquals(EditRecipe(crop, tone = ToneColor(1, 2, 3)), EditStateFormat.decode(shorter)?.recipe)
    }

    @Test fun `anything this version cannot read completely is refused`() {
        val good = EditStateFormat.encode(every)
        assertNull(EditStateFormat.decode(good.copyOf(good.size - 1)))
        assertNull(EditStateFormat.decode(good.copyOf().also { it[0] = 0 }))
        assertNull(EditStateFormat.decode(good.copyOf().also { it[5] = (EditStateFormat.VERSION + 1).toByte() }))
        assertNull(EditStateFormat.decode(ByteArray(0)))
        assertNull(EditStateFormat.decode(sections(EditStateTags.TONE to ints(1))))
        assertNull(EditStateFormat.decode(sections(EditStateTags.CORE to core(), EditStateTags.CORE to core())))
        assertNull(EditStateFormat.decode(sections(EditStateTags.CORE to core(turns = 4))))
        assertNull(EditStateFormat.decode(sections(EditStateTags.CORE to core(version = 2))))
        listOf(
            EditRecipe(crop, tone = ToneColor(contrast = 101)),
            EditRecipe(crop, warp = EditWarp(straighten = 451)),
            EditRecipe(crop, detail = EditDetail(sharpness = -1)),
            EditRecipe(crop, finish = EditFinish(grain = 101)),
            EditRecipe(crop, hides = listOf(HideArea(1, EditShape.RECTANGLE, frame, HideStyle.BLUR, 101))),
            EditRecipe(crop, hides = listOf(HideArea(1, EditShape.RECTANGLE, ImageRect(2f, 0f, 1f, 1f), HideStyle.REDACT))),
            EditRecipe(crop, marks = listOf(LineMark(1, false, ImagePoint(Float.NaN, 0f), ImagePoint(0f, 0f), 1f, 0))),
            EditRecipe(crop, marks = listOf(ShapeMark(1, EditShape.RECTANGLE, frame, -1f, 0))),
            EditRecipe(crop, marks = listOf(ShapeMark(1, EditShape.RECTANGLE, frame, 1f, 0), LineMark(1, true, ImagePoint(0f, 0f), ImagePoint(1f, 1f), 1f, 0))),
            EditRecipe(crop, patches = listOf(ErasePatch(1, EditCrop(5, 5, 5, 9), hash))),
        ).forEach { assertNull(roundTrip(it), it.toString()) }
    }

    @Test fun `an unknown enum code is refused rather than guessed`() {
        val bytes = EditStateFormat.encode(EditRecipe(crop, hides = every.hides.take(1)))
        val shapeAt = bytes.size - (4 + 4 + 1 + 16 + 1 + 4 + 4) + 8
        assertEquals(EditShape.RECTANGLE.ordinal, bytes[shapeAt].toInt())
        assertTrue(EditStateFormat.decode(bytes) != null)
        assertNull(EditStateFormat.decode(bytes.copyOf().also { it[shapeAt] = 9 }))
    }

    @Test fun `a video recipe is not written in this format yet`() {
        assertThrows(IllegalArgumentException::class.java) { EditStateFormat.encode(EditRecipe(crop, video = VideoEdit(0, 10))) }
    }

    private fun core(version: Int = EDIT_RECIPE_VERSION, turns: Int = 0, extra: Int? = null): ByteArray = bytes {
        writeInt(version); writeInt(crop.left); writeInt(crop.top); writeInt(crop.right); writeInt(crop.bottom)
        writeByte(turns); writeByte(0)
        extra?.let(::writeInt)
    }

    private fun ints(vararg values: Int) = bytes { values.forEach(::writeInt) }

    private fun sections(vararg sections: Pair<Int, ByteArray>): ByteArray = bytes {
        writeInt(0x4D4A4553); writeShort(EditStateFormat.VERSION)
        sections.forEach { (tag, payload) -> writeShort(tag); writeInt(payload.size); write(payload) }
    }

    private fun bytes(body: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).apply(body).flush() }.toByteArray()

    @Test fun `the header names the format and its version`() {
        val buffer = ByteBuffer.wrap(EditStateFormat.encode(EditRecipe(crop)))
        assertEquals(0x4D4A4553, buffer.int)
        assertEquals(EditStateFormat.VERSION, buffer.short.toInt())
        assertEquals(EditStateTags.CORE, buffer.short.toInt())
    }
}
