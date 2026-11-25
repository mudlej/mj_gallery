package com.mudlej.mjgallery.feature.browse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TimelineDayBlockTest {
    private fun block(count: Int, columns: Int, splitAt: Int = 0): List<List<Int>> {
        val rows = (count + columns - 1) / columns
        val last = count - (rows - 1) * columns
        return List(rows) { row ->
            List(if (row == rows - 1) last else columns) { column ->
                timelineTileCorners(row, rows, column, columns, last, splitAt)
            }
        }
    }

    private val ts = CORNER_TOP_START
    private val te = CORNER_TOP_END
    private val bs = CORNER_BOTTOM_START
    private val be = CORNER_BOTTOM_END

    @Test
    fun `a single tile owns every corner`() {
        assertEquals(listOf(listOf(ts or te or bs or be)), block(1, 3))
    }

    @Test
    fun `a full block rounds only its four outer tiles`() {
        assertEquals(
            listOf(listOf(ts, 0, te), listOf(0, 0, 0), listOf(bs, 0, be)),
            block(9, 3),
        )
    }

    @Test
    fun `a single row rounds both ends of the tiles it has`() {
        assertEquals(listOf(listOf(ts or bs, te or be)), block(2, 4))
        assertEquals(listOf(listOf(ts or bs, 0, 0, te or be)), block(4, 4))
    }

    @Test
    fun `a short last row hands the end corner to the tile above the gap`() {
        assertEquals(
            listOf(listOf(ts, 0, te or be), listOf(bs or be)),
            block(4, 3),
        )
        assertEquals(
            listOf(listOf(ts, 0, te), listOf(0, 0, be), listOf(bs, be)),
            block(8, 3),
        )
    }

    @Test
    fun `every block owns each corner exactly once`() {
        for (columns in 1..10) for (count in 1..(columns * 4)) {
            val masks = block(count, columns).flatten()
            val rows = (count + columns - 1) / columns
            val short = count - (rows - 1) * columns < columns && rows > 1
            assertEquals(1, masks.count { it and ts != 0 }, "top start $count/$columns")
            assertEquals(1, masks.count { it and te != 0 }, "top end $count/$columns")
            assertEquals(1, masks.count { it and bs != 0 }, "bottom start $count/$columns")
            assertEquals(if (short) 2 else 1, masks.count { it and be != 0 }, "bottom end $count/$columns")
        }
    }

    @Test
    fun `a hinge splits the block into two blocks`() {
        assertEquals(
            listOf(listOf(ts, te, ts, te), listOf(bs, be, bs, be)),
            block(8, 4, splitAt = 2),
        )
        assertEquals(
            listOf(listOf(ts, te, ts or bs, te or be), listOf(bs, be)),
            block(6, 4, splitAt = 2),
        )
        assertEquals(
            listOf(listOf(ts, te, ts, te or be), listOf(bs, be, bs or be)),
            block(7, 4, splitAt = 2),
        )
    }
}
