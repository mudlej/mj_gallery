package com.mudlej.mjgallery.media.edit

import android.content.Context
import android.media.MediaFormat
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.container.Mp4TimestampData
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.transformer.EncoderUtil
import com.mudlej.mjgallery.domain.media.LocationDetails
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.channels.FileChannel
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

internal data class VideoMetadata(val createdMs: Long?, val location: LocationDetails.Coordinates?)

@OptIn(UnstableApi::class)
internal class ProbedVideo(
    val facts: VideoFacts,
    val metadata: VideoMetadata,
    val audioSampleRate: Int?,
    val audioChannels: Int?,
    val read: Uri,
    val hdrColor: ColorInfo? = null,
    val seekable: Boolean = true,
) {
    val source: VideoSource get() = VideoSource(facts.width, facts.height, facts.durationMs, facts.frameDurationMs,
        facts.audioMimeType != null, facts.containerMimeType, VideoExportPlanner.sourceWarnings(facts))
}

internal object VideoContainers {
    const val MP4 = "video/mp4"
    const val QUICKTIME = "video/quicktime"
    const val THREE_GPP = "video/3gpp"
    const val THREE_GPP2 = "video/3gpp2"
    const val M4V = "video/x-m4v"
    const val WEBM = "video/webm"
    const val MATROSKA = "video/x-matroska"
    private val quickTimeAtoms = setOf("moov", "mdat", "wide", "free", "skip", "pnot")
    val ISO = setOf(MP4, QUICKTIME, THREE_GPP, THREE_GPP2, M4V)

    fun sniff(head: ByteArray): String? {
        fun ascii(from: Int, length: Int) = if (head.size >= from + length) String(head, from, length, Charsets.ISO_8859_1) else ""
        if (head.size >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte()) {
            return if (String(head, Charsets.ISO_8859_1).contains("webm")) WEBM else MATROSKA
        }
        if (ascii(4, 4) == "ftyp") {
            val brand = ascii(8, 4)
            return when {
                brand == "qt  " -> QUICKTIME
                brand.startsWith("3g2") -> THREE_GPP2
                brand.startsWith("3g") -> THREE_GPP
                brand.startsWith("M4V") -> M4V
                else -> MP4
            }
        }
        return if (ascii(4, 4) in quickTimeAtoms) QUICKTIME else null
    }

    fun date(value: String?): Long? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        for (pattern in listOf("yyyyMMdd'T'HHmmss.SSS'Z'", "yyyyMMdd'T'HHmmss")) {
            val format = SimpleDateFormat(pattern, Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
                isLenient = false
            }
            try {
                return format.parse(text)?.time?.takeIf { it > 0 }
            } catch (_: ParseException) {
            }
        }
        return null
    }

    fun mp4Date(seconds: Long): Long? = ((seconds - MP4_EPOCH_OFFSET) * 1000).takeIf { it > 0 }

    private const val MP4_EPOCH_OFFSET = 2_082_844_800L
}

@OptIn(UnstableApi::class)
internal object VideoSourceProbe {
    private const val TAG = "VideoSourceProbe"
    private const val PRIMING_US = 100_000L
    private val VIDEO_TARGETS = VideoOutputFormat.entries.flatMap { it.video }.toSet()
    private val AUDIO_TARGETS = VideoOutputFormat.entries.flatMap { it.audio }.toSet()

    fun probe(context: Context, uri: Uri, original: Uri?): ProbedVideo {
        val located = original != null && readable(context, original)
        val read = if (located) checkNotNull(original) else uri
        val descriptor = try {
            context.contentResolver.openFileDescriptor(read, "r") ?: throw Refusal(EditFailure.UNREADABLE)
        } catch (_: FileNotFoundException) {
            throw Refusal(EditFailure.UNREADABLE)
        } catch (_: SecurityException) {
            throw Refusal(EditFailure.UNREADABLE)
        }
        return descriptor.use { FileInputStream(it.fileDescriptor).channel.use { channel -> probe(channel, read, located) } }
    }

    fun cut(context: Context, uri: Uri, startUs: Long): VideoCut? = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).channel.use { VideoExtraction.cut(it, startUs) }
        }.also { if (it == null) Log.i(TAG, "no sample table around $startUs, every picture is re-encoded") }
    } catch (failure: IOException) {
        null.also { Log.w(TAG, "sample table unreadable, every picture is re-encoded", failure) }
    } catch (failure: RuntimeException) {
        null.also { Log.w(TAG, "sample table unreadable, every picture is re-encoded", failure) }
    }

    fun sampleTimes(context: Context, uri: Uri): SampleTimes? = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).channel.use { VideoExtraction.sampleTimes(it) }
        }
    } catch (failure: IOException) {
        null.also { Log.w(TAG, "picture times unreadable", failure) }
    } catch (failure: RuntimeException) {
        null.also { Log.w(TAG, "picture times unreadable", failure) }
    }

    private fun probe(channel: FileChannel, read: Uri, located: Boolean): ProbedVideo {
        val media = try {
            VideoExtraction.read(channel)
        } catch (_: IOException) {
            throw Refusal(EditFailure.UNREADABLE)
        } catch (_: RuntimeException) {
            throw Refusal(EditFailure.UNSUPPORTED)
        } ?: throw Refusal(EditFailure.UNSUPPORTED)
        if (media.tracks.any { it.format.drmInitData != null }) throw Refusal(EditFailure.UNSUPPORTED)
        val video = media.tracks.firstOrNull { it.type == C.TRACK_TYPE_VIDEO } ?: throw Refusal(EditFailure.UNSUPPORTED)
        val audio = media.tracks.firstOrNull { it.type == C.TRACK_TYPE_AUDIO }
        val format = video.format
        val videoMime = format.sampleMimeType?.lowercase() ?: throw Refusal(EditFailure.UNSUPPORTED)
        if (format.width <= 0 || format.height <= 0) throw Refusal(EditFailure.UNSUPPORTED)
        val rotation = Math.floorMod(format.rotationDegrees, 360)
        if (rotation % 90 != 0) throw Refusal(EditFailure.UNSUPPORTED)
        if (abs(format.pixelWidthHeightRatio - 1f) > 0.01f) throw Refusal(EditFailure.UNSUPPORTED)
        val durationUs = media.durationUs.takeIf { it != C.TIME_UNSET && it > 0 }
            ?: media.tracks.maxOfOrNull { it.durationUs.takeIf { d -> d != C.TIME_UNSET } ?: 0L } ?: 0L
        val durationMs = durationUs / 1000
        if (durationMs <= 0) throw Refusal(EditFailure.UNSUPPORTED)
        val videoDurationUs = video.durationUs.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        val audioBitrate = audio?.let { it.format.bitrate().takeIf { rate -> rate > 0 }?.toLong() ?: sampledRate(it) } ?: 0L
        val bitrate = format.bitrate().takeIf { it > 0 }?.toLong()
            ?: (media.sizeBytes * 8_000_000.0 / durationUs).toLong().minus(audioBitrate).takeIf { it > 0 } ?: 0L
        val color = format.colorInfo
        val hdr = color?.colorTransfer == C.COLOR_TRANSFER_ST2084 || color?.colorTransfer == C.COLOR_TRANSFER_HLG ||
            videoMime == VideoCodecs.DOLBY_VISION
        val hdrColor = if (hdr) ColorInfo.Builder()
            .setColorSpace(color?.colorSpace?.takeIf { it != Format.NO_VALUE } ?: C.COLOR_SPACE_BT2020)
            .setColorRange(color?.colorRange?.takeIf { it != Format.NO_VALUE } ?: C.COLOR_RANGE_LIMITED)
            .setColorTransfer(color?.colorTransfer?.takeIf { it != Format.NO_VALUE } ?: C.COLOR_TRANSFER_HLG)
            .build() else null
        val location = if (located && media.container in VideoContainers.ISO) VideoLocationBoxes.read(channel) else ContainerLocation.Absent
        val created = media.tracks.firstNotNullOfOrNull { track ->
            (0 until (track.format.metadata?.length() ?: 0)).firstNotNullOfOrNull { track.format.metadata?.get(it) as? Mp4TimestampData }
        }?.let { VideoContainers.mp4Date(it.creationTimestampSeconds) }
        val metadata = VideoMetadata(created, (location as? ContainerLocation.Found)?.coordinates)
        val audioMime = audio?.format?.sampleMimeType?.lowercase()
        val swapped = rotation % 180 != 0
        val facts = VideoFacts(
            containerMimeType = media.container,
            videoMimeType = videoMime,
            audioMimeType = audioMime,
            width = if (swapped) format.height else format.width,
            height = if (swapped) format.width else format.height,
            codedWidth = format.width,
            codedHeight = format.height,
            rotation = rotation,
            durationMs = durationMs,
            videoDurationUs = videoDurationUs,
            frameRate = frameRate(video),
            videoBitrate = bitrate,
            hdr = hdr,
            hdrEncoderAvailable = hdrColor != null && EncoderUtil.getSupportedEncodersForHdrEditing(videoMime, hdrColor).isNotEmpty(),
            encoders = (VIDEO_TARGETS + AUDIO_TARGETS + listOfNotNull(videoMime, audioMime)).filter(::encodable).toSet(),
            videoDecodable = decodable(format),
            audioDecodable = audio == null || decodable(audio.format),
            videoCopyable = format.initializationData.isNotEmpty() || videoMime !in setOf(VideoCodecs.AVC, VideoCodecs.HEVC),
            locationReadable = located && location !is ContainerLocation.Unparsed,
            sizeBytes = media.sizeBytes,
            extraTracks = media.tracks.size > 1 + (if (audio == null) 0 else 1),
            dated = metadata.createdMs != null,
            located = metadata.location != null,
            videoStartUs = video.sampleTimesUs.minOrNull()?.coerceAtLeast(0) ?: 0,
            audioDurationUs = audio?.durationUs?.takeIf { it != C.TIME_UNSET && it > 0 } ?: if (audio != null) durationUs else 0,
            durationEstimated = media.container in VideoSources.SEARCHED,
            audioSampleRate = audio?.format?.sampleRate?.takeIf { it > 0 } ?: 0,
            videoHidden = (video.earliestUs ?: 0) < 0,
            audioHidden = (audio?.earliestUs ?: 0) < -PRIMING_US,
        )
        return ProbedVideo(facts, metadata, audio?.format?.sampleRate?.takeIf { it > 0 }, audio?.format?.channelCount?.takeIf { it > 0 },
            read, hdrColor, media.seekable)
    }

    private fun Format.bitrate(): Int = averageBitrate.takeIf { it > 0 } ?: bitrate

    private fun sampledRate(track: ExtractedTrack): Long {
        val times = track.sampleTimesUs.sorted()
        if (times.size < 8 || times.last() <= times.first()) return 0
        val span = (times.last() - times.first()) * times.size / (times.size - 1)
        return track.sampledBytes * 8_000_000 / span
    }

    private fun frameRate(video: ExtractedTrack): Double {
        video.format.frameRate.takeIf { it > 0f && it.isFinite() }?.let { return it.toDouble() }
        val deltas = video.sampleTimesUs.distinct().sorted().zipWithNext { a, b -> b - a }
        val median = deltas.sorted().getOrNull(deltas.size / 2) ?: return 0.0
        val near = deltas.filter { it in median / 2..median * 3 / 2 }
        return if (near.isEmpty() || median <= 0) 0.0 else 1_000_000.0 * near.size / near.sum()
    }

    private fun encodable(mimeType: String): Boolean = EncoderUtil.getSupportedEncoders(mimeType).isNotEmpty()

    private fun decodable(format: Format): Boolean = try {
        MediaCodecUtil.getDecoderInfosSoftMatch(MediaCodecSelector.DEFAULT, format, false, false).isNotEmpty()
    } catch (_: MediaCodecUtil.DecoderQueryException) {
        false
    }

    private fun readable(context: Context, uri: Uri): Boolean = try {
        context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
    } catch (_: FileNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: UnsupportedOperationException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }
}

internal fun MediaFormat.mime(): String = getString(MediaFormat.KEY_MIME).orEmpty().lowercase()

internal fun MediaFormat.number(key: String): Number? = try {
    if (containsKey(key)) getNumber(key) else null
} catch (_: ClassCastException) {
    null
}

internal fun MediaFormat.int(key: String): Int? = number(key)?.toInt()

internal fun MediaFormat.long(key: String): Long? = number(key)?.toLong()
