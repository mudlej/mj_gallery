package com.mudlej.mjgallery.diagnostics

import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import kotlinx.coroutines.flow.StateFlow

interface DiagnosticSink {
    fun record(event: DiagnosticEvent)
}

interface DiagnosticStore {
    val summary: StateFlow<DiagnosticSummary>

    suspend fun clear(): Either<DiagnosticStoreFailure, Unit>

    fun prepareExport(): DiagnosticExportRequest

    suspend fun createExport(
        request: DiagnosticExportRequest,
    ): Either<DiagnosticExportFailure, DiagnosticExport>

    suspend fun discardExport(request: DiagnosticExportRequest): Either<DiagnosticExportFailure, Unit>
}

interface DiagnosticShareValidator {
    suspend fun validate(
        export: DiagnosticExport,
    ): Either<DiagnosticShareValidationFailure, DiagnosticShareRequest>
}

interface DiagnosticCapability : DiagnosticSink, DiagnosticStore {
    suspend fun refresh()
}

interface ProcessSummaryController {
    suspend fun updateProcessSummary(
        state: ProcessSummaryState,
    ): Either<ProcessSummaryFailure, ProcessSummaryUpdate>

    suspend fun refreshPendingProcessSummary(): Either<ProcessSummaryFailure, ProcessSummaryUpdate>
}

data class DiagnosticApplicationFacts(
    val applicationId: String,
    val versionName: String,
    val buildType: String,
    val mirrorToLogcat: Boolean,
    val collectBenchmarkCounts: Boolean,
) {
    init {
        require(applicationId.isNotBlank())
        require(versionName.isNotBlank())
        require(buildType.isNotBlank())
    }
}

const val DIAGNOSTIC_STORAGE_DIRECTORY = "diagnostics"
const val DIAGNOSTIC_METADATA_FILE = "metadata.bin"
const val DIAGNOSTIC_EXPORT_DIRECTORY = "diagnostic-exports"
const val DIAGNOSTIC_EXPORT_LIFETIME_MILLIS = 24L * 60L * 60L * 1000L
const val DIAGNOSTIC_EXPORT_CLOCK_TOLERANCE_MILLIS = 5L * 60L * 1000L

internal interface DiagnosticClock {
    fun wallTimeMillis(): Long

    fun elapsedRealtimeMillis(): Long
}

internal interface DiagnosticRandom {
    fun nextBytes(size: Int): ByteArray
}

interface DiagnosticIdGenerator {
    fun nextId(): DiagnosticId
}

internal class DiagnosticKeyMaterial private constructor(bytes: ByteArray) {
    private val bytes = bytes.copyOf()

    fun copyBytes(): ByteArray = bytes.copyOf()

    companion object {
        const val HMAC_SHA_256_KEY_BYTES = 32

        fun from(bytes: ByteArray): DiagnosticKeyMaterial {
            require(bytes.size == HMAC_SHA_256_KEY_BYTES) { "HMAC-SHA-256 key material must be 32 bytes" }
            return DiagnosticKeyMaterial(bytes)
        }
    }
}

internal interface DiagnosticKeyMaterialSource {
    fun newHmacSha256Key(): DiagnosticKeyMaterial
}

enum class ProcessSummaryFailureCode {
    PLATFORM_UNAVAILABLE,
    PAYLOAD_REJECTED,
}

data class ProcessSummaryFailure(
    val code: ProcessSummaryFailureCode,
    val diagnosticId: DiagnosticId,
)

internal fun interface ProcessSummaryPlatform {
    fun setSummary(payload: ByteArray): Either<ProcessSummaryFailure, Unit>
}

internal enum class ProcessExitReadFailureCode {
    PLATFORM_UNAVAILABLE,
    MALFORMED_PLATFORM_RECORD,
}

internal data class ProcessExitReadFailure(
    val code: ProcessExitReadFailureCode,
    val diagnosticId: DiagnosticId,
)

internal enum class ProcessImportance {
    FOREGROUND,
    FOREGROUND_SERVICE,
    VISIBLE,
    SERVICE,
    CACHED,
    GONE,
}

internal data class SanitizedStackFrame(
    val declaringType: DiagnosticFrameCode,
    val method: DiagnosticFrameCode,
    val lineNumber: Int?,
) {
    init {
        require(lineNumber == null || lineNumber >= 0)
    }
}

internal class ProcessSummaryPayload private constructor(bytes: ByteArray) {
    private val bytes = bytes.copyOf()

    val size: Int get() = bytes.size

    fun copyBytes(): ByteArray = bytes.copyOf()

    override fun equals(other: Any?): Boolean =
        other is ProcessSummaryPayload && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = bytes.contentHashCode()

    companion object {
        const val MAX_BYTES = 128

        fun from(bytes: ByteArray): ProcessSummaryPayload {
            require(bytes.size <= MAX_BYTES) { "A process summary cannot exceed 128 bytes" }
            return ProcessSummaryPayload(bytes)
        }
    }
}

internal data class SanitizedProcessExit(
    val fingerprint: ProcessExitFingerprint,
    val category: ProcessExitCategory,
    val timestampMillis: Long,
    val importance: ProcessImportance,
    val status: Int,
    val proportionalSetSizeKb: Long?,
    val residentSetSizeKb: Long?,
    val processSummary: ProcessSummaryPayload?,
    val recognizedFrames: List<SanitizedStackFrame>,
) {
    init {
        require(timestampMillis >= 0L)
        require(proportionalSetSizeKb == null || proportionalSetSizeKb >= 0L)
        require(residentSetSizeKb == null || residentSetSizeKb >= 0L)
        require(recognizedFrames.size <= MAX_RECOGNIZED_FRAMES)
    }

    companion object {
        const val MAX_RECOGNIZED_FRAMES = 16
    }
}

internal interface ProcessExitSource {
    suspend fun newestUnseen(
        limit: Int,
        seen: Set<ProcessExitFingerprint>,
    ): Either<ProcessExitReadFailure, List<SanitizedProcessExit>>
}
