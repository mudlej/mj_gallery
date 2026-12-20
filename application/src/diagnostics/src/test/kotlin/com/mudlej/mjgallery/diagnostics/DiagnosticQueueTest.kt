package com.mudlej.mjgallery.diagnostics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DiagnosticQueueTest {
    @Test
    fun `equal severity overflow retains newest in FIFO order`() {
        val queue = DiagnosticQueue()
        repeat(DiagnosticQueue.CAPACITY) { queue.offer(record(EncodedSeverity.INFO, it.toLong())) }

        queue.offer(record(EncodedSeverity.INFO, 256))

        val drain = queue.drainUnderStoreMutex()
        assertEquals(256, drain.records.size)
        assertFalse("\"wall_ms\":0" in drain.records.first().ndjson)
        assertTrue("\"wall_ms\":1" in drain.records.first().ndjson)
        assertTrue("\"wall_ms\":256" in drain.records.last().ndjson)
        assertEquals(SeverityCounts(info = 1), drain.drops)
    }

    @Test
    fun `higher severity evicts oldest lowest severity and lower severity never evicts error`() {
        val queue = DiagnosticQueue()
        repeat(128) { queue.offer(record(EncodedSeverity.INFO, it.toLong())) }
        repeat(128) { queue.offer(record(EncodedSeverity.ERROR, (1000 + it).toLong())) }

        queue.offer(record(EncodedSeverity.WARNING, 2000))
        queue.offer(record(EncodedSeverity.INFO, 2001))

        val drain = queue.drainUnderStoreMutex()
        assertEquals(127, drain.records.count { it.severity == EncodedSeverity.INFO })
        assertEquals(128, drain.records.count { it.severity == EncodedSeverity.ERROR })
        assertEquals(1, drain.records.count { it.severity == EncodedSeverity.WARNING })
        assertEquals(SeverityCounts(info = 2), drain.drops)
    }

    @Test
    fun `clear queue access is the epoch linearization barrier`() {
        val queue = DiagnosticQueue()
        var epoch = "old"
        queue.offer(record(EncodedSeverity.INFO, 1))
        val insideBarrier = CountDownLatch(1)
        val releaseBarrier = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val clear = executor.submit {
                queue.clearUnderStoreMutex {
                    epoch = "new"
                    insideBarrier.countDown()
                    assertTrue(releaseBarrier.await(5, TimeUnit.SECONDS))
                }
            }
            assertTrue(insideBarrier.await(5, TimeUnit.SECONDS))
            val later = executor.submit {
                queue.offer {
                    check(epoch == "new")
                    record(EncodedSeverity.WARNING, 2)
                }
            }
            assertFalse(later.isDone)
            releaseBarrier.countDown()
            clear.get(5, TimeUnit.SECONDS)
            later.get(5, TimeUnit.SECONDS)

            val drain = queue.drainUnderStoreMutex()
            assertEquals(1, drain.records.size)
            assertTrue("\"wall_ms\":2" in drain.records.single().ndjson)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `clear resets unreported and lifetime drop totals`() {
        val queue = DiagnosticQueue(capacity = 1)
        queue.offer(record(EncodedSeverity.INFO, 1))
        queue.offer(record(EncodedSeverity.INFO, 2))
        assertEquals(SeverityCounts(info = 1), queue.snapshot().lifetimeDrops)
        assertEquals(SeverityCounts(info = 1), queue.snapshot().unreportedDrops)

        val clear = queue.clearUnderStoreMutex()

        assertEquals(SeverityCounts(info = 1), clear.discarded)
        assertEquals(SeverityCounts(), clear.lifetimeDrops)
        assertEquals(0, queue.snapshot().size)
        assertEquals(SeverityCounts(), queue.snapshot().lifetimeDrops)
        assertEquals(SeverityCounts(), queue.snapshot().unreportedDrops)

        queue.offer(record(EncodedSeverity.WARNING, 3))
        queue.offer(record(EncodedSeverity.WARNING, 4))
        assertEquals(SeverityCounts(warning = 1), queue.snapshot().lifetimeDrops)
    }

    private fun record(severity: EncodedSeverity, wall: Long) = EncodedDiagnosticRecord.event(
        severity = severity,
        code = EncodedEventCode.OWNER_LIFECYCLE,
        component = EncodedComponent.DIAGNOSTICS,
        phase = EncodedPhase.STARTED,
        buildId = SafeIdentifier.checked("build"),
        sessionId = SafeIdentifier.checked("session"),
        wallTimeMillis = wall,
        monotonicTimeMillis = wall,
    )
}
