package com.mudlej.mjgallery.diagnostics

import arrow.core.Either
import com.mudlej.mjgallery.di.DiagnosticIo
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticClock
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryFailure
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryState
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryStateMachine
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryUpdate
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class LocalProcessSummaryController @Inject internal constructor(
    private val stateMachine: ProcessSummaryStateMachine,
    private val clock: DiagnosticClock,
    @DiagnosticIo private val dispatcher: CoroutineDispatcher,
) {
    private val mutex = Mutex()

    suspend fun update(state: ProcessSummaryState): Either<ProcessSummaryFailure, ProcessSummaryUpdate> =
        mutex.withLock {
            withContext(dispatcher) { stateMachine.update(state, clock.elapsedRealtimeMillis()) }
        }

    suspend fun refreshPending(): Either<ProcessSummaryFailure, ProcessSummaryUpdate> =
        mutex.withLock {
            withContext(dispatcher) { stateMachine.flush(clock.elapsedRealtimeMillis()) }
        }
}
