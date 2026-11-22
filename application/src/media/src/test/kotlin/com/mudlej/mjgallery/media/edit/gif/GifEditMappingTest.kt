package com.mudlej.mjgallery.media.edit.gif

import arrow.core.getOrElse
import com.mudlej.mjgallery.media.edit.AnimatedFailure
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditWarning
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GifEditMappingTest {
    private fun plan(bytes: ByteArray, kept: IntRange): GifTrimPlan {
        val source = GifBytes.of(bytes)
        val facts = GifTrim.read(source).getOrElse { throw AssertionError(it.toString()) }
        return GifTrim.plan(source, facts, kept).getOrElse { throw AssertionError(it.toString()) }
    }

    @Test
    fun `each named loss of the plan becomes one save warning`() {
        val left = IntArray(200) { 0x010000 * it + 0x30 }
        val right = IntArray(200) { 0x000100 * it + 0x3000 }
        val many = GifFixture(32, 16).comment("made by hand").frame(0, 0, 16, 16, IntArray(256) { it % 200 }, 10, 1, local = left)
            .frame(16, 0, 16, 16, IntArray(256) { it % 200 }, 20, 1, local = right).frame(0, 0, 1, 1, intArrayOf(5), 30, local = left)
            .bytes()
        assertEquals(setOf(EditWarning.COLOURS_REDUCED, EditWarning.EXTRA_BLOCKS_NOT_KEPT), plan(many, 1..2).warnings())
        val plain = GifFixture(2, 1, palette(0x000000, 0xff0000)).frame(0, 0, 2, 1, intArrayOf(0, 1), 10, 1)
            .frame(0, 0, 2, 1, intArrayOf(1, 0), 10, 1).frame(0, 0, 2, 1, intArrayOf(1, 1), 10).bytes()
        assertEquals(emptySet<EditWarning>(), plan(plain, 1..2).warnings())
        val noted = GifFixture(2, 1, palette(0x000000, 0xff0000)).application("XMP DataXMP", "x".toByteArray())
            .frame(0, 0, 2, 1, intArrayOf(0, 1), 10, 1).frame(0, 0, 2, 1, intArrayOf(1, 0), 10, 1).bytes()
        assertEquals(setOf(EditWarning.EXTRA_BLOCKS_NOT_KEPT), plan(noted, 0..1).warnings())
    }

    @Test
    fun `reader refusals keep their reason and trim refusals map to save failures`() {
        val reasons = GifProblem.entries.associateWith { GifError(it, "").toAnimatedFailure() }
        assertEquals(AnimatedFailure.MALFORMED, reasons[GifProblem.MALFORMED])
        assertEquals(AnimatedFailure.UNSUPPORTED, reasons[GifProblem.UNSUPPORTED])
        assertEquals(AnimatedFailure.TOO_LARGE, reasons[GifProblem.TOO_LARGE])
        assertEquals(AnimatedFailure.NOT_ANIMATED, reasons[GifProblem.NOT_ANIMATED])
        assertEquals(AnimatedFailure.UNREADABLE, reasons[GifProblem.UNREADABLE])
        assertEquals(EditFailure.SOURCE_CHANGED, GifError(GifProblem.OUT_OF_RANGE, "").toEditFailure())
        assertEquals(EditFailure.VERIFY_FAILED, GifError(GifProblem.MISMATCH, "").toEditFailure())
        assertEquals(EditFailure.UNSUPPORTED, GifError(GifProblem.TOO_LARGE, "").toEditFailure())
        assertEquals(EditFailure.UNREADABLE, GifError(GifProblem.MALFORMED, "").toEditFailure())
    }
}
