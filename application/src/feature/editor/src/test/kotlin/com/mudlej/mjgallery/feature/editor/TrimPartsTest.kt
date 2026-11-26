package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.ConstantRateFrames
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class TrimPartsTest {
    private val frames = ConstantRateFrames(1000.0 / 30, 10_000)
    private val whole = listOf(TrimSpan(0, 10_000))

    @Test fun `a split cuts at the start of the frame shown at the playhead`() {
        assertEquals(1_000L, TrimParts.splitPoint(whole, 1_000, frames, 100))
        assertEquals(1_033L, TrimParts.splitPoint(whole, 1_001, frames, 100))
        assertEquals(1_033L, TrimParts.splitPoint(whole, 1_033, frames, 100))
        val (parts, chosen) = checkNotNull(TrimParts.split(whole, 1_033))
        assertEquals(listOf(TrimSpan(0, 1_033), TrimSpan(1_033, 10_000)), parts)
        assertEquals(0, chosen)
        assertEquals(frames.firstAtOrAfter(1_001), frames.keptFrames(1_033, 10_000).first)
        assertEquals(frames.firstAtOrAfter(1_001) - 1, frames.keptFrames(0, 1_033).last)
    }

    @Test fun `no split on an edge, in a removed span, too close to an edge or at the cap`() {
        val cut = listOf(TrimSpan(0, 2_000), TrimSpan(3_000, 10_000))
        assertNull(TrimParts.splitPoint(cut, 2_500, frames, 100))
        assertNull(TrimParts.splitPoint(cut, 3_000, frames, 100))
        assertNull(TrimParts.splitPoint(cut, 0, frames, 100))
        assertNull(TrimParts.splitPoint(cut, 3_050, frames, 100))
        assertEquals(3_100L, TrimParts.splitPoint(cut, 3_100, frames, 100))
        assertNull(TrimParts.splitPoint(cut, 9_950, frames, 100))
        assertEquals(9_900L, TrimParts.splitPoint(cut, 9_900, frames, 100))
        val many = List(20) { TrimSpan(it * 500L, it * 500L + 400) }
        assertNull(TrimParts.splitPoint(many, 200, frames, 100))
        assertEquals(200L, TrimParts.splitPoint(many.dropLast(1), 200, frames, 100))
    }

    @Test fun `removing chooses the next part, or the previous at the end, and never the last one`() {
        val three = listOf(TrimSpan(0, 1_000), TrimSpan(1_000, 2_000), TrimSpan(2_000, 10_000))
        assertEquals(listOf(TrimSpan(0, 1_000), TrimSpan(2_000, 10_000)) to 1, TrimParts.remove(three, 1))
        assertEquals(listOf(TrimSpan(0, 1_000), TrimSpan(1_000, 2_000)) to 1, TrimParts.remove(three, 2))
        assertEquals(listOf(TrimSpan(1_000, 2_000), TrimSpan(2_000, 10_000)) to 0, TrimParts.remove(three, 0))
        assertNull(TrimParts.remove(whole, 0))
        assertNull(TrimParts.remove(three, 3))
    }

    @Test fun `a part reaches its neighbours and the strip finds the part under a position`() {
        val cut = listOf(TrimSpan(500, 2_000), TrimSpan(3_000, 4_000), TrimSpan(4_000, 9_000))
        assertEquals(TrimSpan(0, 3_000), TrimParts.limits(cut, 0, 10_000))
        assertEquals(TrimSpan(2_000, 4_000), TrimParts.limits(cut, 1, 10_000))
        assertEquals(TrimSpan(4_000, 10_000), TrimParts.limits(cut, 2, 10_000))
        assertNull(TrimParts.partAt(cut, 100))
        assertEquals(0, TrimParts.partAt(cut, 500))
        assertEquals(0, TrimParts.partAt(cut, 2_000))
        assertNull(TrimParts.partAt(cut, 2_500))
        assertEquals(2, TrimParts.partAt(cut, 4_000))
        assertEquals(2, TrimParts.partAt(cut, 9_000))
        assertNull(TrimParts.partAt(cut, 9_500))
        assertEquals(listOf(TrimSpan(0, 500), TrimSpan(2_000, 3_000), TrimSpan(9_000, 10_000)), TrimParts.removed(cut, 10_000))
        assertEquals(7_500L, TrimParts.lengthMs(cut))
        assertEquals(emptyList<TrimSpan>(), TrimParts.removed(whole, 10_000))
    }

    @Test fun `after undo or redo the part that changed is chosen`() {
        val before = listOf(TrimSpan(0, 1_000), TrimSpan(2_000, 10_000))
        val restored = listOf(TrimSpan(0, 1_000), TrimSpan(1_000, 2_000), TrimSpan(2_000, 10_000))
        assertEquals(1, TrimParts.chosenAfter(before, restored, 0))
        assertEquals(1, TrimParts.chosenAfter(restored, before, 2))
        assertEquals(0, TrimParts.chosenAfter(listOf(TrimSpan(0, 1_000), TrimSpan(1_000, 10_000)), whole, 1))
        assertEquals(1, TrimParts.chosenAfter(before, before, 1))
        assertEquals(0, TrimParts.chosenAfter(before, whole, 1))
    }
}
