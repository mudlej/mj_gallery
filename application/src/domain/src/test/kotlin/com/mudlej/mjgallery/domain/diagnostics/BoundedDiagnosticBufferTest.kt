package com.mudlej.mjgallery.domain.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BoundedDiagnosticBufferTest {
    @Test
    fun `higher severity evicts oldest lowest severity and preserves survivors FIFO`() {
        val buffer = buffer(capacity = 4)
        buffer.offer(Item(1, DiagnosticSeverity.WARNING))
        buffer.offer(Item(2, DiagnosticSeverity.INFO))
        buffer.offer(Item(3, DiagnosticSeverity.INFO))
        buffer.offer(Item(4, DiagnosticSeverity.ERROR))

        val result = buffer.offer(Item(5, DiagnosticSeverity.ERROR))

        assertTrue(result.accepted)
        assertEquals(DiagnosticSeverity.INFO, result.droppedSeverity)
        assertEquals(listOf(1, 3, 4, 5), buffer.drain().map(Item::id))
        assertEquals(DiagnosticSeverityCounts(info = 1), buffer.droppedCounts())
    }

    @Test
    fun `lower severity incoming event cannot displace queued errors`() {
        val buffer = buffer(capacity = 2)
        buffer.offer(Item(1, DiagnosticSeverity.ERROR))
        buffer.offer(Item(2, DiagnosticSeverity.ERROR))

        val result = buffer.offer(Item(3, DiagnosticSeverity.INFO))

        assertFalse(result.accepted)
        assertEquals(DiagnosticSeverity.INFO, result.droppedSeverity)
        assertEquals(listOf(1, 2), buffer.snapshot().map(Item::id))
        assertEquals(0, buffer.droppedCounts().error)
        assertEquals(1, buffer.droppedCounts().info)
    }

    @Test
    fun `equal severity overflow drops oldest and remains FIFO`() {
        val buffer = buffer(capacity = 3)
        repeat(4) { index -> buffer.offer(Item(index, DiagnosticSeverity.WARNING)) }

        assertEquals(listOf(1, 2, 3), buffer.drain().map(Item::id))
        assertEquals(DiagnosticSeverityCounts(warning = 1), buffer.droppedCounts())
    }

    @Test
    fun `default 256 boundary retains exactly capacity and counts each displaced severity`() {
        val buffer = buffer()
        repeat(BoundedDiagnosticBuffer.DEFAULT_CAPACITY) { index ->
            buffer.offer(Item(index, DiagnosticSeverity.INFO))
        }

        buffer.offer(Item(256, DiagnosticSeverity.WARNING))
        buffer.offer(Item(257, DiagnosticSeverity.ERROR))

        assertEquals(256, buffer.size)
        assertEquals(listOf(2, 3, 4), buffer.snapshot().take(3).map(Item::id))
        assertEquals(256, buffer.snapshot()[254].id)
        assertEquals(257, buffer.snapshot().last().id)
        assertEquals(DiagnosticSeverityCounts(info = 2), buffer.droppedCounts())
    }

    @Test
    fun `error replacing equal error drops oldest error rather than a newer one`() {
        val buffer = buffer(capacity = 2)
        buffer.offer(Item(10, DiagnosticSeverity.ERROR))
        buffer.offer(Item(11, DiagnosticSeverity.ERROR))
        buffer.offer(Item(12, DiagnosticSeverity.ERROR))

        assertEquals(listOf(11, 12), buffer.snapshot().map(Item::id))
        assertEquals(1, buffer.droppedCounts().error)
    }

    private fun buffer(capacity: Int = BoundedDiagnosticBuffer.DEFAULT_CAPACITY) =
        BoundedDiagnosticBuffer<Item>(capacity) { it.severity }

    private data class Item(val id: Int, val severity: DiagnosticSeverity)
}
