package com.mudlej.mjgallery.media.privacy

import android.content.Context
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.media.ExifInterface
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Size
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.channels.FileChannel

internal enum class ImageContainer(val extension: String, val mimeType: String, val strip: ContainerStrip) {
    JPEG("jpg", "image/jpeg", JpegStrip),
    PNG("png", "image/png", PngStrip),
    WEBP("webp", "image/webp", WebpStrip),
    GIF("gif", "image/gif", GifStrip),
    HEIC("heic", "image/heic", HeifStrip),
    HEIF("heif", "image/heif", HeifStrip),
    AVIF("avif", "image/avif", HeifStrip),
    ;

    companion object {
        fun sniff(channel: FileChannel): ImageContainer? {
            if (channel.size() < 16) return null
            val head = channel.readFully(0, 16)
            fun ascii(from: Int, text: String) = text.indices.all { head[from + it] == text[it].code.toByte() }
            return when {
                head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte() && head[2] == 0xFF.toByte() -> JPEG
                head[0] == 0x89.toByte() && ascii(1, "PNG\r\n") -> PNG
                ascii(0, "RIFF") && ascii(8, "WEBP") -> WEBP
                ascii(0, "GIF87a") || ascii(0, "GIF89a") -> GIF
                ascii(4, "ftyp") -> when (String(head, 8, 4, Charsets.US_ASCII)) {
                    "heic", "heix", "heim", "heis" -> HEIC
                    "avif" -> AVIF
                    "mif1", "mif2" -> HEIF
                    else -> null
                }
                else -> null
            }
        }
    }
}

internal class PrivacyRejected(message: String) : IOException(message)

private val descriptiveTags = listOf(
    ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_ALTITUDE,
    ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_DATESTAMP, ExifInterface.TAG_GPS_PROCESSING_METHOD,
    ExifInterface.TAG_DATETIME, ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED,
    ExifInterface.TAG_OFFSET_TIME, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL,
    ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, "BodySerialNumber", "CameraOwnerName", "LensMake", "LensModel",
    "LensSerialNumber", ExifInterface.TAG_ARTIST, ExifInterface.TAG_COPYRIGHT,
    ExifInterface.TAG_USER_COMMENT, ExifInterface.TAG_IMAGE_DESCRIPTION, ExifInterface.TAG_SOFTWARE,
    ExifInterface.TAG_IMAGE_UNIQUE_ID, ExifInterface.TAG_XMP,
)

internal fun verifyCleanImage(output: File, container: ImageContainer): ExifInterface {
    RandomAccessFile(output, "r").use { file ->
        try { container.strip.inspect(file.channel) } catch (failure: StripRejected) {
            throw PrivacyRejected("Structure: ${failure.message}")
        }
    }
    val exif = try { ExifInterface(output.path) } catch (failure: IOException) {
        throw PrivacyRejected("Metadata unreadable: ${failure.message}")
    }
    descriptiveTags.firstOrNull { exif.getAttribute(it) != null }?.let { throw PrivacyRejected("Tag $it remains") }
    if (exif.hasThumbnail()) throw PrivacyRejected("Thumbnail remains")
    if (exif.getLatLong(FloatArray(2))) throw PrivacyRejected("Location remains")
    return exif
}

internal fun verifyCleanUltraHdr(output: File): ExifInterface {
    val xmp = RandomAccessFile(output, "r").use { file ->
        try { UltraHdrJpeg.inspectClean(file.channel) } catch (failure: StripRejected) {
            throw PrivacyRejected("Structure: ${failure.message}")
        }
    }
    val exif = try { ExifInterface(output.path) } catch (failure: IOException) {
        throw PrivacyRejected("Metadata unreadable: ${failure.message}")
    }
    descriptiveTags.firstOrNull { tag -> exif.getAttribute(tag)?.let { tag != ExifInterface.TAG_XMP || it != xmp } == true }
        ?.let { throw PrivacyRejected("Tag $it remains") }
    if (exif.hasThumbnail()) throw PrivacyRejected("Thumbnail remains")
    if (exif.getLatLong(FloatArray(2))) throw PrivacyRejected("Location remains")
    return exif
}

internal class PrivacyVerifier(private val context: Context) {
    fun image(source: Uri, output: File, container: ImageContainer) {
        val exif = verifyCleanImage(output, container)
        val sourceOrientation = try {
            context.contentResolver.openFileDescriptor(source, "r")?.use {
                ExifInterface(it.fileDescriptor).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: throw PrivacyRejected("Source unreadable")
        } catch (failure: IOException) {
            throw PrivacyRejected("Source metadata unreadable: ${failure.message}")
        }
        val orientation = exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        if (normal(orientation) != normal(sourceOrientation)) throw PrivacyRejected("Orientation $orientation differs from $sourceOrientation")
        val expected = header(ImageDecoder.createSource(context.contentResolver, source))
        val actual = header(ImageDecoder.createSource(output))
        if (expected.size != actual.size) throw PrivacyRejected("Size ${actual.size} differs from ${expected.size}")
        if (expected.animated != actual.animated) throw PrivacyRejected("Animation changed")
        val drawable = try {
            ImageDecoder.decodeDrawable(ImageDecoder.createSource(output)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 1024))
            }
        } catch (failure: IOException) {
            throw PrivacyRejected("Decode failed: ${failure.message}")
        }
        if ((drawable is AnimatedImageDrawable) != expected.animated) throw PrivacyRejected("Animation changed")
        (drawable as? android.graphics.drawable.BitmapDrawable)?.bitmap?.recycle()
    }

    fun video(source: Uri, output: File, tracks: VideoTracks, written: List<Pair<String, Int>>, checkActive: () -> Unit) {
        checkActive()
        RandomAccessFile(output, "r").use { file ->
            try {
                if (tracks.container == VideoContainer.WEBM) WebmInspect.inspect(file.channel) else Mp4Inspect.inspect(file.channel)
            } catch (failure: StripRejected) {
                throw PrivacyRejected("Structure: ${failure.message}")
            }
        }
        val expected = describe { it.setDataSource(context, source) }
        checkActive()
        val actual = describe { it.setDataSource(output.path) }
        checkActive()
        if (actual.location != null) throw PrivacyRejected("Location remains")
        if (actual.width != expected.width || actual.height != expected.height || actual.rotation != expected.rotation) {
            throw PrivacyRejected("Geometry changed")
        }
        if (expected.durationMs > 0 && kotlin.math.abs(actual.durationMs - expected.durationMs) > 150) {
            throw PrivacyRejected("Duration ${actual.durationMs} differs from ${expected.durationMs}")
        }
        if (!actual.frame) throw PrivacyRejected("No decodable frame")
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(output.path)
            val mimes = (0 until extractor.trackCount).map { extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty() }
            if (mimes.count { it.startsWith("video/") } != 1 || mimes.count { it.startsWith("audio/") } != tracks.audio ||
                mimes.any { !it.startsWith("video/") && !it.startsWith("audio/") }) {
                throw PrivacyRejected("Tracks $mimes")
            }
            val counts = IntArray(extractor.trackCount)
            (0 until extractor.trackCount).forEach(extractor::selectTrack)
            var read = 0
            while (extractor.sampleTrackIndex >= 0) {
                if (++read % 64 == 0) checkActive()
                counts[extractor.sampleTrackIndex]++
                extractor.advance()
            }
            val found = mimes.zip(counts.toList()).sortedWith(compareBy({ it.first }, { it.second }))
            if (found != written) throw PrivacyRejected("Samples $found differ from written $written")
        } finally {
            extractor.release()
        }
    }

    private fun normal(orientation: Int) = if (orientation == ExifInterface.ORIENTATION_UNDEFINED) ExifInterface.ORIENTATION_NORMAL else orientation

    private data class Header(val size: Size, val animated: Boolean)

    private class HeaderRead(val header: Header) : RuntimeException(null, null, false, false)

    private fun header(source: ImageDecoder.Source): Header = try {
        ImageDecoder.decodeDrawable(source) { _, info, _ -> throw HeaderRead(Header(info.size, info.isAnimated)) }
        throw PrivacyRejected("Header unavailable")
    } catch (read: HeaderRead) {
        read.header
    } catch (failure: IOException) {
        throw PrivacyRejected("Header unreadable: ${failure.message}")
    }

    private data class Video(val width: String?, val height: String?, val rotation: String?, val durationMs: Long,
        val location: String?, val frame: Boolean)

    private fun describe(open: (MediaMetadataRetriever) -> Unit): Video {
        val retriever = MediaMetadataRetriever()
        return try {
            open(retriever)
            fun key(code: Int) = retriever.extractMetadata(code)
            val duration = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val frame = listOf(0L, duration * 500, maxOf(0L, duration * 1000 - 1)).all {
                val scaled = retriever.getScaledFrameAtTime(it, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 64, 64)
                scaled?.recycle()
                scaled != null
            }
            Video(key(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH), key(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT),
                key(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION),
                key(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L,
                key(MediaMetadataRetriever.METADATA_KEY_LOCATION),
                frame)
        } catch (failure: OutOfMemoryError) {
            throw PrivacyRejected("Video unreadable: out of memory")
        } catch (failure: RuntimeException) {
            throw PrivacyRejected("Video unreadable: ${failure.message}")
        } finally {
            runCatching { retriever.release() }
        }
    }
}
