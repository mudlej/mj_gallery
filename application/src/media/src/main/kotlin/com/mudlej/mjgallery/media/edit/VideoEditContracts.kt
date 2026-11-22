package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlin.math.ceil
import kotlin.math.max
import kotlinx.coroutines.flow.StateFlow

const val VIDEO_OUTPUT_MIME_TYPE = "video/mp4"
const val VIDEO_OUTPUT_EXTENSION = "mp4"
const val VIDEO_FULL_VOLUME = 100
const val VIDEO_MAX_VOLUME = 200

val EDITABLE_VIDEO_MIME_TYPES: Set<String> =
    setOf("video/mp4", "video/quicktime", "video/3gpp", "video/webm", "video/x-matroska")

data class VideoEdit(
    val trimStartMs: Long,
    val trimEndMs: Long,
    val muted: Boolean = false,
    val volume: Int = VIDEO_FULL_VOLUME,
) {
    init {
        require(trimStartMs >= 0 && trimEndMs > trimStartMs && volume in 0..VIDEO_MAX_VOLUME)
    }

    val lengthMs: Long get() = trimEndMs - trimStartMs

    fun isIdentity(durationMs: Long) =
        trimStartMs == 0L && trimEndMs == durationMs && !muted && volume == VIDEO_FULL_VOLUME
}

fun minimumTrimMs(frameDurationMs: Double): Long = max(100L, ceil(2 * frameDurationMs).toLong())

data class VideoSource(
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val frameDurationMs: Double,
    val hasAudio: Boolean,
    val sourceMimeType: String,
    val warnings: Set<EditWarning>,
) {
    val sameFormat: Boolean get() = sourceMimeType == VIDEO_OUTPUT_MIME_TYPE
}

data class VideoPlayback(val positionMs: Long = 0, val playing: Boolean = false, val ready: Boolean = false)

interface VideoEditSession : AutoCloseable {
    val source: VideoSource
    val playback: StateFlow<VideoPlayback>

    fun setRange(startMs: Long, endMs: Long)

    fun seekTo(positionMs: Long)

    fun play()

    fun pause()

    fun setAudio(muted: Boolean, volume: Int)

    suspend fun suspendForExport()

    fun resumeAfterExport()

    suspend fun thumbnails(count: Int, heightPx: Int): List<Bitmap>

    @Composable
    fun Frame(modifier: Modifier)
}

interface VideoEditEngine {
    fun supports(mimeType: String): Boolean

    suspend fun open(item: MediaTile): Either<EditError, VideoEditSession>

    suspend fun warnings(item: MediaTile, recipe: EditRecipe): Either<EditError, Set<EditWarning>>

    suspend fun export(item: MediaTile, recipe: EditRecipe, metadata: EditMetadataPolicy, onProgress: (Int?) -> Unit): Either<EditError, StagedEdit>

    suspend fun discard(staged: StagedEdit)
}
