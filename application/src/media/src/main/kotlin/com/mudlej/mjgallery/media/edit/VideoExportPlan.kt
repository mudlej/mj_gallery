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
    val encoders: Set<String>,
    val videoDecodable: Boolean = true,
    val audioDecodable: Boolean = true,
    val videoCopyable: Boolean = true,
    val locationReadable: Boolean = true,
    val sizeBytes: Long = 0,
    val extraTracks: Boolean = false,
    val dated: Boolean = false,
    val located: Boolean = false,
    val videoStartUs: Long = 0,
    val audioDurationUs: Long = 0,
    val durationEstimated: Boolean = false,
) {
    val effectiveFrameRate: Double get() = frameRate.takeIf { it > 0.0 && it.isFinite() } ?: DEFAULT_FRAME_RATE
    val frameDurationMs: Double get() = 1000.0 / effectiveFrameRate

    companion object {
        const val DEFAULT_FRAME_RATE = 30.0
    }
}

internal object VideoCodecs {
    const val AVC = "video/avc"
    const val HEVC = "video/hevc"
    const val H263 = "video/3gpp"
    const val MP4V = "video/mp4v-es"
    const val AV1 = "video/av01"
    const val VP8 = "video/x-vnd.on2.vp8"
    const val VP9 = "video/x-vnd.on2.vp9"
    const val DOLBY_VISION = "video/dolby-vision"
    const val AAC = "audio/mp4a-latm"
    const val AMR_NB = "audio/3gpp"
    const val AMR_WB = "audio/amr-wb"
    const val OPUS = "audio/opus"
    const val VORBIS = "audio/vorbis"
}

internal enum class VideoOutputFormat(
    val mimeType: String,
    val extension: String,
    val video: Set<String>,
    val audio: Set<String>,
    val videoTargets: List<String>,
    val audioTargets: List<String>,
) {
    MP4("video/mp4", "mp4", setOf(VideoCodecs.AVC, VideoCodecs.HEVC, VideoCodecs.H263, VideoCodecs.MP4V, VideoCodecs.AV1, VideoCodecs.VP9,
        VideoCodecs.DOLBY_VISION), setOf(VideoCodecs.AAC, VideoCodecs.AMR_NB, VideoCodecs.AMR_WB, VideoCodecs.OPUS),
        listOf(VideoCodecs.AVC), listOf(VideoCodecs.AAC)),
    WEBM("video/webm", "webm", setOf(VideoCodecs.VP8, VideoCodecs.VP9), setOf(VideoCodecs.OPUS, VideoCodecs.VORBIS),
        listOf(VideoCodecs.VP9, VideoCodecs.VP8), listOf(VideoCodecs.OPUS)),
    THREE_GPP("video/3gpp", "3gp", setOf(VideoCodecs.H263, VideoCodecs.AVC, VideoCodecs.MP4V),
        setOf(VideoCodecs.AMR_NB, VideoCodecs.AMR_WB, VideoCodecs.AAC), listOf(VideoCodecs.AVC), listOf(VideoCodecs.AAC)),
    ;

    companion object {
        fun candidates(containerMimeType: String): List<VideoOutputFormat> = when (containerMimeType) {
            WEBM.mimeType -> listOf(WEBM, MP4)
            THREE_GPP.mimeType -> listOf(THREE_GPP, MP4)
            else -> listOf(MP4)
        }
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
    val firstVideoUs: Long = 0,
    val format: VideoOutputFormat = VideoOutputFormat.MP4,
    val portrait: Boolean = false,
)

internal object VideoExportPlanner {
    const val STAGING_MARGIN = 16L shl 20
    const val AUDIO_ALLOWANCE_BPS = 192_000L
    const val BITS_PER_PIXEL = 0.14

    fun sourceWarnings(facts: VideoFacts): Set<EditWarning> = buildSet {
        if (VideoOutputFormat.candidates(facts.containerMimeType).none { it.mimeType == facts.containerMimeType }) {
            add(EditWarning.FORMAT_CONVERSION)
        }
        if (!facts.locationReadable) add(EditWarning.LOCATION_NOT_READABLE)
        if (facts.extraTracks) add(EditWarning.EXTRA_METADATA_NOT_KEPT)
    }

    private class Route(val format: VideoOutputFormat, val transcode: Boolean, val videoMimeType: String, val audio: VideoAudioMode,
        val audioMimeType: String?)

    fun plan(facts: VideoFacts, recipe: EditRecipe, unavailable: Set<String> = emptySet()): Either<EditError, VideoExportPlan> {
        if (!recipe.tone.isIdentity) return EditError(EditFailure.UNSUPPORTED).left()
        if (!facts.videoDecodable) return EditError(EditFailure.UNDECODABLE).left()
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
        val pixels = cropped || orientation.mirrored || edit.trimStartMs > 0
        val audioChanged = facts.audioMimeType != null && !edit.muted && edit.volume != VIDEO_FULL_VOLUME
        val encoders = facts.encoders - unavailable
        var audioBlocked = false
        val route = VideoOutputFormat.candidates(facts.containerMimeType).firstNotNullOfOrNull { format ->
            val turned = facts.rotation != 0 || orientation.quarterTurns != 0
            val copy = !pixels && facts.videoMimeType in format.video && !(format == VideoOutputFormat.WEBM && turned) &&
                (facts.videoCopyable || format == VideoOutputFormat.WEBM)
            val videoMime = if (copy) facts.videoMimeType
                else target(facts.videoMimeType, format.video, format.videoTargets, encoders) ?: return@firstNotNullOfOrNull null
            val audioMime = facts.audioMimeType?.takeUnless { edit.muted }
            val audio = when {
                audioMime == null -> VideoAudioMode.REMOVED
                !audioChanged && audioMime in format.audio -> VideoAudioMode.KEPT
                else -> VideoAudioMode.TRANSCODED
            }
            if (audio == VideoAudioMode.TRANSCODED && !facts.audioDecodable) {
                audioBlocked = true
                return@firstNotNullOfOrNull null
            }
            val audioTarget = when (audio) {
                VideoAudioMode.REMOVED -> null
                VideoAudioMode.KEPT -> audioMime
                VideoAudioMode.TRANSCODED ->
                    target(checkNotNull(audioMime), format.audio, format.audioTargets, encoders) ?: return@firstNotNullOfOrNull null
            }
            Route(format, !copy, videoMime, audio, audioTarget)
        } ?: return EditError(if (audioBlocked) EditFailure.AUDIO_UNDECODABLE else EditFailure.UNSUPPORTED).left()

        val transcode = route.transcode
        val size = EditGeometry.displaySize(crop.width, crop.height, orientation)
        val effects = buildList {
            if (cropped) add(ndc(crop, facts.width, facts.height))
            if (orientation.mirrored) add(VideoEffectStep.Mirror)
            if (orientation.quarterTurns != 0) add(VideoEffectStep.Rotate((4 - orientation.quarterTurns) % 4 * 90))
            if (transcode) add(VideoEffectStep.Size(size.width, size.height))
        }
        val hdr = if (facts.hdr && transcode && !(facts.hdrEncoderAvailable && route.videoMimeType == facts.videoMimeType)) {
            VideoHdrMode.TONE_MAP_TO_SDR
        } else VideoHdrMode.KEEP
        val bitrate = if (transcode) bitrate(facts, size.width, size.height) else null

        val startUs = edit.trimStartMs * 1000
        val endUs = edit.trimEndMs.takeIf { it < facts.durationMs || facts.durationEstimated }?.let { it * 1000 }
        val videoEndUs = min(endUs ?: Long.MAX_VALUE, facts.videoDurationUs.takeIf { it > 0 } ?: (facts.durationMs * 1000))
        if (videoEndUs - max(startUs, facts.videoStartUs) <= 0) return EditError(EditFailure.UNSUPPORTED).left()
        val rangeUs = (endUs ?: (facts.durationMs * 1000)) - startUs
        val shifted = startUs == 0L && route.audio != VideoAudioMode.REMOVED
        val firstVideoUs = if (shifted) 0 else (facts.videoStartUs - startUs).coerceAtLeast(0)
        val tolerance = max(50_000L, (1.5 * facts.frameDurationMs * 1000).roundToLong())

        val warnings = buildSet {
            addAll(sourceWarnings(facts))
            if (route.format.mimeType != facts.containerMimeType) add(EditWarning.FORMAT_CONVERSION)
            if (route.videoMimeType != facts.videoMimeType || (transcode && !pixels)) add(EditWarning.VIDEO_REENCODED)
            if (route.audio == VideoAudioMode.TRANSCODED && (route.audioMimeType != facts.audioMimeType || !audioChanged)) {
                add(EditWarning.AUDIO_REENCODED)
            }
            if (hdr == VideoHdrMode.TONE_MAP_TO_SDR) add(EditWarning.HDR_NOT_KEPT)
            if (route.format == VideoOutputFormat.WEBM && facts.dated) add(EditWarning.DATE_NOT_KEPT)
            if (route.format == VideoOutputFormat.WEBM && facts.located) add(EditWarning.LOCATION_NOT_KEPT)
        }
        val staging = if (transcode) {
            transcodeStaging(checkNotNull(bitrate), rangeUs)
        } else {
            (facts.sizeBytes * (rangeUs.toDouble() / (facts.durationMs * 1000)) * 1.1).roundToLong() + STAGING_MARGIN
        }
        val identity = !cropped && orientation.isIdentity && edit.trimStartMs == 0L && edit.trimEndMs >= facts.durationMs &&
            !(facts.audioMimeType != null && (edit.muted || edit.volume != VIDEO_FULL_VOLUME))
        return VideoExportPlan(
            transcodeVideo = transcode,
            audio = route.audio,
            gain = if (route.audio == VideoAudioMode.TRANSCODED && edit.volume != VIDEO_FULL_VOLUME) volumeGain(edit.volume) else null,
            effects = effects,
            width = size.width,
            height = size.height,
            hdr = hdr,
            videoBitrate = bitrate,
            videoMimeType = route.videoMimeType,
            audioMimeType = route.audioMimeType,
            clipStartUs = startUs,
            clipEndUs = endUs,
            expectedVideoDurationUs = videoEndUs - startUs - firstVideoUs,
            firstVideoUs = firstVideoUs,
            durationToleranceUs = tolerance,
            warnings = warnings,
            stagingBytes = staging,
            isIdentity = identity,
            rangeUs = rangeUs,
            format = route.format,
            portrait = route.format == VideoOutputFormat.WEBM,
        ).right()
    }

    private fun target(source: String, allowed: Set<String>, fallbacks: List<String>, encoders: Set<String>): String? =
        (listOf(source) + fallbacks).firstOrNull { it in allowed && it in encoders }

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
