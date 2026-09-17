package com.mudlej.mjgallery.library

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RefreshConflationTest {
    @Test
    fun higherPriorityAuthorityTriggersSurviveEitherArrivalOrder() {
        assertEquals(
            RefreshTrigger.PERMISSION_RESULT,
            RefreshTrigger.RESUME.merge(RefreshTrigger.PERMISSION_RESULT),
        )
        assertEquals(
            RefreshTrigger.PERMISSION_RESULT,
            RefreshTrigger.PERMISSION_RESULT.merge(RefreshTrigger.RESUME),
        )
        assertEquals(
            RefreshTrigger.PROCESS_START,
            RefreshTrigger.RETRY.merge(RefreshTrigger.PROCESS_START),
        )
        assertEquals(
            RefreshTrigger.PROCESS_START,
            RefreshTrigger.PROCESS_START.merge(RefreshTrigger.RESUME),
        )
        RefreshTrigger.entries.forEach { trigger ->
            assertEquals(trigger, trigger.merge(trigger))
        }
    }

    @Test
    fun concurrentLifecycleStormCannotOverwritePendingPermissionResult() {
        val pending = AtomicReference<RefreshTrigger?>(RefreshTrigger.PERMISSION_RESULT)
        val start = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(4)
        try {
            val work = List(4) { index -> executor.submit {
                start.await()
                repeat(100) {
                    val trigger = if (index % 2 == 0) RefreshTrigger.RESUME else RefreshTrigger.RETRY
                    pending.updateAndGet { it.merge(trigger) }
                }
            } }
            start.countDown()
            work.forEach { it.get(3, TimeUnit.SECONDS) }
            assertEquals(RefreshTrigger.PERMISSION_RESULT, pending.getAndSet(null))
            assertNull(pending.get())
            pending.updateAndGet { it.merge(RefreshTrigger.RESUME) }
            assertEquals(RefreshTrigger.RESUME, pending.getAndSet(null))
        } finally {
            executor.shutdownNow()
            assertTrue(executor.awaitTermination(3, TimeUnit.SECONDS))
        }
    }
}
