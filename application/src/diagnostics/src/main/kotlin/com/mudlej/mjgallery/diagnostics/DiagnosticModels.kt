package com.mudlej.mjgallery.diagnostics

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.diagnostics.OpaqueIdentifierFailure

private const val MAX_OPAQUE_ID_LENGTH = 64
private val OPAQUE_ID_PATTERN = Regex("[A-Za-z0-9_-]+")
private val STABLE_CODE_PATTERN = Regex("[A-Za-z0-9_.$-]+")

@JvmInline
internal value class ProcessExitFingerprint private constructor(val value: String) {
    companion object {
        fun create(value: String): Either<OpaqueIdentifierFailure, ProcessExitFingerprint> =
            validateOpaqueIdentifier(value).map(::ProcessExitFingerprint)
    }
}

@JvmInline
value class DiagnosticExportHandle private constructor(val value: String) {
    companion object {
        fun create(value: String): Either<OpaqueIdentifierFailure, DiagnosticExportHandle> =
            validateOpaqueIdentifier(value).map(::DiagnosticExportHandle)
    }
}

@JvmInline
internal value class DiagnosticBuildId private constructor(val value: String) {
    companion object {
        fun create(value: String): Either<OpaqueIdentifierFailure, DiagnosticBuildId> =
            validateStableCode(value, MAX_OPAQUE_ID_LENGTH).map(::DiagnosticBuildId)
    }
}

@JvmInline
internal value class DiagnosticFrameCode private constructor(val value: String) {
    companion object {
        const val MAX_LENGTH = 96

        fun create(value: String): Either<OpaqueIdentifierFailure, DiagnosticFrameCode> =
            validateStableCode(value, MAX_LENGTH).map(::DiagnosticFrameCode)
    }
}

@JvmInline
internal value class OpaqueMediaToken private constructor(val value: String) {
    companion object {
        const val ENCODED_128_BIT_LENGTH = 22

        fun create(value: String): Either<OpaqueIdentifierFailure, OpaqueMediaToken> = when {
            value.length != ENCODED_128_BIT_LENGTH -> OpaqueIdentifierFailure.TOO_LONG.left()
            !OPAQUE_ID_PATTERN.matches(value) -> OpaqueIdentifierFailure.INVALID_CHARACTER.left()
            else -> OpaqueMediaToken(value).right()
        }
    }
}

@JvmInline
internal value class DiagnosticTokenEpoch(val value: Long) {
    init {
        require(value >= 0L) { "A diagnostic token epoch cannot be negative" }
    }
}

internal data class MediaDiagnosticToken(
    val epoch: DiagnosticTokenEpoch,
    val token: OpaqueMediaToken,
)

enum class DiagnosticSeverity(val priority: Int) {
    INFO(0),
    WARNING(1),
    ERROR(2),
}

enum class DiagnosticCategory {
    EXTERNAL_FAILURE,
    OPERATION,
    RECOVERY,
    OWNER_LIFECYCLE,
    RESOURCE,
    PROCESS_EXIT,
}

enum class DiagnosticHealth {
    HEALTHY,
    DEGRADED,
    UNAVAILABLE,
}

enum class DiagnosticComponent {
    APPLICATION,
    PREFERENCES,
    MEDIA_STORE,
    DATABASE,
    FILE_STORAGE,
    NAVIGATION,
    IMAGE_DECODER,
    VIDEO_PLAYER,
    EDITOR,
    EXPORT,
    PROCESS,
}

enum class DiagnosticExternalFailureCode {
    PERMISSION_DENIED,
    PROVIDER_UNAVAILABLE,
    STORAGE_UNAVAILABLE,
    MALFORMED_EXTERNAL_DATA,
    ENCODING_FAILED,
    WRITE_FAILED,
    SYNC_FAILED,
    QUOTA_EXCEEDED,
    PLATFORM_UNAVAILABLE,
}

enum class DiagnosticOperationPhase {
    REQUESTED,
    ACCEPTED,
    PREFLIGHT,
    WAITING_FOR_CONSENT,
    APPLYING,
    VERIFYING,
    COMMITTING,
    COMPLETED,
    FAILED,
    UNRESOLVED,
}

enum class DiagnosticOperationTransition {
    STARTED,
    ADVANCED,
    COMPLETED,
    FAILED,
    UNRESOLVED,
}

enum class DiagnosticRecoveryTransition {
    STARTED,
    RECONCILED,
    BLOCKED,
}

enum class DiagnosticOwner {
    APPLICATION,
    LIBRARY_COORDINATOR,
    MUTATION_COORDINATOR,
    DIAGNOSTIC_RECORDER,
    VIEWER_SESSION,
}

enum class DiagnosticLifecycleState {
    CREATED,
    STARTED,
    STOPPED,
    RELEASED,
}

enum class DiagnosticResource {
    STORAGE,
    MEMORY,
    FILE_DESCRIPTOR,
    DECODER,
    PLAYER,
}

enum class DiagnosticResourceState {
    PRESSURE,
    EXHAUSTED,
    RECOVERED,
}

enum class ProcessExitCategory {
    CRASH,
    NATIVE_CRASH,
    ANR,
    LOW_MEMORY,
    RESOURCE_LIMIT,
    SIGNAL,
    PERMISSION_CHANGE,
    APP_UPDATE,
    USER_REQUESTED,
}

enum class DiagnosticExportIncludedCategory(
    val zipEntryName: String,
    val declaration: String,
) {
    MANIFEST("manifest.txt", "human-readable export manifest"),
    STRUCTURED_EVENTS("events.ndjson", "structured redacted diagnostic events"),
    SANITIZED_PROCESS_EXIT_EVIDENCE("process-exits.ndjson", "sanitized process-exit evidence"),
    UNRESOLVED_OPERATION_PHASES("unresolved.ndjson", "unresolved operation phases"),
    ALLOWLISTED_APP_BUILD_DEVICE_FACTS("facts.json", "allowlisted app, build, and device facts"),
    EXPORT_REVIEW_DECLARATION("review.txt", "included and excluded category declaration"),
}

enum class DiagnosticExportExcludedCategory(val declaration: String) {
    MEDIA_BYTES("media bytes"),
    THUMBNAILS_AND_PREVIEWS("thumbnails and previews"),
    FILENAMES("filenames"),
    FILE_PATHS("file paths"),
    CONTENT_URIS("content URIs"),
    CAPTIONS("captions"),
    SEARCH_TEXT("search text"),
    USER_ENTERED_TEXT("user-entered text"),
    MEDIA_METADATA_VALUES("media metadata values"),
    EXCEPTION_MESSAGES("exception messages"),
    CLIPBOARD_CONTENT("clipboard content"),
    SHARE_TARGETS("share targets"),
    RAW_SYSTEM_TRACES("raw system traces"),
    RAW_MEDIA_KEYS("raw MediaKey material"),
    RAW_HMAC_KEY_MATERIAL("raw HMAC key material"),
}

data object DiagnosticExportReview {
    val includedCategories: Set<DiagnosticExportIncludedCategory> =
        DiagnosticExportIncludedCategory.entries.toSet()
    val excludedCategories: Set<DiagnosticExportExcludedCategory> =
        DiagnosticExportExcludedCategory.entries.toSet()
}

data class DiagnosticSeverityCounts(
    val info: Long = 0,
    val warning: Long = 0,
    val error: Long = 0,
) {
    init {
        require(info >= 0 && warning >= 0 && error >= 0) { "Diagnostic counts cannot be negative" }
    }

    val total: Long get() = info + warning + error

    operator fun get(severity: DiagnosticSeverity): Long = when (severity) {
        DiagnosticSeverity.INFO -> info
        DiagnosticSeverity.WARNING -> warning
        DiagnosticSeverity.ERROR -> error
    }
}

data class DiagnosticRetentionPeriod(
    val oldestEpochMillis: Long?,
    val newestEpochMillis: Long?,
) {
    init {
        require(oldestEpochMillis == null || oldestEpochMillis >= 0L)
        require(newestEpochMillis == null || newestEpochMillis >= 0L)
        require(oldestEpochMillis == null || newestEpochMillis == null || oldestEpochMillis <= newestEpochMillis)
    }
}

data class DiagnosticSummary(
    val health: DiagnosticHealth,
    val retainedPeriod: DiagnosticRetentionPeriod,
    val retainedBytes: Long,
    val persisted: DiagnosticSeverityCounts,
    val dropped: DiagnosticSeverityCounts,
    val lastProcessExit: ProcessExitCategory?,
) {
    init {
        require(retainedBytes >= 0L) { "Retained diagnostic bytes cannot be negative" }
    }

    companion object {
        val EMPTY = DiagnosticSummary(
            health = DiagnosticHealth.HEALTHY,
            retainedPeriod = DiagnosticRetentionPeriod(null, null),
            retainedBytes = 0,
            persisted = DiagnosticSeverityCounts(),
            dropped = DiagnosticSeverityCounts(),
            lastProcessExit = null,
        )
    }
}

data class DiagnosticExport(
    val handle: DiagnosticExportHandle,
    val createdAtEpochMillis: Long,
    val expiresAtEpochMillis: Long,
    val byteCount: Long,
    val eventCount: Long,
    val review: DiagnosticExportReview,
) {
    init {
        require(createdAtEpochMillis >= 0L)
        require(expiresAtEpochMillis >= createdAtEpochMillis)
        require(byteCount in 0L..MAX_EXPORT_BYTES)
        require(eventCount >= 0L)
    }

    companion object {
        const val MAX_EXPORT_BYTES = 2L * 1024L * 1024L
    }
}

interface DiagnosticExportRequest

internal class PreparedDiagnosticExportRequest(
    val handle: DiagnosticExportHandle,
) : DiagnosticExportRequest {
    private val state = java.util.concurrent.atomic.AtomicReference(State.PREPARED)

    fun claimCreation(): Boolean = state.compareAndSet(State.PREPARED, State.CREATION_CLAIMED)

    fun retire() {
        state.set(State.RETIRED)
    }

    private enum class State { PREPARED, CREATION_CLAIMED, RETIRED }
}

enum class DiagnosticStoreFailureCode {
    STORAGE_UNAVAILABLE,
    WRITE_FAILED,
    SYNC_FAILED,
    METADATA_CORRUPT,
}

sealed interface DiagnosticStoreFailure {
    val diagnosticId: DiagnosticId
    val code: DiagnosticStoreFailureCode

    data class Storage(
        override val diagnosticId: DiagnosticId,
        override val code: DiagnosticStoreFailureCode,
    ) : DiagnosticStoreFailure
}

enum class DiagnosticExportFailureCode {
    STORAGE_UNAVAILABLE,
    ENCODING_FAILED,
    SIZE_LIMIT_EXCEEDED,
    WRITE_FAILED,
    SYNC_FAILED,
}

sealed interface DiagnosticExportFailure {
    val diagnosticId: DiagnosticId
    val code: DiagnosticExportFailureCode

    data class Storage(
        override val diagnosticId: DiagnosticId,
        override val code: DiagnosticExportFailureCode,
    ) : DiagnosticExportFailure
}

enum class DiagnosticShareValidationFailureCode {
    EXPORT_UNAVAILABLE,
    PROVIDER_UNAVAILABLE,
}

data class DiagnosticShareValidationFailure(
    val code: DiagnosticShareValidationFailureCode,
    val diagnosticId: DiagnosticId,
)

private fun validateOpaqueIdentifier(value: String): Either<OpaqueIdentifierFailure, String> = when {
    value.isEmpty() -> OpaqueIdentifierFailure.EMPTY.left()
    value.length > MAX_OPAQUE_ID_LENGTH -> OpaqueIdentifierFailure.TOO_LONG.left()
    !OPAQUE_ID_PATTERN.matches(value) -> OpaqueIdentifierFailure.INVALID_CHARACTER.left()
    else -> value.right()
}

private fun validateStableCode(
    value: String,
    maximumLength: Int,
): Either<OpaqueIdentifierFailure, String> = when {
    value.isEmpty() -> OpaqueIdentifierFailure.EMPTY.left()
    value.length > maximumLength -> OpaqueIdentifierFailure.TOO_LONG.left()
    !STABLE_CODE_PATTERN.matches(value) -> OpaqueIdentifierFailure.INVALID_CHARACTER.left()
    else -> value.right()
}
