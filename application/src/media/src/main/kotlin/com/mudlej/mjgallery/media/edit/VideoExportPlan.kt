package com.mudlej.mjgallery.media.edit

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

internal data class VideoFacts(
    val containerMimeType: String,
    val videoMimeType: String,
    val audioMimeType: String?,
    val width: Int,
    val height: Int,
    val codedWidth: Int,
    val codedHeight: Int,
    val rotation: Int,
    val durationMs: Long,
    val videoDurationUs: Long,
    val frameRate: Double,
    val videoBitrate: Long,
    val hdr: Boolean,
    val hdrEncoderAvailable: Boolean,
    val videoEncoderAvailable: Boolean,
    val audioEncoderAvailable: Boolean,
    val videoMuxable: Boolean = true,
    val audioMuxable: Boolean = true,
    val locationReadable: Boolean = true,
    val sizeBytes: Long = 0,
    val extraTracks: Boolean = false,
) {
    val effectiveFrameRate: Double get() = frameRate.takeIf { it > 0.0 && it.isFinite() } ?: DEFAULT_FRAME_RATE
    val frameDurationMs: Double get() = 1000.0 / effectiveFrameRate

    companion object {
        const val DEFAULT_FRAME_RATE = 30.0
    }
}

internal enum class VideoAudioMode { REMOVED, KEPT, TRANSCODED }

internal enum class VideoHdrMode { KEEP, TONE_MAP_TO_SDR }

internal sealed interface VideoEffectStep {
    data class Crop(val left: Float, val right: Float, val bottom: Float, val top: Float) : VideoEffectStep

    object Mirror : VideoEffectStep {
        override fun toString() = "Mirror"
    }

    data class Rotate(val counterClockwiseDegrees: Int) : VideoEffectStep

    data class Size(val width: Int, val height: Int) : VideoEffectStep
}

internal data class VideoExportPlan(
    val transcodeVideo: Boolean,
    val audio: VideoAudioMode,
    val gain: Float?,
    val effects: List<VideoEffectStep>,
    val width: Int,
    val height: Int,
    val hdr: VideoHdrMode,
    val videoBitrate: Int?,
    val videoMimeType: String,
    val audioMimeType: String?,
    val clipStartUs: Long,
    val clipEndUs: Long?,
    val expectedVideoDurationUs: Long,
    val durationToleranceUs: Long,
    val warnings: Set<EditWarning>,
    val stagingBytes: Long,
    val isIdentity: Boolean,
    val rangeUs: Long = 0,
)

internal object VideoExportPlanner {
    const val MP4 = "video/mp4"
    const val H264 = "video/avc"
    const val AAC = "audio/mp4a-latm"
    const val STAGING_MARGIN = 16L shl 20
    const val AUDIO_ALLOWANCE_BPS = 192_000L
    const val BITS_PER_PIXEL = 0.14

    fun sourceWarnings(facts: VideoFacts): Set<EditWarning> = buildSet {
        if (facts.containerMimeType != MP4 || !facts.videoMuxable || (facts.audioMimeType != null && !facts.audioMuxable)) {
            add(EditWarning.FORMAT_CONVERSION)
        }
        if (!facts.locationReadable) add(EditWarning.LOCATION_NOT_READABLE)
        if (facts.extraTracks) add(EditWarning.EXTRA_METADATA_NOT_KEPT)
    }

    fun plan(facts: VideoFacts, recipe: EditRecipe): Either<EditError, VideoExportPlan> {
        if (!recipe.tone.isIdentity) return EditError(EditFailure.UNSUPPORTED).left()
        val edit = recipe.video ?: VideoEdit(0, facts.durationMs)
        if (edit.trimEndMs > facts.durationMs) return EditError(EditFailure.SOURCE_CHANGED).left()
        if (edit.lengthMs < minimumTrimMs(facts.frameDurationMs)) return EditError(EditFailure.UNSUPPORTED).left()
        val crop = recipe.crop
        if (crop.left < 0 || crop.top < 0 || crop.right > facts.width || crop.bottom > facts.height || crop.width <= 0 ||
            crop.height <= 0) {
            return EditError(EditFailure.SOURCE_CHANGED).left()
        }
        val cropped = !crop.isFull(facts.width, facts.height)
        if (cropped && (crop.width % 2 != 0 || crop.height % 2 != 0)) return EditError(EditFailure.UNSUPPORTED).left()

        val orientation = recipe.orientation
        val transcode = cropped || orientation.mirrored || edit.trimStartMs > 0 || !facts.videoMuxable
        val audio = when {
            facts.audioMimeType == null || edit.muted -> VideoAudioMode.REMOVED
            edit.volume != VIDEO_FULL_VOLUME || !facts.audioMuxable -> VideoAudioMode.TRANSCODED
            else -> VideoAudioMode.KEPT
        }
        val size = EditGeometry.displaySize(crop.width, crop.height, orientation)
        val effects = buildList {
            if (cropped) add(ndc(crop, facts.width, facts.height))
            if (orientation.mirrored) add(VideoEffectStep.Mirror)
            if (orientation.quarterTurns != 0) add(VideoEffectStep.Rotate((4 - orientation.quarterTurns) % 4 * 90))
            if (transcode) add(VideoEffectStep.Size(size.width, size.height))
        }
        val videoMime = if (transcode && !(facts.videoEncoderAvailable && facts.videoMuxable)) H264 else facts.videoMimeType
        val audioMime = when (audio) {
            VideoAudioMode.REMOVED -> null
            VideoAudioMode.KEPT -> facts.audioMimeType
            VideoAudioMode.TRANSCODED -> if (facts.audioEncoderAvailable && facts.audioMuxable) facts.audioMimeType else AAC
        }
        val hdr = if (facts.hdr && transcode && !(facts.hdrEncoderAvailable && videoMime == facts.videoMimeType)) {
            VideoHdrMode.TONE_MAP_TO_SDR
        } else VideoHdrMode.KEEP
        val bitrate = if (transcode) bitrate(facts, size.width, size.height) else null

        val startUs = edit.trimStartMs * 1000
        val endUs = edit.trimEndMs.takeIf { it < facts.durationMs }?.let { it * 1000 }
        val videoEndUs = min(endUs ?: Long.MAX_VALUE, facts.videoDurationUs.takeIf { it > 0 } ?: (facts.durationMs * 1000))
        if (videoEndUs - startUs <= 0) return EditError(EditFailure.UNSUPPORTED).left()
        val rangeUs = (endUs ?: (facts.durationMs * 1000)) - startUs
        val tolerance = max(50_000L, (1.5 * facts.frameDurationMs * 1000).roundToLong())

        val warnings = buildSet {
            addAll(sourceWarnings(facts))
            if (videoMime != facts.videoMimeType || (audioMime != null && audioMime != facts.audioMimeType)) add(EditWarning.FORMAT_CONVERSION)
            if (hdr == VideoHdrMode.TONE_MAP_TO_SDR) add(EditWarning.HDR_NOT_KEPT)
        }
        val staging = if (transcode) {
            transcodeStaging(checkNotNull(bitrate), rangeUs)
        } else {
            (facts.sizeBytes * (rangeUs.toDouble() / (facts.durationMs * 1000)) * 1.1).roundToLong() + STAGING_MARGIN
        }
        val audioChanged = facts.audioMimeType != null && (edit.muted || edit.volume != VIDEO_FULL_VOLUME)
        val identity = !cropped && orientation.isIdentity && edit.trimStartMs == 0L && endUs == null && !audioChanged
        return VideoExportPlan(
            transcodeVideo = transcode,
            audio = audio,
            gain = if (audio == VideoAudioMode.TRANSCODED && edit.volume != VIDEO_FULL_VOLUME) volumeGain(edit.volume) else null,
            effects = effects,
            width = size.width,
            height = size.height,
            hdr = hdr,
            videoBitrate = bitrate,
            videoMimeType = videoMime,
            audioMimeType = audioMime,
            clipStartUs = startUs,
            clipEndUs = endUs,
            expectedVideoDurationUs = videoEndUs - startUs,
            durationToleranceUs = tolerance,
            warnings = warnings,
            stagingBytes = staging,
            isIdentity = identity,
            rangeUs = rangeUs,
        ).right()
    }

    fun forEncoder(plan: VideoExportPlan, supported: IntRange): VideoExportPlan {
        val bitrate = plan.videoBitrate ?: return plan
        val clamped = bitrate.coerceIn(supported.first, supported.last)
        return plan.copy(videoBitrate = clamped, stagingBytes = transcodeStaging(clamped, plan.rangeUs))
    }

    private fun transcodeStaging(bitrate: Int, rangeUs: Long) =
        ((bitrate + AUDIO_ALLOWANCE_BPS) * (rangeUs / 1e6) / 8 * 1.2).roundToLong() + STAGING_MARGIN

    fun bitrate(facts: VideoFacts, width: Int, height: Int): Int {
        val area = width.toDouble() * height
        val floor = area * facts.effectiveFrameRate * BITS_PER_PIXEL
        val sourceArea = facts.width.toDouble() * facts.height
        val scaled = if (facts.videoBitrate > 0 && sourceArea > 0) facts.videoBitrate * area / sourceArea else 0.0
        return max(floor, scaled).coerceAtMost(Int.MAX_VALUE.toDouble()).roundToLong().toInt()
    }

    fun ndc(crop: EditCrop, width: Int, height: Int) = VideoEffectStep.Crop(
        left = (2.0 * crop.left / width - 1).toFloat(),
        right = (2.0 * crop.right / width - 1).toFloat(),
        bottom = (1 - 2.0 * crop.bottom / height).toFloat(),
        top = (1 - 2.0 * crop.top / height).toFloat(),
    )
}
