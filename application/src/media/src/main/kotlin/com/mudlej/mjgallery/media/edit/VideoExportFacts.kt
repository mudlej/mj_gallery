package com.mudlej.mjgallery.media.edit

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
    val audioSampleRate: Int = 0,
    val videoHidden: Boolean = false,
    val audioHidden: Boolean = false,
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

    data class Tone(val tone: ToneColor) : VideoEffectStep
}
