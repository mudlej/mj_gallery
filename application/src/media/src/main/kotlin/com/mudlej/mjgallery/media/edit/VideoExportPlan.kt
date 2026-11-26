package com.mudlej.mjgallery.media.edit

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

internal data class VideoExportPlan(
    val pictures: VideoPictures,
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
    val cut: VideoCut? = null,
    val dropsEarlySound: Boolean = false,
    val clips: List<VideoClip> = emptyList(),
    val sourcePictures: Int = 0,
    val sourceFirstUs: Long = 0,
    val speed: VideoSpeed = VideoSpeed.NORMAL,
    val frameStep: Int = 1,
    val outputFrameUs: Long = 33_333,
    val expectedPictures: Int? = null,
    val frameRate: Int? = null,
) {
    fun outputUs(sourceUs: Long): Long = speed.outputUs(sourceUs)

    val transcodeVideo: Boolean get() = pictures != VideoPictures.COPIED

    val startsAtKeyFrame: Boolean get() = pictures == VideoPictures.COPIED && clipStartUs > 0
}

internal object VideoExportPlanner {
    const val STAGING_MARGIN = 16L shl 20
    const val AUDIO_ALLOWANCE_BPS = 192_000L
    const val BITS_PER_PIXEL = 0.14
    const val SPED_OVERSHOOT = 1.75
    private const val SNAP_MARGIN_US = 1_000L
    private const val FRAME_RATE_MARGIN = 0.5
    private val JOINED_FORMATS = setOf(VideoOutputFormat.MP4, VideoOutputFormat.THREE_GPP)

    fun sourceWarnings(facts: VideoFacts): Set<EditWarning> = buildSet {
        if (VideoOutputFormat.candidates(facts.containerMimeType).none { it.mimeType == facts.containerMimeType }) {
            add(EditWarning.FORMAT_CONVERSION)
        }
        if (!facts.locationReadable) add(EditWarning.LOCATION_NOT_READABLE)
        if (facts.extraTracks) add(EditWarning.EXTRA_METADATA_NOT_KEPT)
    }

    private class Route(val format: VideoOutputFormat, val pictures: VideoPictures, val videoMimeType: String, val audio: VideoAudioMode,
        val audioMimeType: String?)

    fun plan(facts: VideoFacts, recipe: EditRecipe, unavailable: Set<String> = emptySet(), cut: VideoCut? = null,
        pictures: LongArray? = null, sounds: LongArray? = null, frameStep: Int = 1): Either<EditError, VideoExportPlan> {
        videoRecipeRefusal(recipe)?.let { return it.left() }
        if (!facts.videoDecodable) return EditError(EditFailure.UNDECODABLE).left()
        val edit = recipe.video ?: VideoEdit(0, facts.durationMs)
        if (edit.trimEndMs > facts.durationMs) return EditError(EditFailure.SOURCE_CHANGED).left()
        val kept = edit.kept
        if (kept.size > 1) return VideoPartsPlanner.plan(facts, recipe, kept, unavailable, cut, pictures, sounds, frameStep)
        val range = kept.single()
        val sourceTimes = pictures
        val speed = edit.speed
        val sped = speed != VideoSpeed.NORMAL
        if (range.lengthMs < minimumTrimMs(facts.frameDurationMs, speed)) return EditError(EditFailure.UNSUPPORTED).left()
        val crop = recipe.crop
        geometryError(facts, crop)?.let { return it.left() }
        val cropped = !crop.isFull(facts.width, facts.height)

        val orientation = recipe.orientation
        val toned = !recipe.tone.isIdentity
        val reshaped = cropped || orientation.mirrored || toned
        val startTrim = range.startMs > 0
        val hidden = facts.videoHidden
        val cutStart = startTrim || hidden
        val audioChanged = facts.audioMimeType != null && !edit.muted && (edit.volume != VIDEO_FULL_VOLUME || sped)
        val encoders = facts.encoders - unavailable
        val endUs = range.endMs.takeIf { it < facts.durationMs || facts.durationEstimated }?.let { it * 1000 }
        val known = cut?.takeIf {
            cutStart && facts.containerMimeType !in VideoSources.SEARCHED && it.firstKeptUs >= range.startMs * 1000 &&
                it.firstKeptUs < (endUs ?: Long.MAX_VALUE)
        }
        val startUs = if (cutStart) known?.firstKeptUs ?: (range.startMs * 1000) else 0L
        var audioBlocked = false
        val route = VideoOutputFormat.candidates(facts.containerMimeType).firstNotNullOfOrNull { format ->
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
            val turned = facts.rotation != 0 || orientation.quarterTurns != 0
            val holds = !reshaped && !sped && facts.videoMimeType in format.video && !(format == VideoOutputFormat.WEBM && turned) &&
                (facts.videoCopyable || format == VideoOutputFormat.WEBM)
            val pictures = when {
                holds && (!cutStart || known?.firstKeptSafe == true && (startUs > 0 || !hidden)) -> VideoPictures.COPIED
                holds && !hidden && joinable(facts, known, format, audio, orientation, encoders, endUs) -> VideoPictures.JOINED
                else -> VideoPictures.REENCODED
            }
            val videoMime = if (pictures != VideoPictures.REENCODED) facts.videoMimeType
                else target(facts.videoMimeType, format.video, format.videoTargets, encoders) ?: return@firstNotNullOfOrNull null
            Route(format, pictures, videoMime, audio, audioTarget)
        } ?: return EditError(if (audioBlocked) EditFailure.AUDIO_UNDECODABLE else EditFailure.UNSUPPORTED).left()

        val pictures = route.pictures
        val reencoded = pictures == VideoPictures.REENCODED
        val size = EditGeometry.displaySize(crop.width, crop.height, orientation)
        val effects = buildList {
            if (toned) add(VideoEffectStep.Tone(recipe.tone))
            if (cropped) add(ndc(crop, facts.width, facts.height))
            if (orientation.mirrored) add(VideoEffectStep.Mirror)
            if (orientation.quarterTurns != 0) add(VideoEffectStep.Rotate((4 - orientation.quarterTurns) % 4 * 90))
            if (reencoded) add(VideoEffectStep.Size(size.width, size.height))
        }
        val hdr = if (facts.hdr && reencoded && (toned || !(facts.hdrEncoderAvailable && route.videoMimeType == facts.videoMimeType))) {
            VideoHdrMode.TONE_MAP_TO_SDR
        } else VideoHdrMode.KEEP
        val rate = outputFrameRate(facts, speed, frameStep)
        val bitrate = if (pictures != VideoPictures.COPIED) bitrate(facts, size.width, size.height, rate) else null

        val videoEndUs = min(endUs ?: Long.MAX_VALUE, facts.videoDurationUs.takeIf { it > 0 } ?: (facts.durationMs * 1000))
        if (videoEndUs - max(startUs, facts.videoStartUs) <= 0) return EditError(EditFailure.UNSUPPORTED).left()
        val rangeUs = (endUs ?: (facts.durationMs * 1000)) - startUs
        val shifted = startUs == 0L && route.audio != VideoAudioMode.REMOVED
        val firstVideoUs = speed.outputUs(if (shifted) 0 else (facts.videoStartUs - startUs).coerceAtLeast(0))
        val outputRangeUs = speed.outputUs(rangeUs)
        val frameUs = outputFrameUs(facts, speed, frameStep)
        val tolerance = max(50_000L, (1.5 * facts.frameDurationMs * 1000 * frameStep / speed.factor).roundToLong())

        val warnings = buildSet {
            addAll(sourceWarnings(facts))
            if (route.format.mimeType != facts.containerMimeType) add(EditWarning.FORMAT_CONVERSION)
            if (route.videoMimeType != facts.videoMimeType || toned || (reencoded && !reshaped && !startTrim && !sped)) add(EditWarning.VIDEO_REENCODED)
            if (route.audio == VideoAudioMode.TRANSCODED && (route.audioMimeType != facts.audioMimeType || !audioChanged)) {
                add(EditWarning.AUDIO_REENCODED)
            }
            if (hdr == VideoHdrMode.TONE_MAP_TO_SDR) add(EditWarning.HDR_NOT_KEPT)
            if (route.format == VideoOutputFormat.WEBM && facts.dated) add(EditWarning.DATE_NOT_KEPT)
            if (route.format == VideoOutputFormat.WEBM && facts.located) add(EditWarning.LOCATION_NOT_KEPT)
            if (sped) add(EditWarning.SPEED_REENCODED)
            if (frameStep > 1) add(EditWarning.FRAMES_DROPPED)
        }
        val copied = (facts.sizeBytes * (rangeUs.toDouble() / (facts.durationMs * 1000)) * 1.1).roundToLong() + STAGING_MARGIN
        val staging = when (pictures) {
            VideoPictures.COPIED -> copied
            VideoPictures.JOINED -> max(copied, transcodeStaging(checkNotNull(bitrate), rangeUs))
            VideoPictures.REENCODED -> transcodeStaging(checkNotNull(bitrate), outputRangeUs, speed)
        }
        val identity = !cropped && !toned && orientation.isIdentity && range.startMs == 0L && range.endMs >= facts.durationMs && !sped &&
            !(facts.audioMimeType != null && (edit.muted || edit.volume != VIDEO_FULL_VOLUME))
        val expectedPictures = sourceTimes?.takeIf { sped }?.let { times ->
            val shown = times.count { it >= startUs && it < (endUs ?: Long.MAX_VALUE) }
            (shown + frameStep - 1) / frameStep
        }
        return VideoExportPlan(
            pictures = pictures,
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
            expectedVideoDurationUs = speed.outputUs(videoEndUs - startUs) - firstVideoUs,
            firstVideoUs = firstVideoUs,
            durationToleranceUs = tolerance,
            warnings = warnings,
            stagingBytes = staging,
            isIdentity = identity,
            rangeUs = outputRangeUs,
            format = route.format,
            portrait = route.format == VideoOutputFormat.WEBM,
            cut = known,
            dropsEarlySound = startUs > 0 || hidden || facts.audioHidden,
            speed = speed,
            frameStep = frameStep,
            outputFrameUs = frameUs,
            expectedPictures = expectedPictures,
            frameRate = rate.roundToInt().takeIf { frameStep > 1 },
        ).right()
    }

    fun frameStep(facts: VideoFacts, speed: VideoSpeed, encoderFrameRate: Double): Int {
        val rate = facts.effectiveFrameRate * speed.factor
        val limit = max(encoderFrameRate, facts.effectiveFrameRate)
        return if (speed.factor <= 1.0 || rate <= limit + FRAME_RATE_MARGIN) 1 else ceil(rate / limit).toInt()
    }

    fun outputFrameRate(facts: VideoFacts, speed: VideoSpeed, frameStep: Int) = facts.effectiveFrameRate * speed.factor / frameStep

    fun outputFrameUs(facts: VideoFacts, speed: VideoSpeed, frameStep: Int) =
        (facts.frameDurationMs * 1000 * frameStep / speed.factor).roundToLong()

    fun geometryError(facts: VideoFacts, crop: EditCrop): EditError? {
        if (crop.left < 0 || crop.top < 0 || crop.right > facts.width || crop.bottom > facts.height || crop.width <= 0 ||
            crop.height <= 0) {
            return EditError(EditFailure.SOURCE_CHANGED)
        }
        val cropped = !crop.isFull(facts.width, facts.height)
        return if (cropped && (crop.width % 2 != 0 || crop.height % 2 != 0)) EditError(EditFailure.UNSUPPORTED) else null
    }

    private fun joinable(facts: VideoFacts, cut: VideoCut?, format: VideoOutputFormat, audio: VideoAudioMode, orientation: EditOrientation,
        encoders: Set<String>, endUs: Long?): Boolean {
        cut ?: return false
        val nextUs = cut.nextKeyUs ?: return false
        val snapUs = if (facts.audioMimeType != null && facts.audioSampleRate > 0) 1024L * 1_000_000 / facts.audioSampleRate else 0L
        return format in JOINED_FORMATS && facts.containerMimeType in VideoContainers.ISO && !cut.firstKeptKey && cut.nextKeySafe &&
            cut.media3NextKeyUs == nextUs && !cut.media3Snaps && nextUs - cut.firstKeptUs > snapUs + SNAP_MARGIN_US &&
            (endUs == null || nextUs < endUs) && audio != VideoAudioMode.TRANSCODED && orientation.quarterTurns == 0 &&
            facts.videoMimeType in encoders && (!facts.hdr || facts.hdrEncoderAvailable)
    }

    fun target(source: String, allowed: Set<String>, fallbacks: List<String>, encoders: Set<String>): String? =
        (listOf(source) + fallbacks).firstOrNull { it in allowed && it in encoders }

    fun forEncoder(plan: VideoExportPlan, supported: IntRange): VideoExportPlan {
        val bitrate = plan.videoBitrate ?: return plan
        val clamped = bitrate.coerceIn(supported.first, supported.last)
        val staging = transcodeStaging(clamped, plan.rangeUs, plan.speed)
        return plan.copy(videoBitrate = clamped,
            stagingBytes = if (plan.pictures == VideoPictures.JOINED) max(plan.stagingBytes, staging) else staging)
    }

    fun transcodeStaging(bitrate: Int, rangeUs: Long, speed: VideoSpeed = VideoSpeed.NORMAL): Long {
        val video = if (speed == VideoSpeed.NORMAL) bitrate.toDouble() else bitrate * SPED_OVERSHOOT
        return ((video + AUDIO_ALLOWANCE_BPS) * (rangeUs / 1e6) / 8 * 1.2).roundToLong() + STAGING_MARGIN
    }

    fun bitrate(facts: VideoFacts, width: Int, height: Int, frameRate: Double = facts.effectiveFrameRate): Int {
        val area = width.toDouble() * height
        val floor = area * frameRate * BITS_PER_PIXEL
        val sourceArea = facts.width.toDouble() * facts.height
        val perFrame = frameRate / facts.effectiveFrameRate
        val scaled = if (facts.videoBitrate > 0 && sourceArea > 0) facts.videoBitrate * area / sourceArea * perFrame else 0.0
        return max(floor, scaled).coerceAtMost(Int.MAX_VALUE.toDouble()).roundToLong().toInt()
    }

    fun ndc(crop: EditCrop, width: Int, height: Int) = VideoEffectStep.Crop(
        left = (2.0 * crop.left / width - 1).toFloat(),
        right = (2.0 * crop.right / width - 1).toFloat(),
        bottom = (1 - 2.0 * crop.bottom / height).toFloat(),
        top = (1 - 2.0 * crop.top / height).toFloat(),
    )
}
