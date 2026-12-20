package com.mudlej.mjgallery.diagnostics

import arrow.core.Either
import arrow.core.right
import java.nio.ByteBuffer
import java.nio.ByteOrder

@JvmInline
value class ProcessOperationHash(val value: Long)

enum class ProcessRouteCategory(val wireCode: Byte) {
    TIMELINE(1),
    ALBUMS(2),
    FOLDERS(3),
    MEMORIES(4),
    TRASH(5),
    SETTINGS(6),
    ABOUT(7),
    LICENSES(8),
    DIAGNOSTICS(9),
    VIEWER(10),
    EDITOR(11),
}

data class ProcessOperationSummary(
    val operationHash: ProcessOperationHash,
    val phase: DiagnosticOperationPhase,
)

data class ProcessSummaryState(
    val route: ProcessRouteCategory,
    val activeAcceptedOperationCount: Int,
    val representedOperations: List<ProcessOperationSummary>,
) {
    init {
        require(activeAcceptedOperationCount >= 0)
        require(representedOperations.size <= ProcessSummaryEncoder.MAX_REPRESENTED_OPERATIONS)
        require(representedOperations.distinctBy { it.operationHash }.size == representedOperations.size) {
            "A process summary cannot contain a duplicate operation hash"
        }
    }
}

private const val PROCESS_SUMMARY_VERSION: Byte = 1
private const val PROCESS_SUMMARY_FIXED_BYTES = 1 + 1 + Int.SIZE_BYTES + 1
private const val PROCESS_SUMMARY_OPERATION_BYTES = Long.SIZE_BYTES + 1
private const val PROCESS_SUMMARY_MAX_OPERATIONS =
    (ProcessSummaryPayload.MAX_BYTES - PROCESS_SUMMARY_FIXED_BYTES) / PROCESS_SUMMARY_OPERATION_BYTES
private val MAX_PROCESS_ROUTE_WIRE = ProcessRouteCategory.entries.maxOf { it.wireCode.toInt() }
private val MAX_PROCESS_PHASE_WIRE = DiagnosticOperationPhase.entries.maxOf { it.wireCode.toInt() }

internal class ProcessSummaryEncoder {
    fun encode(state: ProcessSummaryState): ProcessSummaryPayload {
        val operations = state.representedOperations.sortedBy { it.operationHash.value }
        val size = PROCESS_SUMMARY_FIXED_BYTES + operations.size * PROCESS_SUMMARY_OPERATION_BYTES
        val buffer = ByteBuffer.allocate(size).order(ByteOrder.BIG_ENDIAN)
        buffer.put(PROCESS_SUMMARY_VERSION)
        buffer.put(state.route.wireCode)
        buffer.putInt(state.activeAcceptedOperationCount)
        buffer.put(operations.size.toByte())
        operations.forEach { operation ->
            buffer.putLong(operation.operationHash.value)
            buffer.put(operation.phase.wireCode)
        }
        return ProcessSummaryPayload.from(buffer.array())
    }

    companion object {
        const val MAX_REPRESENTED_OPERATIONS =
            (ProcessSummaryPayload.MAX_BYTES - PROCESS_SUMMARY_FIXED_BYTES) / PROCESS_SUMMARY_OPERATION_BYTES
    }
}

internal fun validatedProcessSummary(bytes: ByteArray?): ProcessSummaryPayload? {
    if (bytes == null || bytes.size !in PROCESS_SUMMARY_FIXED_BYTES..ProcessSummaryPayload.MAX_BYTES) return null
    val input = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
    if (input.get() != PROCESS_SUMMARY_VERSION) return null
    val route = input.get().toInt() and 0xff
    val activeCount = input.int
    val operationCount = input.get().toInt() and 0xff
    if (route !in 1..MAX_PROCESS_ROUTE_WIRE || activeCount < 0 || operationCount > PROCESS_SUMMARY_MAX_OPERATIONS) {
        return null
    }
    if (bytes.size != PROCESS_SUMMARY_FIXED_BYTES + operationCount * PROCESS_SUMMARY_OPERATION_BYTES) return null
    repeat(operationCount) {
        input.long
        if ((input.get().toInt() and 0xff) !in 1..MAX_PROCESS_PHASE_WIRE) return null
    }
    return ProcessSummaryPayload.from(bytes)
}

private val DiagnosticOperationPhase.wireCode: Byte
    get() = when (this) {
        DiagnosticOperationPhase.REQUESTED -> 1
        DiagnosticOperationPhase.ACCEPTED -> 2
        DiagnosticOperationPhase.PREFLIGHT -> 3
        DiagnosticOperationPhase.WAITING_FOR_CONSENT -> 4
        DiagnosticOperationPhase.APPLYING -> 5
        DiagnosticOperationPhase.VERIFYING -> 6
        DiagnosticOperationPhase.COMMITTING -> 7
        DiagnosticOperationPhase.COMPLETED -> 8
        DiagnosticOperationPhase.FAILED -> 9
        DiagnosticOperationPhase.UNRESOLVED -> 10
    }

internal class ProcessSummaryStateMachine(
    private val encoder: ProcessSummaryEncoder,
    private val platform: ProcessSummaryPlatform,
    private val minimumAttemptIntervalMillis: Long = DEFAULT_ATTEMPT_INTERVAL_MILLIS,
) {
    private var lastSuccessful: ProcessSummaryPayload? = null
    private var pending: ProcessSummaryPayload? = null
    private var lastAttemptMillis: Long? = null

    init {
        require(minimumAttemptIntervalMillis > 0L)
    }

    fun update(
        state: ProcessSummaryState,
        elapsedRealtimeMillis: Long,
    ): Either<ProcessSummaryFailure, ProcessSummaryUpdate> {
        require(elapsedRealtimeMillis >= 0L)
        val encoded = encoder.encode(state)
        if (encoded == lastSuccessful) {
            pending = null
            return ProcessSummaryUpdate.Duplicate.right()
        }
        pending = encoded
        return attemptPending(elapsedRealtimeMillis)
    }

    fun flush(elapsedRealtimeMillis: Long): Either<ProcessSummaryFailure, ProcessSummaryUpdate> {
        require(elapsedRealtimeMillis >= 0L)
        return attemptPending(elapsedRealtimeMillis)
    }

    private fun attemptPending(
        elapsedRealtimeMillis: Long,
    ): Either<ProcessSummaryFailure, ProcessSummaryUpdate> {
        val payload = pending ?: return ProcessSummaryUpdate.NoPending.right()
        val priorAttempt = lastAttemptMillis
        if (priorAttempt != null) {
            val elapsed = elapsedRealtimeMillis - priorAttempt
            if (elapsed < minimumAttemptIntervalMillis) {
                val remaining = if (elapsed < 0L) {
                    minimumAttemptIntervalMillis
                } else {
                    minimumAttemptIntervalMillis - elapsed
                }
                return ProcessSummaryUpdate.Throttled(remaining).right()
            }
        }

        lastAttemptMillis = elapsedRealtimeMillis
        return platform.setSummary(payload.copyBytes()).map {
            lastSuccessful = payload
            pending = null
            ProcessSummaryUpdate.Published(payload.size)
        }
    }

    companion object {
        const val DEFAULT_ATTEMPT_INTERVAL_MILLIS = PROCESS_SUMMARY_MINIMUM_ATTEMPT_INTERVAL_MILLIS
    }
}

sealed interface ProcessSummaryUpdate {
    data class Published(val payloadBytes: Int) : ProcessSummaryUpdate
    data class Throttled(val remainingMillis: Long) : ProcessSummaryUpdate
    data object Duplicate : ProcessSummaryUpdate
    data object NoPending : ProcessSummaryUpdate
}

const val PROCESS_SUMMARY_MINIMUM_ATTEMPT_INTERVAL_MILLIS = 10_000L
