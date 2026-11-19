package com.mudlej.mjgallery.media.edit

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.EncoderUtil
import androidx.media3.transformer.InAppMp4Muxer
import com.mudlej.mjgallery.domain.media.LocationDetails
import com.mudlej.mjgallery.media.details.parseIso6709
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.IOException
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

internal data class VideoMetadata(val createdMs: Long?, val location: LocationDetails.Coordinates?)

@OptIn(UnstableApi::class)
internal class ProbedVideo(
    val facts: VideoFacts,
    val metadata: VideoMetadata,
    val audioSampleRate: Int?,
    val audioChannels: Int?,
    val read: Uri,
    val hdrColor: ColorInfo? = null,
) {
    val source: VideoSource get() = VideoSource(facts.width, facts.height, facts.durationMs, facts.frameDurationMs,
        facts.audioMimeType != null, facts.containerMimeType, VideoExportPlanner.sourceWarnings(facts))
}

internal object VideoContainers {
    private val quickTimeAtoms = setOf("moov", "mdat", "wide", "free", "skip", "pnot")

    fun sniff(head: ByteArray): String? {
        fun ascii(from: Int, length: Int) = if (head.size >= from + length) String(head, from, length, Charsets.ISO_8859_1) else ""
        if (head.size >= 4 && head[0] == 0x1A.toByte() && head[1] == 0x45.toByte() && head[2] == 0xDF.toByte() && head[3] == 0xA3.toByte()) {
            return if (String(head, Charsets.ISO_8859_1).contains("webm")) "video/webm" else "video/x-matroska"
        }
        if (ascii(4, 4) == "ftyp") {
            val brand = ascii(8, 4)
            return when {
                brand == "qt  " -> "video/quicktime"
                brand.startsWith("3gp") || brand.startsWith("3g2") -> "video/3gpp"
                else -> "video/mp4"
            }
        }
        return if (ascii(4, 4) in quickTimeAtoms) "video/quicktime" else null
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
}

@OptIn(UnstableApi::class)
internal object VideoSourceProbe {
    private const val HEAD_BYTES = 64
    private val ISO_CONTAINERS = setOf("video/mp4", "video/quicktime", "video/3gpp")

    fun probe(context: Context, uri: Uri, original: Uri?): ProbedVideo {
        val resolver = context.contentResolver
        val located = original != null && readable(context, original)
        val read = if (located) checkNotNull(original) else uri
        val head = try {
            resolver.openInputStream(read)?.use { input ->
                val bytes = ByteArray(HEAD_BYTES)
                var count = 0
                while (count < bytes.size) {
                    val n = input.read(bytes, count, bytes.size - count)
                    if (n < 0) break
                    count += n
                }
                bytes.copyOf(count)
            } ?: throw Refusal(EditFailure.UNREADABLE)
        } catch (_: FileNotFoundException) {
            throw Refusal(EditFailure.UNREADABLE)
        } catch (_: SecurityException) {
            throw Refusal(EditFailure.UNREADABLE)
        }
        val container = VideoContainers.sniff(head) ?: throw Refusal(EditFailure.UNSUPPORTED)
        val size = try {
            resolver.openFileDescriptor(read, "r")?.use { it.statSize } ?: 0L
        } catch (_: IOException) {
            0L
        }
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        try {
            try {
                extractor.setDataSource(context, read, null)
                retriever.setDataSource(context, read)
            } catch (_: IOException) {
                throw Refusal(EditFailure.UNREADABLE)
            } catch (_: IllegalArgumentException) {
                throw Refusal(EditFailure.UNREADABLE)
            } catch (_: RuntimeException) {
                throw Refusal(EditFailure.UNSUPPORTED)
            }
            if (extractor.drmInitData != null || !extractor.psshInfo.isNullOrEmpty()) throw Refusal(EditFailure.UNSUPPORTED)
            val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            val video = formats.firstOrNull { it.mime().startsWith("video/") } ?: throw Refusal(EditFailure.UNSUPPORTED)
            val audio = formats.firstOrNull { it.mime().startsWith("audio/") }
            fun key(code: Int) = retriever.extractMetadata(code)?.trim()?.takeIf { it.isNotEmpty() }
            val codedWidth = video.int(MediaFormat.KEY_WIDTH) ?: key(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
            val codedHeight = video.int(MediaFormat.KEY_HEIGHT) ?: key(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
            if (codedWidth == null || codedHeight == null || codedWidth <= 0 || codedHeight <= 0) throw Refusal(EditFailure.UNSUPPORTED)
            val rotation = Math.floorMod(video.int(MediaFormat.KEY_ROTATION)
                ?: key(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0, 360)
            if (rotation % 90 != 0) throw Refusal(EditFailure.UNSUPPORTED)
            val parWidth = video.int(MediaFormat.KEY_PIXEL_ASPECT_RATIO_WIDTH)
            val parHeight = video.int(MediaFormat.KEY_PIXEL_ASPECT_RATIO_HEIGHT)
            if (parWidth != null && parHeight != null && parWidth != parHeight) throw Refusal(EditFailure.UNSUPPORTED)
            val videoDurationUs = video.long(MediaFormat.KEY_DURATION) ?: 0L
            val durationMs = key(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
                ?: (formats.maxOfOrNull { it.long(MediaFormat.KEY_DURATION) ?: 0L } ?: 0L) / 1000
            if (durationMs <= 0) throw Refusal(EditFailure.UNSUPPORTED)
            val frameRate = video.number(MediaFormat.KEY_FRAME_RATE)?.toDouble()?.takeIf { it > 0.0 && it.isFinite() }
                ?: key(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()?.takeIf { it > 0 }
                    ?.let { it * 1_000_000.0 / (videoDurationUs.takeIf { d -> d > 0 } ?: (durationMs * 1000)) }
                ?: 0.0
            val audioBitrate = audio?.long(MediaFormat.KEY_BIT_RATE) ?: 0L
            val bitrate = video.long(MediaFormat.KEY_BIT_RATE)?.takeIf { it > 0 }
                ?: key(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.minus(audioBitrate)?.takeIf { it > 0 } ?: 0L
            val videoMime = video.mime()
            val transfer = video.int(MediaFormat.KEY_COLOR_TRANSFER)
            val hdr = transfer == C.COLOR_TRANSFER_ST2084 || transfer == C.COLOR_TRANSFER_HLG ||
                videoMime.equals("video/dolby-vision", ignoreCase = true)
            val colorInfo = if (hdr) ColorInfo.Builder()
                .setColorSpace(video.int(MediaFormat.KEY_COLOR_STANDARD) ?: C.COLOR_SPACE_BT2020)
                .setColorRange(video.int(MediaFormat.KEY_COLOR_RANGE) ?: C.COLOR_RANGE_LIMITED)
                .setColorTransfer(transfer ?: C.COLOR_TRANSFER_HLG)
                .build() else null
            val location = if (located) location(context, read, container, key(MediaMetadataRetriever.METADATA_KEY_LOCATION)) else null
            val muxer = InAppMp4Muxer.Factory()
            val audioMime = audio?.mime()
            val swapped = rotation % 180 != 0
            val facts = VideoFacts(
                containerMimeType = container,
                videoMimeType = videoMime,
                audioMimeType = audioMime,
                width = if (swapped) codedHeight else codedWidth,
                height = if (swapped) codedWidth else codedHeight,
                codedWidth = codedWidth,
                codedHeight = codedHeight,
                rotation = rotation,
                durationMs = durationMs,
                videoDurationUs = videoDurationUs,
                frameRate = frameRate,
                videoBitrate = bitrate,
                hdr = hdr,
                hdrEncoderAvailable = colorInfo != null && EncoderUtil.getSupportedEncodersForHdrEditing(videoMime, colorInfo).isNotEmpty(),
                videoEncoderAvailable = EncoderUtil.getSupportedEncoders(videoMime).isNotEmpty(),
                audioEncoderAvailable = audioMime != null && EncoderUtil.getSupportedEncoders(audioMime).isNotEmpty(),
                videoMuxable = videoMime in muxer.getSupportedSampleMimeTypes(C.TRACK_TYPE_VIDEO),
                audioMuxable = audioMime == null || audioMime in muxer.getSupportedSampleMimeTypes(C.TRACK_TYPE_AUDIO),
                locationReadable = located && location !is ContainerLocation.Unparsed,
                sizeBytes = size,
                extraTracks = formats.size > 1 + (if (audio == null) 0 else 1),
            )
            val metadata = VideoMetadata(VideoContainers.date(key(MediaMetadataRetriever.METADATA_KEY_DATE)),
                (location as? ContainerLocation.Found)?.coordinates)
            return ProbedVideo(facts, metadata, audio?.int(MediaFormat.KEY_SAMPLE_RATE), audio?.int(MediaFormat.KEY_CHANNEL_COUNT), read, colorInfo)
        } finally {
            runCatching { extractor.release() }
            runCatching { retriever.release() }
        }
    }

    private fun location(context: Context, uri: Uri, container: String, retrieved: String?): ContainerLocation {
        if (retrieved != null) return parseIso6709(retrieved)?.let { ContainerLocation.Found(it) } ?: ContainerLocation.Unparsed
        if (container !in ISO_CONTAINERS) return ContainerLocation.Absent
        return try {
            context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                FileInputStream(descriptor.fileDescriptor).channel.use(VideoLocationBoxes::read)
            } ?: ContainerLocation.Unparsed
        } catch (_: IOException) {
            ContainerLocation.Unparsed
        } catch (_: SecurityException) {
            ContainerLocation.Unparsed
        }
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
