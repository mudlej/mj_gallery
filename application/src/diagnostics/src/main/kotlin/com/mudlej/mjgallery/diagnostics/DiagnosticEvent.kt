package com.mudlej.mjgallery.diagnostics

import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaKey

enum class DiagnosticEventCode {
    EXTERNAL_FAILURE,
    OPERATION_TRANSITION,
    RECOVERY_TRANSITION,
    OWNER_LIFECYCLE,
    RESOURCE_STATE,
    PROCESS_EXIT,
}

sealed interface DiagnosticEvent {
    val code: DiagnosticEventCode
    val category: DiagnosticCategory
    val severity: DiagnosticSeverity
    val operationId: OperationId?
    val diagnosticId: DiagnosticId?
    val mediaKey: MediaKey?

    data class ExternalFailure(
        val component: DiagnosticComponent,
        val failureCode: DiagnosticExternalFailureCode,
        override val severity: DiagnosticSeverity,
        override val diagnosticId: DiagnosticId,
        override val operationId: OperationId? = null,
        override val mediaKey: MediaKey? = null,
    ) : DiagnosticEvent {
        init {
            require(severity != DiagnosticSeverity.INFO) { "An external failure must be warning or error" }
        }

        override val code = DiagnosticEventCode.EXTERNAL_FAILURE
        override val category = DiagnosticCategory.EXTERNAL_FAILURE
    }

    data class OperationTransition(
        override val operationId: OperationId,
        val phase: DiagnosticOperationPhase,
        val transition: DiagnosticOperationTransition,
        override val mediaKey: MediaKey? = null,
        override val diagnosticId: DiagnosticId? = null,
    ) : DiagnosticEvent {
        override val code = DiagnosticEventCode.OPERATION_TRANSITION
        override val category = DiagnosticCategory.OPERATION
        override val severity = when (transition) {
            DiagnosticOperationTransition.STARTED,
            DiagnosticOperationTransition.ADVANCED,
            DiagnosticOperationTransition.COMPLETED,
            -> DiagnosticSeverity.INFO
            DiagnosticOperationTransition.UNRESOLVED -> DiagnosticSeverity.WARNING
            DiagnosticOperationTransition.FAILED -> DiagnosticSeverity.ERROR
        }
    }

    data class RecoveryTransition(
        val transition: DiagnosticRecoveryTransition,
        val phase: DiagnosticOperationPhase,
        override val operationId: OperationId? = null,
        override val diagnosticId: DiagnosticId? = null,
    ) : DiagnosticEvent {
        override val code = DiagnosticEventCode.RECOVERY_TRANSITION
        override val category = DiagnosticCategory.RECOVERY
        override val severity = when (transition) {
            DiagnosticRecoveryTransition.STARTED,
            DiagnosticRecoveryTransition.RECONCILED,
            -> DiagnosticSeverity.INFO
            DiagnosticRecoveryTransition.BLOCKED -> DiagnosticSeverity.WARNING
        }
        override val mediaKey: MediaKey? = null
    }

    data class OwnerLifecycle(
        val owner: DiagnosticOwner,
        val state: DiagnosticLifecycleState,
    ) : DiagnosticEvent {
        override val code = DiagnosticEventCode.OWNER_LIFECYCLE
        override val category = DiagnosticCategory.OWNER_LIFECYCLE
        override val severity = DiagnosticSeverity.INFO
        override val operationId: OperationId? = null
        override val diagnosticId: DiagnosticId? = null
        override val mediaKey: MediaKey? = null
    }

    data class ResourceState(
        val resource: DiagnosticResource,
        val state: DiagnosticResourceState,
        override val diagnosticId: DiagnosticId? = null,
    ) : DiagnosticEvent {
        override val code = DiagnosticEventCode.RESOURCE_STATE
        override val category = DiagnosticCategory.RESOURCE
        override val severity = when (state) {
            DiagnosticResourceState.RECOVERED -> DiagnosticSeverity.INFO
            DiagnosticResourceState.PRESSURE -> DiagnosticSeverity.WARNING
            DiagnosticResourceState.EXHAUSTED -> DiagnosticSeverity.ERROR
        }
        override val operationId: OperationId? = null
        override val mediaKey: MediaKey? = null
    }

}

internal data class ProcessExitDiagnosticEvent(
    val exit: SanitizedProcessExit,
) : DiagnosticEvent {
    override val code = DiagnosticEventCode.PROCESS_EXIT
    override val category = DiagnosticCategory.PROCESS_EXIT
    override val severity = when (exit.category) {
        ProcessExitCategory.LOW_MEMORY,
        ProcessExitCategory.RESOURCE_LIMIT,
        ProcessExitCategory.PERMISSION_CHANGE,
        ProcessExitCategory.APP_UPDATE,
        ProcessExitCategory.USER_REQUESTED,
        -> DiagnosticSeverity.WARNING
        ProcessExitCategory.CRASH,
        ProcessExitCategory.NATIVE_CRASH,
        ProcessExitCategory.ANR,
        ProcessExitCategory.SIGNAL,
        -> DiagnosticSeverity.ERROR
    }
    override val operationId: OperationId? = null
    override val diagnosticId: DiagnosticId? = null
    override val mediaKey: MediaKey? = null
}

internal sealed interface SanitizedDiagnosticEvent {
    val code: DiagnosticEventCode
    val category: DiagnosticCategory
    val severity: DiagnosticSeverity
    val operationId: OperationId?
    val diagnosticId: DiagnosticId?
    val mediaToken: MediaDiagnosticToken?

    data class ExternalFailure(
        val component: DiagnosticComponent,
        val failureCode: DiagnosticExternalFailureCode,
        override val severity: DiagnosticSeverity,
        override val diagnosticId: DiagnosticId,
        override val operationId: OperationId?,
        override val mediaToken: MediaDiagnosticToken?,
    ) : SanitizedDiagnosticEvent {
        init {
            require(severity != DiagnosticSeverity.INFO)
        }
        override val code = DiagnosticEventCode.EXTERNAL_FAILURE
        override val category = DiagnosticCategory.EXTERNAL_FAILURE
    }

    data class OperationTransition(
        override val operationId: OperationId,
        val phase: DiagnosticOperationPhase,
        val transition: DiagnosticOperationTransition,
        override val mediaToken: MediaDiagnosticToken?,
        override val diagnosticId: DiagnosticId?,
        override val severity: DiagnosticSeverity,
    ) : SanitizedDiagnosticEvent {
        override val code = DiagnosticEventCode.OPERATION_TRANSITION
        override val category = DiagnosticCategory.OPERATION
    }

    data class RecoveryTransition(
        val transition: DiagnosticRecoveryTransition,
        val phase: DiagnosticOperationPhase,
        override val operationId: OperationId?,
        override val diagnosticId: DiagnosticId?,
        override val severity: DiagnosticSeverity,
    ) : SanitizedDiagnosticEvent {
        override val code = DiagnosticEventCode.RECOVERY_TRANSITION
        override val category = DiagnosticCategory.RECOVERY
        override val mediaToken: MediaDiagnosticToken? = null
    }

    data class OwnerLifecycle(
        val owner: DiagnosticOwner,
        val state: DiagnosticLifecycleState,
    ) : SanitizedDiagnosticEvent {
        override val code = DiagnosticEventCode.OWNER_LIFECYCLE
        override val category = DiagnosticCategory.OWNER_LIFECYCLE
        override val severity = DiagnosticSeverity.INFO
        override val operationId: OperationId? = null
        override val diagnosticId: DiagnosticId? = null
        override val mediaToken: MediaDiagnosticToken? = null
    }

    data class ResourceState(
        val resource: DiagnosticResource,
        val state: DiagnosticResourceState,
        override val diagnosticId: DiagnosticId?,
        override val severity: DiagnosticSeverity,
    ) : SanitizedDiagnosticEvent {
        override val code = DiagnosticEventCode.RESOURCE_STATE
        override val category = DiagnosticCategory.RESOURCE
        override val operationId: OperationId? = null
        override val mediaToken: MediaDiagnosticToken? = null
    }

    data class ProcessExit(val exit: SanitizedProcessExit) : SanitizedDiagnosticEvent {
        override val code = DiagnosticEventCode.PROCESS_EXIT
        override val category = DiagnosticCategory.PROCESS_EXIT
        override val severity = when (exit.category) {
            ProcessExitCategory.LOW_MEMORY,
            ProcessExitCategory.RESOURCE_LIMIT,
            ProcessExitCategory.PERMISSION_CHANGE,
            ProcessExitCategory.APP_UPDATE,
            ProcessExitCategory.USER_REQUESTED,
            -> DiagnosticSeverity.WARNING
            ProcessExitCategory.CRASH,
            ProcessExitCategory.NATIVE_CRASH,
            ProcessExitCategory.ANR,
            ProcessExitCategory.SIGNAL,
            -> DiagnosticSeverity.ERROR
        }
        override val operationId: OperationId? = null
        override val diagnosticId: DiagnosticId? = null
        override val mediaToken: MediaDiagnosticToken? = null
    }
}

internal fun interface MediaKeyTokenizer {
    fun tokenize(mediaKey: MediaKey): MediaDiagnosticToken
}

internal fun DiagnosticEvent.sanitize(tokenizer: MediaKeyTokenizer): SanitizedDiagnosticEvent {
    val token = mediaKey?.let(tokenizer::tokenize)
    return when (this) {
        is DiagnosticEvent.ExternalFailure -> SanitizedDiagnosticEvent.ExternalFailure(
            component = component,
            failureCode = failureCode,
            severity = severity,
            diagnosticId = diagnosticId,
            operationId = operationId,
            mediaToken = token,
        )
        is DiagnosticEvent.OperationTransition -> SanitizedDiagnosticEvent.OperationTransition(
            operationId = operationId,
            phase = phase,
            transition = transition,
            mediaToken = token,
            diagnosticId = diagnosticId,
            severity = severity,
        )
        is DiagnosticEvent.RecoveryTransition -> SanitizedDiagnosticEvent.RecoveryTransition(
            transition = transition,
            phase = phase,
            operationId = operationId,
            diagnosticId = diagnosticId,
            severity = severity,
        )
        is DiagnosticEvent.OwnerLifecycle -> SanitizedDiagnosticEvent.OwnerLifecycle(owner, state)
        is DiagnosticEvent.ResourceState -> SanitizedDiagnosticEvent.ResourceState(
            resource = resource,
            state = state,
            diagnosticId = diagnosticId,
            severity = severity,
        )
        is ProcessExitDiagnosticEvent -> SanitizedDiagnosticEvent.ProcessExit(exit)
    }
}

internal data class StoredDiagnosticRecord(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val buildId: DiagnosticBuildId,
    val wallTimeMillis: Long,
    val elapsedRealtimeMillis: Long,
    val event: SanitizedDiagnosticEvent,
) {
    init {
        require(schemaVersion == CURRENT_SCHEMA_VERSION)
        require(wallTimeMillis >= 0L)
        require(elapsedRealtimeMillis >= 0L)
    }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}
