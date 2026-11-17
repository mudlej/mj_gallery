package com.mudlej.mjgallery.feature.memories

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.library.MemoryResume
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

internal fun memoryTestTile(id: Long) = MediaTile(
    requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
    "$id.jpg", "image/jpeg", 4000, 3000, 0, 0, 0, 1, 1,
)

class MemoryPresentationTest {
    @Test
    fun `one cover fills the card and two covers share it equally`() {
        assertEquals(listOf(MosaicCell(0, 0, 400, 500)), mosaicCells(1, 400, 500, 4))
        assertEquals(listOf(MosaicCell(0, 0, 198, 500), MosaicCell(202, 0, 198, 500)), mosaicCells(2, 400, 500, 4))
    }

    @Test
    fun `a card taller than wide puts the oldest cover on top`() {
        assertEquals(
            listOf(MosaicCell(0, 0, 400, 300), MosaicCell(0, 304, 198, 196), MosaicCell(202, 304, 198, 196)),
            mosaicCells(3, 400, 500, 4),
        )
        val four = mosaicCells(4, 400, 500, 4)
        assertEquals(MosaicCell(0, 0, 400, 300), four.first())
        assertEquals(listOf(0, 134, 268), four.drop(1).map { it.left })
        assertEquals(400, four.last().left + four.last().width)
        assertTrue(four.drop(1).all { it.top == 304 && it.height == 196 })
    }

    @Test
    fun `a card at least as wide as tall puts the oldest cover at the start`() {
        assertEquals(
            listOf(MosaicCell(0, 0, 372, 400), MosaicCell(376, 0, 224, 198), MosaicCell(376, 202, 224, 198)),
            mosaicCells(3, 600, 400, 4),
        )
        val four = mosaicCells(4, 600, 400, 4)
        assertEquals(MosaicCell(0, 0, 372, 400), four.first())
        assertEquals(listOf(0, 134, 268), four.drop(1).map { it.top })
        assertEquals(400, four.last().top + four.last().height)
        assertEquals(MosaicCell(0, 0, 248, 400), mosaicCells(3, 400, 400, 4).first())
    }

    @Test
    fun `mosaic cells never overlap and stay inside tiny cards`() {
        for (count in 1..4) for ((width, height) in listOf(1 to 1, 3 to 9, 9 to 3, 1080 to 1350)) {
            val cells = mosaicCells(count, width, height, 2)
            assertEquals(count, cells.size)
            assertTrue(cells.all { it.width >= 1 && it.height >= 1 && it.left >= 0 && it.top >= 0 })
        }
        assertEquals(1000, mosaicCells(4, 1000, 1250, 5).first().longEdge)
    }

    @Test
    fun `a compact region is one column with a tall hero`() {
        val spec = memoryGridSpec(regionWidthDp = 412f, viewportHeightDp = 800f)

        assertEquals(1, spec.columns)
        assertEquals(380f, spec.heroWidthDp, 0.01f)
        assertEquals(475f, spec.heroHeightDp, 0.01f)
        assertEquals(380f, spec.cardWidthDp, 0.01f)
        assertEquals(380f / 1.5f, spec.cardHeightDp, 0.01f)
    }

    @Test
    fun `no card is taller than most of the viewport`() {
        val spec = memoryGridSpec(regionWidthDp = 412f, viewportHeightDp = 500f)

        assertEquals(360f, spec.heroHeightDp, 0.01f)
        assertEquals(380f, spec.heroWidthDp, 0.01f)
        assertEquals(380f / 1.5f, spec.cardHeightDp, 0.01f)
    }

    @Test
    fun `a wide region fits cells of at least 320 dp and a full row hero`() {
        assertEquals(1, memoryGridSpec(600f, 2000f).columns)
        assertEquals(2, memoryGridSpec(688f, 2000f).columns)
        val spec = memoryGridSpec(regionWidthDp = 1040f, viewportHeightDp = 2000f)

        assertEquals(3, spec.columns)
        assertEquals(1008f, spec.heroWidthDp, 0.01f)
        assertEquals(567f, spec.heroHeightDp, 0.01f)
        assertEquals(325.33f, spec.cardWidthDp, 0.01f)
        assertEquals(244f, spec.cardHeightDp, 0.01f)
    }

    @Test
    fun `an unfinished memory wins over a seen one`() {
        assertEquals(MemoryMark.NONE, card().mark())
        assertEquals(MemoryMark.SEEN, card(seen = true).mark())
        assertEquals(MemoryMark.CONTINUE, card(seen = true, resumeOrdinal = 3).mark())
    }

    @Test
    fun `progress counts the item being resumed`() {
        assertNull(card().progressFraction())
        assertNull(card().resumeItemNumber())
        assertEquals(4, card(resumeOrdinal = 3).resumeItemNumber())
        assertEquals(4f / 9f, card(resumeOrdinal = 3).progressFraction())
        assertEquals(9, card(resumeOrdinal = 20).resumeItemNumber())
        assertEquals(1f, card(resumeOrdinal = 20).progressFraction())
    }

    private fun card(seen: Boolean = false, resumeOrdinal: Int? = null) = MemoryCard(
        cohort = MemoryCohort(MemoryMilestone(MemoryMilestoneUnit.YEARS, 1), 20_000, "UTC"),
        count = 9,
        covers = listOf(memoryTestTile(1)),
        seen = seen,
        resume = resumeOrdinal?.let { MemoryResume(memoryTestTile(1).key, it, 0, memoryTestTile(1)) },
    )
}
