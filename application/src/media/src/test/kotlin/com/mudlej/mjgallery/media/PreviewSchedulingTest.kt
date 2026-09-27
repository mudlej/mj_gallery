package com.mudlej.mjgallery.media

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class PreviewSchedulingTest {
    @Test fun `one global speculative slot and queued visible work takes precedence`() {
        val f = Fixture()
        f.work.acquirePrefetch(source(1), f.work.prefetchReceipt()) {}
        f.work.acquirePrefetch(source(2), f.work.prefetchReceipt()) {}
        assertEquals(listOf(1L), f.started)
        (3L..6L).forEach { f.work.acquireVisible(source(it)) {} }
        assertEquals(listOf(1L, 3L, 4L, 5L), f.started)
        f.callbacks[0](PreviewLoadOutcome.Error)
        assertEquals(listOf(1L, 3L, 4L, 5L, 6L), f.started)
        f.callbacks[1](PreviewLoadOutcome.Error)
        assertEquals(2L, f.started.last())
    }

    @Test fun `queued prefetch promotion shares its request and trim preserves visible owners`() {
        val f = Fixture()
        f.work.acquirePrefetch(source(1), f.work.prefetchReceipt()) {}
        f.work.acquirePrefetch(source(2), f.work.prefetchReceipt()) {}
        val results = mutableListOf<PreviewLoadOutcome>()
        f.work.acquireVisible(source(2), results::add)
        assertEquals(listOf(1L, 2L), f.started)
        f.work.cancelPrefetch()
        f.callbacks[1](PreviewLoadOutcome.Error)
        assertEquals(listOf(PreviewLoadOutcome.Error), results)
    }

    @Test fun `retry deadlines budgets and late attempts are shared and bounded`() {
        val f = Fixture()
        val results = mutableListOf<PreviewLoadOutcome>()
        var handle = f.work.acquireVisible(source(1), results::add)
        f.callbacks[0](PreviewLoadOutcome.Transient)
        handle.dispose()
        handle = f.work.acquireVisible(source(1), results::add)
        assertEquals(1, f.started.size)
        f.clock.advance(500)
        assertEquals(2, f.started.size)
        f.callbacks[0](PreviewLoadOutcome.Error)
        assertTrue(results.isEmpty())
        f.callbacks[1](PreviewLoadOutcome.Transient)
        f.clock.advance(1999)
        assertEquals(2, f.started.size)
        f.clock.advance(1)
        f.callbacks[2](PreviewLoadOutcome.Transient)
        assertEquals(listOf(PreviewLoadOutcome.Transient), results)
        handle.dispose()
        f.work.acquireVisible(source(1), results::add)
        assertEquals(3, f.started.size)
        f.work.retry(source(1))
        f.work.acquireVisible(source(1)) {}
        assertEquals(4, f.started.size)
    }

    @Test fun `an unexpected failure is not decoded again until it expires or is retried`() {
        val f = Fixture()
        val results = mutableListOf<PreviewLoadOutcome>()
        f.work.acquireVisible(source(1)) {}
        f.callbacks[0](PreviewLoadOutcome.Error)
        f.work.acquireVisible(source(1), results::add).dispose()
        f.work.acquirePrefetch(source(1), f.work.prefetchReceipt()) {}
        assertEquals(listOf(PreviewLoadOutcome.Error), results)
        assertEquals(1, f.started.size)
        f.work.retry(source(1))
        f.work.acquireVisible(source(1)) {}
        assertEquals(2, f.started.size)
        f.callbacks[1](PreviewLoadOutcome.Error)
        f.clock.advance(30_001)
        f.work.acquireVisible(source(1)) {}
        assertEquals(3, f.started.size)
    }

    @Test fun `essential prefetch shares all but one slot and outranks other speculation`() {
        val f = Fixture()
        f.work.acquirePrefetch(source(1), f.work.prefetchReceipt()) {}
        (2L..6L).forEach { f.work.acquirePrefetch(source(it), f.work.prefetchReceipt(), essential = true) {} }
        assertEquals(listOf(1L, 2L, 3L), f.started)
        f.callbacks[0](PreviewLoadOutcome.Error)
        assertEquals(listOf(1L, 2L, 3L, 4L), f.started)
        f.work.acquireVisible(source(7)) {}
        assertEquals(7L, f.started.last())
        (1..3).forEach { f.callbacks[it](PreviewLoadOutcome.Error) }
        assertEquals(listOf(1L, 2L, 3L, 4L, 7L, 5L, 6L), f.started)
    }

    @Test fun `videos never hold more than two slots so images can always start`() {
        val f = Fixture()
        (1L..4L).forEach { f.work.acquireVisible(video(it)) {} }
        assertEquals(listOf(1L, 2L), f.started)
        f.work.acquireVisible(source(10)) {}
        (11L..12L).forEach { f.work.acquirePrefetch(source(it), f.work.prefetchReceipt(), essential = true) {} }
        assertEquals(listOf(1L, 2L, 10L, 11L), f.started)
        f.callbacks[0](PreviewLoadOutcome.Error)
        assertEquals(3L, f.started.last())
    }

    @Test fun `only work without a visible owner persists its thumbnail before completing`() {
        val recorded = mutableMapOf<Long, Boolean>()
        val work = PreviewWorkCoordinator(object : PreviewWorkEngine {
            override fun enqueue(source: PreviewSource, completed: (PreviewLoadOutcome) -> Unit) = error("durability must be explicit")
            override fun enqueue(source: PreviewSource, durable: Boolean, completed: (PreviewLoadOutcome) -> Unit): PreviewWorkHandle {
                recorded[source.key.mediaStoreId] = durable
                return PreviewWorkHandle {}
            }
        }, PreviewPerformanceCounters(), Clock())
        work.acquirePrefetch(source(1), work.prefetchReceipt(), essential = true) {}
        work.acquirePrefetch(source(2), work.prefetchReceipt()) {}
        work.acquireVisible(source(3)) {}
        assertEquals(mapOf(1L to true, 3L to false), recorded)
    }

    private class Fixture {
        val started = mutableListOf<Long>()
        val callbacks = mutableListOf<(PreviewLoadOutcome) -> Unit>()
        val clock = Clock()
        val work = PreviewWorkCoordinator(PreviewWorkEngine { source, completed ->
            started += source.key.mediaStoreId; callbacks += completed
            PreviewWorkHandle {}
        }, PreviewPerformanceCounters(), clock)
    }
    private class Clock : PreviewRecovery() {
        private var time = 0L
        private var action: (() -> Unit)? = null
        private var deadline = 0L
        override fun now() = time
        override fun wakeAfter(milliseconds: Long, action: () -> Unit): PreviewWorkHandle {
            this.action = action; deadline = time + milliseconds
            return PreviewWorkHandle { this.action = null }
        }
        fun advance(delta: Long) { time += delta; if (time >= deadline) action?.also { action = null }?.invoke() }
    }
    private fun video(id: Long) = PreviewSource(MediaKey.create("external_primary", MediaKind.VIDEO, id).getOrNull()!!, 1, 100, 112)
    private fun source(id: Long) = PreviewSource(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!, 1, 100, 112)
}
