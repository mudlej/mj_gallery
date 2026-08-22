package com.mudlej.mjgallery.diagnostics
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitCategory
import com.mudlej.mjgallery.domain.diagnostics.SanitizedProcessExit
import java.util.Base64
import java.util.Locale

@ConsistentCopyVisibility
data class EncodedDiagnosticRecord private constructor(
    val severity: EncodedSeverity,
    val wallTimeMillis: Long,
    val monotonicTimeMillis: Long,
    val ndjson: String,
) {
    val byteCount: Int = ndjson.toByteArray(Charsets.UTF_8).size + 1

    init {
        require(byteCount <= MAX_RECORD_BYTES)
        require('\n' !in ndjson && '\r' !in ndjson)
    }

    companion object {
        const val SCHEMA_VERSION = 1
        const val MAX_RECORD_BYTES = 8 * 1024

        internal fun fromAllowlistedJson(
            severity: EncodedSeverity,
            wallTimeMillis: Long,
            monotonicTimeMillis: Long,
            ndjson: String,
        ): EncodedDiagnosticRecord = EncodedDiagnosticRecord(
            severity,
            wallTimeMillis.coerceAtLeast(0),
            monotonicTimeMillis.coerceAtLeast(0),
            ndjson,
        )

        fun event(
            severity: EncodedSeverity,
            code: EncodedEventCode,
            component: EncodedComponent,
            phase: EncodedPhase,
            buildId: SafeIdentifier,
            sessionId: SafeIdentifier,
            wallTimeMillis: Long,
            monotonicTimeMillis: Long,
            diagnosticId: SafeIdentifier? = null,
            operationId: SafeIdentifier? = null,
            mediaToken: SafeIdentifier? = null,
            count: Long? = null,
            flag: Boolean? = null,
            exitCategory: EncodedExitCategory? = null,
        ): EncodedDiagnosticRecord {
            val fields = ArrayList<String>(16)
            fields += "\"schema\":$SCHEMA_VERSION"
            fields += "\"code\":\"${code.wire}\""
            fields += "\"severity\":\"${severity.wire}\""
            fields += "\"component\":\"${component.wire}\""
            fields += "\"phase\":\"${phase.wire}\""
            fields += "\"build\":\"${buildId.value}\""
            fields += "\"session\":\"${sessionId.value}\""
            fields += "\"wall_ms\":$wallTimeMillis"
            fields += "\"mono_ms\":$monotonicTimeMillis"
            diagnosticId?.let { fields += "\"diagnostic_id\":\"${it.value}\"" }
            operationId?.let { fields += "\"operation_id\":\"${it.value}\"" }
            mediaToken?.let { fields += "\"media_token\":\"${it.value}\"" }
            count?.let { fields += "\"count\":${it.coerceAtLeast(0)}" }
            flag?.let { fields += "\"flag\":$it" }
            exitCategory?.let { fields += "\"exit_category\":\"${it.wire}\"" }
            return EncodedDiagnosticRecord(
                severity = severity,
                wallTimeMillis = wallTimeMillis,
                monotonicTimeMillis = monotonicTimeMillis,
                ndjson = fields.joinToString(separator = ",", prefix = "{", postfix = "}"),
            )
        }

        fun processExit(
            exit: SanitizedProcessExit,
            buildId: SafeIdentifier,
            sessionId: SafeIdentifier,
            monotonicTimeMillis: Long,
        ): EncodedDiagnosticRecord {
            require(isCanonicalExitFingerprint(exit.fingerprint.value))
            val severity = exit.category.encodedSeverity()
            val fields = ArrayList<String>(24)
            fields += "\"schema\":$SCHEMA_VERSION"
            fields += "\"code\":\"${EncodedEventCode.PROCESS_EXIT.wire}\""
            fields += "\"severity\":\"${severity.wire}\""
            fields += "\"component\":\"${EncodedComponent.APPLICATION.wire}\""
            fields += "\"phase\":\"${EncodedPhase.STOPPED.wire}\""
            fields += "\"build\":\"${buildId.value}\""
            fields += "\"session\":\"${sessionId.value}\""
            fields += "\"wall_ms\":${exit.timestampMillis}"
            fields += "\"mono_ms\":${monotonicTimeMillis.coerceAtLeast(0)}"
            fields += "\"exit_category\":\"${exit.category.name.lowercase(Locale.ROOT)}\""
            fields += "\"exit_fingerprint\":\"${exit.fingerprint.value}\""
            fields += "\"status\":${exit.status.coerceIn(-65535, 65535)}"
            fields += "\"importance\":\"${exit.importance.name.lowercase(Locale.ROOT)}\""
            exit.proportionalSetSizeKb?.let { fields += "\"pss_kb\":${it.coerceAtMost(MAX_EXIT_MEMORY_KB)}" }
            exit.residentSetSizeKb?.let { fields += "\"rss_kb\":${it.coerceAtMost(MAX_EXIT_MEMORY_KB)}" }
            exit.processSummary?.let { summary ->
                fields += "\"process_summary\":\"${
                    Base64.getUrlEncoder().withoutPadding().encodeToString(summary.copyBytes())
                }\""
            }
            if (exit.recognizedFrames.isNotEmpty()) {
                fields += exit.recognizedFrames.joinToString(
                    prefix = "\"anr_frames\":[\"",
                    postfix = "\"]",
                    separator = "\",\"",
                ) { frame ->
                    "${frame.declaringType.value}.${frame.method.value}:${frame.lineNumber ?: 0}"
                }
            }
            return EncodedDiagnosticRecord(
                severity = severity,
                wallTimeMillis = exit.timestampMillis,
                monotonicTimeMillis = monotonicTimeMillis.coerceAtLeast(0),
                ndjson = fields.joinToString(separator = ",", prefix = "{", postfix = "}"),
            )
        }

        private fun ProcessExitCategory.encodedSeverity(): EncodedSeverity = when (this) {
            ProcessExitCategory.CRASH,
            ProcessExitCategory.NATIVE_CRASH,
            ProcessExitCategory.ANR,
            ProcessExitCategory.SIGNAL,
            -> EncodedSeverity.ERROR
            else -> EncodedSeverity.WARNING
        }

        private fun isCanonicalExitFingerprint(value: String): Boolean = try {
            val bytes = Base64.getUrlDecoder().decode(value)
            bytes.size == DiagnosticMetadata.EXIT_FINGERPRINT_BYTES &&
                Base64.getUrlEncoder().withoutPadding().encodeToString(bytes) == value
        } catch (_: IllegalArgumentException) {
            false
        }

        private const val MAX_EXIT_MEMORY_KB = 1024L * 1024L * 1024L
    }
}

enum class EncodedSeverity(val wire: String) { INFO("info"), WARNING("warning"), ERROR("error") }
enum class EncodedEventCode(val wire: String) {
    EXTERNAL_FAILURE("external_failure"),
    OPERATION_TRANSITION("operation_transition"),
    RECOVERY_TRANSITION("recovery_transition"),
    OWNER_LIFECYCLE("owner_lifecycle"),
    RESOURCE_PRESSURE("resource_pressure"),
    RECORDS_DROPPED("records_dropped"),
    PROCESS_EXIT("process_exit"),
    PROCESS_SUMMARY_FAILURE("process_summary_failure"),
}
enum class EncodedComponent(val wire: String) {
    APPLICATION("application"), LIBRARY("library"), MEDIA("media"), EDITOR("editor"), DIAGNOSTICS("diagnostics")
}
enum class EncodedPhase(val wire: String) {
    STARTED("started"), COMPLETED("completed"), FAILED("failed"), UNRESOLVED("unresolved"), RECOVERING("recovering"), STOPPED("stopped")
}
enum class EncodedExitCategory(val wire: String) {
    CRASH("crash"), NATIVE_CRASH("native_crash"), ANR("anr"), LOW_MEMORY("low_memory"), RESOURCE("resource"), SIGNAL("signal"), PERMISSION_CHANGE("permission_change"), UPDATE("update"), USER_REQUESTED("user_requested"), OTHER("other")
}

@JvmInline
value class SafeIdentifier private constructor(val value: String) {
    companion object {
        private val allowed = Regex("[A-Za-z0-9_-]{1,96}")
        private val safeSystemFact = Regex("[A-Za-z0-9 _-]{1,96}")

        fun checked(value: String): SafeIdentifier {
            require(allowed.matches(value))
            return SafeIdentifier(value)
        }

        fun sanitizedSystemFact(value: String): SafeIdentifier {
            if (!safeSystemFact.matches(value)) return SafeIdentifier("unknown")
            return checked(value.replace(' ', '_').lowercase(Locale.ROOT))
        }
    }
}
