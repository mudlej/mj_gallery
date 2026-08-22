package com.mudlej.mjgallery.domain.diagnostics

import arrow.core.Either
import kotlinx.coroutines.flow.StateFlow

interface DiagnosticSink {
    fun record(event: DiagnosticEvent)
}

interface DiagnosticStore {
    val summary: StateFlow<DiagnosticSummary>

    suspend fun clear(): Either<DiagnosticStoreFailure, Unit>

    suspend fun createExport(): Either<DiagnosticExportFailure, DiagnosticExport>

    suspend fun discardExport(export: DiagnosticExport): Either<DiagnosticExportFailure, Unit>
}

interface DiagnosticClock {
    fun wallTimeMillis(): Long

    fun elapsedRealtimeMillis(): Long
}

interface DiagnosticRandom {
    fun nextBytes(size: Int): ByteArray
}

interface DiagnosticIdGenerator {
    fun nextId(): DiagnosticId
}

class DiagnosticKeyMaterial private constructor(bytes: ByteArray) {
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

interface DiagnosticKeyMaterialSource {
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

fun interface ProcessSummaryPlatform {
    fun setSummary(payload: ByteArray): Either<ProcessSummaryFailure, Unit>
}

enum class ProcessExitReadFailureCode {
    PLATFORM_UNAVAILABLE,
    MALFORMED_PLATFORM_RECORD,
}

data class ProcessExitReadFailure(
    val code: ProcessExitReadFailureCode,
    val diagnosticId: DiagnosticId,
)

enum class ProcessImportance {
    FOREGROUND,
    FOREGROUND_SERVICE,
    VISIBLE,
    SERVICE,
    CACHED,
    GONE,
}

data class SanitizedStackFrame(
    val declaringType: DiagnosticFrameCode,
    val method: DiagnosticFrameCode,
    val lineNumber: Int?,
) {
    init {
        require(lineNumber == null || lineNumber >= 0)
    }
}

class ProcessSummaryPayload private constructor(bytes: ByteArray) {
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

data class SanitizedProcessExit(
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

interface ProcessExitSource {
    suspend fun newestUnseen(
        limit: Int,
        seen: Set<ProcessExitFingerprint>,
    ): Either<ProcessExitReadFailure, List<SanitizedProcessExit>>
}
