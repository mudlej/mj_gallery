package com.mudlej.mjgallery.media.edit

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MarkCoversTest {
    private val source = PixelSize(1000, 800)

    private fun spans(covers: List<OutputCover>, row: Int): List<IntRange> {
        val list = ArrayList<IntRange>()
        for (cover in covers) cover.spans(row, list)
        return list
    }

    private fun spansOf(mark: MarkItem, row: Int): List<IntRange> {
        val recipe = EditRecipe(EditCrop(0, 0, source.width, source.height), marks = listOf(mark))
        return spans(MarkCovers.of(recipe, source, null), row)
    }

    @Test fun `a rectangle cover follows its outline and leaves the hollow clear`() {
        val mark = ShapeMark(1, EditShape.RECTANGLE, ImageRect(200f, 200f, 800f, 600f), 0.005f, -0x1000000)
        val row400 = spansOf(mark, 400)
        assertTrue(row400.any { 200 in it }, "left edge")
        assertTrue(row400.any { 800 in it }, "right edge")
        assertFalse(row400.any { 500 in it }, "hollow")
        assertTrue(spansOf(mark, 200).any { 500 in it }, "top edge")
    }

    @Test fun `a line cover follows where the ink runs`() {
        val mark = LineMark(1, false, ImagePoint(100f, 100f), ImagePoint(900f, 700f), 0.005f, -0x1000000)
        assertTrue(spansOf(mark, 400).any { 500 in it }, "the line crosses row 400 at column 500")
        assertTrue(spansOf(mark, 100).any { 100 in it }, "the line reaches its start")
        assertFalse(spansOf(mark, 400).any { 100 in it }, "the cover follows the line, not its whole box")
        assertFalse(spansOf(mark, 750).any { 500 in it }, "the line is above row 750")
    }
}
