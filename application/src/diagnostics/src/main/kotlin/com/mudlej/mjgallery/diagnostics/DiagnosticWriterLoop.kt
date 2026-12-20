package com.mudlej.mjgallery.diagnostics

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.ReceiveChannel

internal suspend fun runDiagnosticWriterLoop(
    wake: ReceiveChannel<Unit>,
    onUnavailable: () -> Unit,
    flush: suspend () -> Unit,
) {
    for (ignored in wake) {
        try {
            flush()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: RuntimeException) {
            onUnavailable()
        }
    }
}
