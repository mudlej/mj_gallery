package com.mudlej.mjgallery.library

import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal class CanonicalPreemption {
    private val active = AtomicReference<Job?>(null)
    private val preempted = AtomicReference<Job?>(null)
    private val consecutive = AtomicInteger(0)

    fun preempt() {
        if (consecutive.get() >= MAX_CONSECUTIVE_PREEMPTIONS) return
        val work = active.get() ?: return
        preempted.set(work)
        work.cancel()
    }

    suspend fun <T : Any> run(block: suspend () -> T): T? = coroutineScope {
        val work = async(start = CoroutineStart.LAZY) { block() }
        active.set(work)
        try {
            work.await().also { consecutive.set(0) }
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (!preempted.compareAndSet(work, null)) throw cancelled
            consecutive.incrementAndGet()
            null
        } finally {
            active.compareAndSet(work, null)
        }
    }
}

private const val MAX_CONSECUTIVE_PREEMPTIONS = 8
