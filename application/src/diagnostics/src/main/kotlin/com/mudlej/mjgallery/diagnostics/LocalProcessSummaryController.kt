package com.mudlej.mjgallery.diagnostics

import arrow.core.Either
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class LocalProcessSummaryController internal constructor(
    private val stateMachine: ProcessSummaryStateMachine,
    private val clock: DiagnosticClock,
    private val dispatcher: CoroutineDispatcher,
) : ProcessSummaryController {
    private val mutex = Mutex()

    override suspend fun updateProcessSummary(
        state: ProcessSummaryState,
    ): Either<ProcessSummaryFailure, ProcessSummaryUpdate> =
        mutex.withLock {
            withContext(dispatcher) { stateMachine.update(state, clock.elapsedRealtimeMillis()) }
        }

    override suspend fun refreshPendingProcessSummary(): Either<ProcessSummaryFailure, ProcessSummaryUpdate> =
        mutex.withLock {
            withContext(dispatcher) { stateMachine.flush(clock.elapsedRealtimeMillis()) }
        }
}
