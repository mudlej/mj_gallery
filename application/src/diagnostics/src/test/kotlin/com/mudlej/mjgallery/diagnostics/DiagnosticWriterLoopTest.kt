package com.mudlej.mjgallery.diagnostics

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DiagnosticWriterLoopTest {
    @Test
    fun `runtime failure is isolated and a later explicit trigger retries`() = runBlocking {
        val wake = Channel<Unit>(Channel.UNLIMITED)
        val retried = CompletableDeferred<Unit>()
        var attempts = 0
        var unavailableTransitions = 0
        val writer = launch {
            runDiagnosticWriterLoop(
                wake = wake,
                onUnavailable = { unavailableTransitions++ },
                flush = {
                    attempts++
                    if (attempts == 1) throw RuntimeException("OEM failure")
                    retried.complete(Unit)
                },
            )
        }

        wake.send(Unit)
        wake.send(Unit)
        retried.await()
        writer.cancel()

        assertEquals(2, attempts)
        assertEquals(1, unavailableTransitions)
    }
}
