package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlinx.coroutines.flow.StateFlow

const val GIF_MIME_TYPE = "image/gif"
const val WEBP_MIME_TYPE = "image/webp"

enum class AnimatedFailure { UNREADABLE, MALFORMED, UNSUPPORTED, TOO_LARGE, NOT_ANIMATED, NO_MEMORY }

data class AnimatedSource(val width: Int, val height: Int, val frameCount: Int, val durationMs: Long, val mimeType: String)

class AnimatedFrame(val bitmap: Bitmap, val index: Int)

interface AnimatedEditSession : TrimPreview, AutoCloseable {
    val source: AnimatedSource
    val frames: ListedFrames
    override val durationMs: Long get() = frames.durationMs

    val frame: StateFlow<AnimatedFrame?>

    fun setRange(startMs: Long, endMs: Long)
}

interface AnimatedEditEngine {
    fun supports(mimeType: String): Boolean

    suspend fun opens(subject: EditSubject): Boolean = subject.kind == com.mudlej.mjgallery.domain.media.MediaKind.IMAGE &&
        supports(subject.mimeType)

    suspend fun probe(subject: EditSubject): Either<AnimatedFailure, AnimatedSource>

    suspend fun open(subject: EditSubject): Either<AnimatedFailure, AnimatedEditSession>

    suspend fun warnings(subject: EditSubject, kept: IntRange): Either<EditError, Set<EditWarning>>

    suspend fun export(subject: EditSubject, kept: IntRange, metadata: EditMetadataPolicy): Either<EditError, StagedEdit>

    suspend fun probe(item: MediaTile) = probe(EditSubject.Library(item))
    suspend fun open(item: MediaTile) = open(EditSubject.Library(item))
    suspend fun warnings(item: MediaTile, kept: IntRange) = warnings(EditSubject.Library(item), kept)
    suspend fun export(item: MediaTile, kept: IntRange, metadata: EditMetadataPolicy) = export(EditSubject.Library(item), kept, metadata)

    suspend fun discard(staged: StagedEdit)
}
