package com.mudlej.mjgallery.library

import android.content.IntentSender
import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf

const val EDIT_COPY_ALBUM_PATH = "Pictures/MJ Gallery/"
internal const val EDIT_COPY_VOLUME = "external_primary"

enum class EditCommitMode { SAVE_COPY, REPLACE, CONVERT }

fun editReplaceMode(sourceMimeType: String, outputMimeType: String): EditCommitMode {
    val source = sourceMimeType.lowercase()
    val output = outputMimeType.lowercase()
    return if (source == output || (source == "video/mp4" && output == "video/3gpp")) EditCommitMode.REPLACE else EditCommitMode.CONVERT
}

enum class EditCommitPhase { ACCEPTED, WRITING, VERIFYING, DONE, FAILED, NEEDS_RESTORE }

enum class EditCommitFailure {
    SOURCE_CHANGED,
    SOURCE_UNAVAILABLE,
    NO_SPACE,
    WRITE_DENIED,
    PROVIDER_FAILED,
    VERIFY_FAILED,
    BUSY,
    INTERRUPTED,
    FOLDER_LOCKED,
}

enum class EditOrigin { LIBRARY, IMPORTED }

data class EditFrameOutput(val name: String, val capturedAtMillis: Long?)

data class EditCommitRequest(
    val source: EditSubject,
    val mode: EditCommitMode,
    val staged: File,
    val mimeType: String,
    val extension: String,
    val bytes: Long,
    val sha256: String,
    val metadata: EditMetadataPolicy,
    val frame: EditFrameOutput? = null,
) {
    constructor(source: MediaTile, mode: EditCommitMode, staged: File, mimeType: String, extension: String, bytes: Long, sha256: String,
        metadata: EditMetadataPolicy) : this(EditSubject.Library(source), mode, staged, mimeType, extension, bytes, sha256, metadata)

    val origin: EditOrigin get() = if (source is EditSubject.Imported) EditOrigin.IMPORTED else EditOrigin.LIBRARY

    val outputKind: MediaKind get() = if (frame != null) MediaKind.IMAGE else source.kind
}

data class EditCommit(
    val id: OperationId,
    val mode: EditCommitMode,
    val phase: EditCommitPhase,
    val source: MediaKey?,
    val sourceName: String,
    val result: MediaKey? = null,
    val failure: EditCommitFailure? = null,
    val originalKept: Boolean = true,
) {
    val origin: EditOrigin get() = if (source == null) EditOrigin.IMPORTED else EditOrigin.LIBRARY

    val terminal: Boolean get() = phase == EditCommitPhase.DONE || phase == EditCommitPhase.FAILED
}

interface EditCommitCoordinator {
    fun start(scope: CoroutineScope)

    suspend fun writeConsent(source: MediaKey): Either<EditCommitFailure, IntentSender>

    suspend fun replaceMode(source: MediaTile, outputMimeType: String): Either<EditCommitFailure, EditCommitMode>

    suspend fun commit(request: EditCommitRequest): Either<EditCommitFailure, OperationId>

    fun observe(id: OperationId): Flow<EditCommit?>

    fun interrupted(): Flow<List<EditCommit>>

    suspend fun restore(id: OperationId): Either<EditCommitFailure, Unit>

    suspend fun acknowledge(id: OperationId)

    fun working(): Flow<Boolean> = flowOf(false)
}
