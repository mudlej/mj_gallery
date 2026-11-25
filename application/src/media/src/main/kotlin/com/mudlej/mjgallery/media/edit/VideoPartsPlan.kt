package com.mudlej.mjgallery.media.edit

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong

internal data class VideoClip(
    val startUs: Long,
    val endUs: Long?,
    val offsetUs: Long,
    val firstUs: Long,
    val lastUs: Long,
    val pictures: Int,
    val beforeUs: Long?,
    val afterUs: Long?,
    val firstIndex: Int = 0,
    val soundUs: Long? = null,
)

internal object VideoPartsPlanner {
    const val JOIN_TOLERANCE_US = 2_000L

    fun plan(facts: VideoFacts, recipe: EditRecipe, kept: List<VideoRange>, unavailable: Set<String>, cut: VideoCut?,
        pictures: LongArray?, sounds: LongArray? = null): Either<EditError, VideoExportPlan> {
        val edit = checkNotNull(recipe.video)
        if (kept.size > VIDEO_MAX_PARTS || kept.any { it.lengthMs < minimumTrimMs(facts.frameDurationMs) }) {
            return EditError(EditFailure.UNSUPPORTED).left()
        }
        val crop = recipe.crop
        VideoExportPlanner.geometryError(facts, crop)?.let { return it.left() }
        val times = pictures?.takeIf { it.isNotEmpty() } ?: return EditError(EditFailure.UNSUPPORTED).left()
        val hidden = facts.videoHidden
        val clips = clips(facts, kept, times, cut, sounds) ?: return EditError(EditFailure.UNSUPPORTED).left()
        val cropped = !crop.isFull(facts.width, facts.height)
        val orientation = recipe.orientation
        val encoders = facts.encoders - unavailable
        val audioChanged = facts.audioMimeType != null && !edit.muted && edit.volume != VIDEO_FULL_VOLUME
        var audioBlocked = false
        val route = VideoOutputFormat.candidates(facts.containerMimeType).firstNotNullOfOrNull { format ->
            val audioMime = facts.audioMimeType?.takeUnless { edit.muted }
            if (audioMime != null && !facts.audioDecodable) {
                audioBlocked = true
                return@firstNotNullOfOrNull null
            }
            val audioTarget = audioMime?.let {
                VideoExportPlanner.target(it, format.audio, format.audioTargets, encoders) ?: return@firstNotNullOfOrNull null
            }
            val videoMime = VideoExportPlanner.target(facts.videoMimeType, format.video, format.videoTargets, encoders)
                ?: return@firstNotNullOfOrNull null
            Triple(format, videoMime, audioTarget)
        } ?: return EditError(if (audioBlocked) EditFailure.AUDIO_UNDECODABLE else EditFailure.UNSUPPORTED).left()
        val (format, videoMime, audioMime) = route
        val audio = if (audioMime == null) VideoAudioMode.REMOVED else VideoAudioMode.TRANSCODED

        val size = EditGeometry.displaySize(crop.width, crop.height, orientation)
        val effects = buildList {
            if (cropped) add(VideoExportPlanner.ndc(crop, facts.width, facts.height))
            if (orientation.mirrored) add(VideoEffectStep.Mirror)
            if (orientation.quarterTurns != 0) add(VideoEffectStep.Rotate((4 - orientation.quarterTurns) % 4 * 90))
            add(VideoEffectStep.Size(size.width, size.height))
        }
        val hdr = if (facts.hdr && !(facts.hdrEncoderAvailable && videoMime == facts.videoMimeType)) VideoHdrMode.TONE_MAP_TO_SDR
            else VideoHdrMode.KEEP
        val bitrate = VideoExportPlanner.bitrate(facts, size.width, size.height)
        val first = clips.first()
        val last = clips.last()
        val sourceEndUs = facts.durationMs * 1000
        val rangeUs = last.offsetUs + (last.endUs ?: sourceEndUs) - last.startUs
        val videoEndUs = min(last.endUs ?: Long.MAX_VALUE, facts.videoDurationUs.takeIf { it > 0 } ?: sourceEndUs)
        if (videoEndUs <= last.startUs) return EditError(EditFailure.UNSUPPORTED).left()
        val shifted = first.startUs == 0L && audio != VideoAudioMode.REMOVED
        val firstVideoUs = if (shifted) 0 else (facts.videoStartUs - first.startUs).coerceAtLeast(0)
        val tolerance = max(50_000L, (1.5 * facts.frameDurationMs * 1000).roundToLong()) + (clips.size - 1) * JOIN_TOLERANCE_US
        val warnings = buildSet {
            addAll(VideoExportPlanner.sourceWarnings(facts))
            if (format.mimeType != facts.containerMimeType) add(EditWarning.FORMAT_CONVERSION)
            add(EditWarning.VIDEO_REENCODED)
            if (audio == VideoAudioMode.TRANSCODED && (audioMime != facts.audioMimeType || !audioChanged)) add(EditWarning.AUDIO_REENCODED)
            if (hdr == VideoHdrMode.TONE_MAP_TO_SDR) add(EditWarning.HDR_NOT_KEPT)
            if (format == VideoOutputFormat.WEBM && facts.dated) add(EditWarning.DATE_NOT_KEPT)
            if (format == VideoOutputFormat.WEBM && facts.located) add(EditWarning.LOCATION_NOT_KEPT)
        }
        return VideoExportPlan(
            pictures = VideoPictures.REENCODED,
            audio = audio,
            gain = if (audio == VideoAudioMode.TRANSCODED && edit.volume != VIDEO_FULL_VOLUME) volumeGain(edit.volume) else null,
            effects = effects,
            width = size.width,
            height = size.height,
            hdr = hdr,
            videoBitrate = bitrate,
            videoMimeType = videoMime,
            audioMimeType = audioMime,
            clipStartUs = first.startUs,
            clipEndUs = last.endUs,
            expectedVideoDurationUs = last.offsetUs + videoEndUs - last.startUs - firstVideoUs,
            durationToleranceUs = tolerance,
            warnings = warnings,
            stagingBytes = VideoExportPlanner.transcodeStaging(bitrate, rangeUs),
            isIdentity = false,
            rangeUs = rangeUs,
            firstVideoUs = firstVideoUs,
            format = format,
            portrait = format == VideoOutputFormat.WEBM,
            dropsEarlySound = first.startUs > 0 || hidden || facts.audioHidden,
            clips = clips,
            sourcePictures = times.size,
            sourceFirstUs = times.first(),
        ).right()
    }

    fun clips(facts: VideoFacts, kept: List<VideoRange>, times: LongArray, cut: VideoCut?, sounds: LongArray? = null): List<VideoClip>? {
        var offset = 0L
        return kept.mapIndexed { index, range ->
            val fromUs = range.startMs * 1000
            val endUs = range.endMs * 1000
            val open = index == kept.lastIndex && range.endMs >= facts.durationMs && !facts.durationEstimated
            val firstIndex = ceiling(times, fromUs)
            val firstUs = times.getOrNull(firstIndex)?.takeIf { open || it < endUs } ?: return null
            val known = cut?.firstKeptUs?.takeIf { index == 0 && it == firstUs }
            val startUs = if (index == 0 && fromUs == 0L && !facts.videoHidden) 0L else known ?: firstUs
            val afterIndex = if (open) times.size else ceiling(times, endUs)
            val clip = VideoClip(
                startUs = startUs,
                endUs = if (open) null else if (index < kept.lastIndex) times.getOrNull(afterIndex) ?: endUs else endUs,
                offsetUs = offset,
                firstUs = firstUs,
                lastUs = times[afterIndex - 1],
                pictures = afterIndex - firstIndex,
                beforeUs = times.getOrNull(firstIndex - 1)?.takeIf { it >= 0 },
                afterUs = times.getOrNull(afterIndex),
                firstIndex = firstIndex,
                soundUs = sounds?.getOrNull(ceiling(sounds, startUs)),
            )
            offset += (clip.endUs ?: (facts.durationMs * 1000)) - startUs
            clip
        }
    }

    private fun ceiling(times: LongArray, us: Long): Int {
        var low = 0
        var high = times.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (times[middle] >= us) high = middle else low = middle + 1
        }
        return low
    }
}
