package com.mudlej.mjgallery.diagnostics

import com.mudlej.mjgallery.domain.diagnostics.DiagnosticSeverity
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticEventCode
import com.mudlej.mjgallery.domain.diagnostics.SanitizedDiagnosticEvent
import com.mudlej.mjgallery.domain.diagnostics.StoredDiagnosticRecord
import java.util.Locale

internal object StoredDiagnosticEncoder {
    fun encode(record: StoredDiagnosticRecord, sessionId: SafeIdentifier): EncodedDiagnosticRecord {
        val event = record.event
        if (event is SanitizedDiagnosticEvent.ProcessExit) {
            return EncodedDiagnosticRecord.processExit(
                event.exit,
                SafeIdentifier.checked(record.buildId.value),
                sessionId,
                record.elapsedRealtimeMillis,
            )
        }

        val fields = ArrayList<String>(24)
        fields += "\"schema\":${record.schemaVersion}"
        fields += "\"code\":\"${event.code.encoded().wire}\""
        fields += "\"severity\":\"${event.severity.name.lowercase(Locale.ROOT)}\""
        fields += "\"category\":\"${event.category.name.lowercase(Locale.ROOT)}\""
        fields += "\"build\":\"${record.buildId.value}\""
        fields += "\"session\":\"${sessionId.value}\""
        fields += "\"wall_ms\":${record.wallTimeMillis}"
        fields += "\"mono_ms\":${record.elapsedRealtimeMillis}"
        event.operationId?.let { fields += "\"operation_id\":\"${it.value}\"" }
        event.diagnosticId?.let { fields += "\"diagnostic_id\":\"${it.value}\"" }
        event.mediaToken?.let { token ->
            fields += "\"media_token_epoch\":${token.epoch.value}"
            fields += "\"media_token\":\"${token.token.value}\""
        }
        when (event) {
            is SanitizedDiagnosticEvent.ExternalFailure -> {
                fields += "\"component\":\"${event.component.name.lowercase(Locale.ROOT)}\""
                fields += "\"failure_code\":\"${event.failureCode.name.lowercase(Locale.ROOT)}\""
            }
            is SanitizedDiagnosticEvent.OperationTransition -> {
                fields += "\"phase\":\"${event.phase.name.lowercase(Locale.ROOT)}\""
                fields += "\"transition\":\"${event.transition.name.lowercase(Locale.ROOT)}\""
            }
            is SanitizedDiagnosticEvent.RecoveryTransition -> {
                fields += "\"phase\":\"${event.phase.name.lowercase(Locale.ROOT)}\""
                fields += "\"transition\":\"${event.transition.name.lowercase(Locale.ROOT)}\""
            }
            is SanitizedDiagnosticEvent.OwnerLifecycle -> {
                fields += "\"owner\":\"${event.owner.name.lowercase(Locale.ROOT)}\""
                fields += "\"state\":\"${event.state.name.lowercase(Locale.ROOT)}\""
            }
            is SanitizedDiagnosticEvent.ResourceState -> {
                fields += "\"resource\":\"${event.resource.name.lowercase(Locale.ROOT)}\""
                fields += "\"state\":\"${event.state.name.lowercase(Locale.ROOT)}\""
            }
            is SanitizedDiagnosticEvent.ProcessExit -> error("Handled above")
        }
        return EncodedDiagnosticRecord.fromAllowlistedJson(
            severity = event.severity.encoded(),
            wallTimeMillis = record.wallTimeMillis,
            monotonicTimeMillis = record.elapsedRealtimeMillis,
            ndjson = fields.joinToString(separator = ",", prefix = "{", postfix = "}"),
        )
    }
    private fun DiagnosticEventCode.encoded(): EncodedEventCode = when (this) {
        DiagnosticEventCode.EXTERNAL_FAILURE -> EncodedEventCode.EXTERNAL_FAILURE
        DiagnosticEventCode.OPERATION_TRANSITION -> EncodedEventCode.OPERATION_TRANSITION
        DiagnosticEventCode.RECOVERY_TRANSITION -> EncodedEventCode.RECOVERY_TRANSITION
        DiagnosticEventCode.OWNER_LIFECYCLE -> EncodedEventCode.OWNER_LIFECYCLE
        DiagnosticEventCode.RESOURCE_STATE -> EncodedEventCode.RESOURCE_PRESSURE
        DiagnosticEventCode.PROCESS_EXIT -> EncodedEventCode.PROCESS_EXIT
    }


    private fun DiagnosticSeverity.encoded(): EncodedSeverity = when (this) {
        DiagnosticSeverity.INFO -> EncodedSeverity.INFO
        DiagnosticSeverity.WARNING -> EncodedSeverity.WARNING
        DiagnosticSeverity.ERROR -> EncodedSeverity.ERROR
    }
}
