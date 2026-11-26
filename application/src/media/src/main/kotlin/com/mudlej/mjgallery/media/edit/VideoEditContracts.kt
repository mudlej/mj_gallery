package com.mudlej.mjgallery.media.edit

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max

const val VIDEO_FULL_VOLUME = 100
const val VIDEO_MAX_VOLUME = 200

const val VIDEO_MAX_PARTS = 20

data class VideoRange(val startMs: Long, val endMs: Long) {
    init {
        require(startMs >= 0 && endMs > startMs)
    }

    val lengthMs: Long get() = endMs - startMs
}

@JvmInline
value class VideoSpeed(val hundredths: Int) {
    init {
        require(hundredths in STEPS)
    }

    val factor: Double get() = hundredths / 100.0

    fun outputUs(sourceUs: Long): Long = if (hundredths == 100) sourceUs else floor(sourceUs * 100.0 / hundredths).toLong()

    companion object {
        val STEPS = listOf(25, 50, 75, 100, 125, 150, 200, 300, 400)
        val NORMAL = VideoSpeed(100)
    }
}

data class VideoEdit(
    val parts: List<VideoRange>,
    val muted: Boolean = false,
    val volume: Int = VIDEO_FULL_VOLUME,
    val speed: VideoSpeed = VideoSpeed.NORMAL,
) {
    constructor(trimStartMs: Long, trimEndMs: Long, muted: Boolean = false, volume: Int = VIDEO_FULL_VOLUME) :
        this(listOf(VideoRange(trimStartMs, trimEndMs)), muted, volume)

    init {
        require(parts.size in 1..VIDEO_MAX_PARTS && parts.zipWithNext().all { (a, b) -> a.endMs <= b.startMs } &&
            volume in 0..VIDEO_MAX_VOLUME)
    }

    val trimStartMs: Long get() = parts.first().startMs
    val trimEndMs: Long get() = parts.last().endMs

    val lengthMs: Long get() = parts.sumOf { it.lengthMs }

    val kept: List<VideoRange> get() = keptRanges(parts)

    fun isIdentity(durationMs: Long) =
        kept.singleOrNull() == VideoRange(0, durationMs) && !muted && volume == VIDEO_FULL_VOLUME && speed == VideoSpeed.NORMAL
}

internal fun videoRecipeRefusal(recipe: EditRecipe): EditError? =
    if (recipe.parts.isNotEmpty()) EditError(EditFailure.UNSUPPORTED) else null

fun keptRanges(parts: List<VideoRange>): List<VideoRange> = buildList {
    for (part in parts) {
        val last = lastOrNull()
        if (last != null && last.endMs >= part.startMs) set(lastIndex, VideoRange(last.startMs, maxOf(last.endMs, part.endMs))) else add(part)
    }
}

fun minimumTrimMs(frameDurationMs: Double, speed: VideoSpeed = VideoSpeed.NORMAL): Long =
    max(ceil(100 * speed.factor).toLong(), ceil(2 * frameDurationMs).toLong())

data class VideoSource(
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val frameDurationMs: Double,
    val hasAudio: Boolean,
    val sourceMimeType: String,
    val warnings: Set<EditWarning>,
)

enum class VideoPictures { COPIED, JOINED, REENCODED }

data class VideoSavePlan(val warnings: Set<EditWarning>, val mimeType: String, val videoMimeType: String, val audioMimeType: String?,
    val frameRate: Int? = null)

fun videoFormatName(mimeType: String): String = when (mimeType.lowercase()) {
    "video/mp4" -> "MP4"
    "video/webm" -> "WebM"
    "video/3gpp" -> "3GP"
    "video/avc" -> "H.264"
    "video/hevc" -> "HEVC"
    "video/x-vnd.on2.vp8" -> "VP8"
    "video/x-vnd.on2.vp9" -> "VP9"
    "video/av01" -> "AV1"
    "video/mp4v-es" -> "MPEG-4"
    "audio/mp4a-latm" -> "AAC"
    "audio/opus" -> "Opus"
    "audio/vorbis" -> "Vorbis"
    "audio/3gpp" -> "AMR"
    "audio/amr-wb" -> "AMR-WB"
    else -> mimeType.substringAfter('/').uppercase()
}

interface VideoEditSession : TrimPreview, AutoCloseable {
    val source: VideoSource
    override val durationMs: Long get() = source.durationMs

    fun setParts(parts: List<VideoRange>)

    fun setRange(startMs: Long, endMs: Long) = setParts(listOf(VideoRange(startMs, endMs)))

    fun setAudio(muted: Boolean, volume: Int)

    fun setSpeed(speed: VideoSpeed) = Unit

    fun setTone(tone: ToneColor) = Unit

    suspend fun shownFrameUs(): Long? = null

    suspend fun suspendForExport()

    fun resumeAfterExport()

    @Composable
    fun Frame(modifier: Modifier)
}

interface VideoEditEngine {
    fun supports(mimeType: String): Boolean

    suspend fun check(subject: EditSubject): EditError?

    suspend fun open(subject: EditSubject): Either<EditError, VideoEditSession>

    suspend fun planSave(subject: EditSubject, recipe: EditRecipe): Either<EditError, VideoSavePlan>

    suspend fun export(subject: EditSubject, recipe: EditRecipe, metadata: EditMetadataPolicy, onProgress: (Int?) -> Unit): Either<EditError, StagedEdit>

    suspend fun check(item: MediaTile) = check(EditSubject.Library(item))
    suspend fun open(item: MediaTile) = open(EditSubject.Library(item))
    suspend fun planSave(item: MediaTile, recipe: EditRecipe) = planSave(EditSubject.Library(item), recipe)
    suspend fun export(item: MediaTile, recipe: EditRecipe, metadata: EditMetadataPolicy, onProgress: (Int?) -> Unit) =
        export(EditSubject.Library(item), recipe, metadata, onProgress)

    suspend fun exportFrame(subject: EditSubject, recipe: EditRecipe, frameUs: Long): Either<EditError, StagedFrame> =
        Either.Left(EditError(EditFailure.UNSUPPORTED))

    suspend fun discard(staged: StagedEdit)
}
