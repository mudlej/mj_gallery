package com.mudlej.mjgallery.media.edit

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import com.mudlej.mjgallery.media.details.parseIso6709
import java.io.FileInputStream

internal data class LegacyFacts(
    val container: String,
    val videoMimeType: String,
    val audioMimeType: String?,
    val width: Int,
    val height: Int,
    val rotation: Int,
    val durationMs: Long,
    val videoDurationUs: Long,
    val frameRate: Double,
    val videoBitrate: Long,
    val hdr: Boolean,
    val audioSampleRate: Int?,
    val audioChannels: Int?,
    val extraTracks: Boolean,
    val createdMs: Long?,
    val location: ContainerLocation,
)

@OptIn(UnstableApi::class)
internal object LegacyVideoSourceProbe {
    private val quickTimeAtoms = setOf("moov", "mdat", "wide", "free", "skip", "pnot")
    private val isoContainers = setOf("video/mp4", "video/quicktime", "video/3gpp")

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

    fun probe(context: Context, uri: Uri): LegacyFacts? {
        val head = context.contentResolver.openInputStream(uri)?.use { input -> ByteArray(64).let { it.copyOf(input.read(it).coerceAtLeast(0)) } }
            ?: return null
        val container = sniff(head) ?: return null
        val extractor = MediaExtractor()
        val retriever = MediaMetadataRetriever()
        try {
            try {
                extractor.setDataSource(context, uri, null)
                retriever.setDataSource(context, uri)
            } catch (_: Exception) {
                return null
            }
            val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
            val video = formats.firstOrNull { it.mime().startsWith("video/") } ?: return null
            val audio = formats.firstOrNull { it.mime().startsWith("audio/") }
            fun key(code: Int) = retriever.extractMetadata(code)?.trim()?.takeIf { it.isNotEmpty() }
            val codedWidth = video.int(MediaFormat.KEY_WIDTH) ?: key(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: return null
            val codedHeight = video.int(MediaFormat.KEY_HEIGHT) ?: key(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: return null
            val rotation = Math.floorMod(video.int(MediaFormat.KEY_ROTATION)
                ?: key(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0, 360)
            val videoDurationUs = video.long(MediaFormat.KEY_DURATION) ?: 0L
            val durationMs = key(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.takeIf { it > 0 }
                ?: (formats.maxOfOrNull { it.long(MediaFormat.KEY_DURATION) ?: 0L } ?: 0L) / 1000
            val frameRate = video.number(MediaFormat.KEY_FRAME_RATE)?.toDouble()?.takeIf { it > 0.0 && it.isFinite() }
                ?: key(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()?.takeIf { it > 0 }
                    ?.let { it * 1_000_000.0 / (videoDurationUs.takeIf { d -> d > 0 } ?: (durationMs * 1000)) }
                ?: 0.0
            val audioBitrate = audio?.long(MediaFormat.KEY_BIT_RATE) ?: 0L
            val bitrate = video.long(MediaFormat.KEY_BIT_RATE)?.takeIf { it > 0 }
                ?: key(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.minus(audioBitrate)?.takeIf { it > 0 } ?: 0L
            val transfer = video.int(MediaFormat.KEY_COLOR_TRANSFER)
            val hdr = transfer == C.COLOR_TRANSFER_ST2084 || transfer == C.COLOR_TRANSFER_HLG ||
                video.mime().equals("video/dolby-vision", ignoreCase = true)
            val retrieved = key(MediaMetadataRetriever.METADATA_KEY_LOCATION)
            val location = when {
                retrieved != null -> parseIso6709(retrieved)?.let { ContainerLocation.Found(it) } ?: ContainerLocation.Unparsed
                container !in isoContainers -> ContainerLocation.Absent
                else -> context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
                    FileInputStream(descriptor.fileDescriptor).channel.use(VideoLocationBoxes::read)
                } ?: ContainerLocation.Unparsed
            }
            val swapped = rotation % 180 != 0
            return LegacyFacts(container, video.mime(), audio?.mime(), if (swapped) codedHeight else codedWidth,
                if (swapped) codedWidth else codedHeight, rotation, durationMs, videoDurationUs, frameRate, bitrate, hdr,
                audio?.int(MediaFormat.KEY_SAMPLE_RATE), audio?.int(MediaFormat.KEY_CHANNEL_COUNT),
                formats.size > 1 + (if (audio == null) 0 else 1), VideoContainers.date(key(MediaMetadataRetriever.METADATA_KEY_DATE)), location)
        } finally {
            runCatching { extractor.release() }
            runCatching { retriever.release() }
        }
    }
}
