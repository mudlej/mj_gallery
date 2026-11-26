package com.mudlej.mjgallery.media.edit

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import com.mudlej.mjgallery.media.privacy.EXIF_PREFIX
import com.mudlej.mjgallery.media.privacy.JpegStrip
import com.mudlej.mjgallery.media.privacy.UltraHdrJpeg
import com.mudlej.mjgallery.media.privacy.copyRange
import com.mudlej.mjgallery.media.privacy.startsWith
import java.io.File
import java.io.FileInputStream
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.UUID
import androidx.exifinterface.media.ExifInterface as X

internal class SourceMetadata(val exif: X?, val located: Boolean, val xmp: String?) {
    val captured: String? get() = exif?.getAttribute(X.TAG_DATETIME_ORIGINAL)?.takeIf { it.isNotBlank() }
    val capturedOffset: String? get() = exif?.getAttribute(X.TAG_OFFSET_TIME_ORIGINAL)?.takeIf { it.isNotBlank() }
}

internal object EditMetadata {
    val copiedTags: List<String> = listOf(
        X.TAG_X_RESOLUTION, X.TAG_Y_RESOLUTION, X.TAG_RESOLUTION_UNIT, X.TAG_DATETIME, X.TAG_IMAGE_DESCRIPTION, X.TAG_MAKE,
        X.TAG_MODEL, X.TAG_SOFTWARE, X.TAG_ARTIST, X.TAG_COPYRIGHT, X.TAG_EXIF_VERSION, X.TAG_FLASHPIX_VERSION,
        X.TAG_COLOR_SPACE, X.TAG_USER_COMMENT, X.TAG_RELATED_SOUND_FILE, X.TAG_DATETIME_ORIGINAL, X.TAG_DATETIME_DIGITIZED,
        X.TAG_OFFSET_TIME, X.TAG_OFFSET_TIME_ORIGINAL, X.TAG_OFFSET_TIME_DIGITIZED, X.TAG_SUBSEC_TIME,
        X.TAG_SUBSEC_TIME_ORIGINAL, X.TAG_SUBSEC_TIME_DIGITIZED, X.TAG_EXPOSURE_TIME, X.TAG_F_NUMBER, X.TAG_EXPOSURE_PROGRAM,
        X.TAG_SPECTRAL_SENSITIVITY, X.TAG_ISO_SPEED_RATINGS, X.TAG_PHOTOGRAPHIC_SENSITIVITY, X.TAG_OECF,
        X.TAG_SENSITIVITY_TYPE, X.TAG_STANDARD_OUTPUT_SENSITIVITY, X.TAG_RECOMMENDED_EXPOSURE_INDEX, X.TAG_ISO_SPEED,
        X.TAG_ISO_SPEED_LATITUDE_YYY, X.TAG_ISO_SPEED_LATITUDE_ZZZ, X.TAG_SHUTTER_SPEED_VALUE, X.TAG_APERTURE_VALUE,
        X.TAG_BRIGHTNESS_VALUE, X.TAG_EXPOSURE_BIAS_VALUE, X.TAG_MAX_APERTURE_VALUE, X.TAG_SUBJECT_DISTANCE,
        X.TAG_METERING_MODE, X.TAG_LIGHT_SOURCE, X.TAG_FLASH, X.TAG_FOCAL_LENGTH, X.TAG_FLASH_ENERGY,
        X.TAG_SPATIAL_FREQUENCY_RESPONSE, X.TAG_FOCAL_PLANE_X_RESOLUTION, X.TAG_FOCAL_PLANE_Y_RESOLUTION,
        X.TAG_FOCAL_PLANE_RESOLUTION_UNIT, X.TAG_EXPOSURE_INDEX, X.TAG_SENSING_METHOD, X.TAG_FILE_SOURCE, X.TAG_SCENE_TYPE,
        X.TAG_CFA_PATTERN, X.TAG_CUSTOM_RENDERED, X.TAG_EXPOSURE_MODE, X.TAG_WHITE_BALANCE, X.TAG_DIGITAL_ZOOM_RATIO,
        X.TAG_FOCAL_LENGTH_IN_35MM_FILM, X.TAG_SCENE_CAPTURE_TYPE, X.TAG_GAIN_CONTROL, X.TAG_CONTRAST, X.TAG_SATURATION,
        X.TAG_SHARPNESS, X.TAG_DEVICE_SETTING_DESCRIPTION, X.TAG_SUBJECT_DISTANCE_RANGE, X.TAG_IMAGE_UNIQUE_ID,
        X.TAG_CAMERA_OWNER_NAME, X.TAG_BODY_SERIAL_NUMBER, X.TAG_LENS_SPECIFICATION, X.TAG_LENS_MAKE, X.TAG_LENS_MODEL,
        X.TAG_LENS_SERIAL_NUMBER, X.TAG_GPS_VERSION_ID, X.TAG_GPS_LATITUDE_REF, X.TAG_GPS_LATITUDE, X.TAG_GPS_LONGITUDE_REF,
        X.TAG_GPS_LONGITUDE, X.TAG_GPS_ALTITUDE_REF, X.TAG_GPS_ALTITUDE, X.TAG_GPS_TIMESTAMP, X.TAG_GPS_SATELLITES,
        X.TAG_GPS_STATUS, X.TAG_GPS_MEASURE_MODE, X.TAG_GPS_DOP, X.TAG_GPS_SPEED_REF, X.TAG_GPS_SPEED, X.TAG_GPS_TRACK_REF,
        X.TAG_GPS_TRACK, X.TAG_GPS_IMG_DIRECTION_REF, X.TAG_GPS_IMG_DIRECTION, X.TAG_GPS_MAP_DATUM,
        X.TAG_GPS_DEST_LATITUDE_REF, X.TAG_GPS_DEST_LATITUDE, X.TAG_GPS_DEST_LONGITUDE_REF, X.TAG_GPS_DEST_LONGITUDE,
        X.TAG_GPS_DEST_BEARING_REF, X.TAG_GPS_DEST_BEARING, X.TAG_GPS_DEST_DISTANCE_REF, X.TAG_GPS_DEST_DISTANCE,
        X.TAG_GPS_PROCESSING_METHOD, X.TAG_GPS_AREA_INFORMATION, X.TAG_GPS_DATESTAMP, X.TAG_GPS_DIFFERENTIAL,
        X.TAG_GPS_H_POSITIONING_ERROR, X.TAG_INTEROPERABILITY_INDEX,
    )

    private const val HEAD_SCAN_BYTES = 1 shl 20
    private const val CARRIER_SIZE = 8
    private val loadDefaults = copiedTags + listOf(X.TAG_IMAGE_WIDTH, X.TAG_IMAGE_LENGTH)

    fun present(exif: X, tag: String): Boolean = try {
        exif.getAttributeRange(tag)?.let { it[0] >= 0 } == true
    } catch (_: IllegalStateException) {
        false
    }

    fun read(resolver: ContentResolver, source: Uri, original: Uri?): SourceMetadata {
        if (original != null) exif(resolver, original)?.let { return SourceMetadata(it, true, xmp(it)) }
        val exif = exif(resolver, source)
        return SourceMetadata(exif, false, exif?.let(::xmp))
    }

    fun warnings(resolver: ContentResolver, source: Uri, metadata: SourceMetadata, hdrKept: Boolean = false): Set<EditWarning> {
        val head = head(resolver, source)
        val text = buildString {
            metadata.xmp?.let(::append)
            append(head)
        }
        val xmp = metadata.xmp != null || text.contains("<x:xmpmeta") || text.contains("http://ns.adobe.com/xap/1.0/")
        return buildSet {
            if (if (hdrKept) !onlyGainMapXmp(resolver, source, head) else xmp) add(EditWarning.EXTRA_METADATA_NOT_KEPT)
            if (!hdrKept && text.contains("hdrgm:")) add(EditWarning.HDR_NOT_KEPT)
            if (text.contains("MotionPhoto") || text.contains("MicroVideo")) add(EditWarning.MOTION_NOT_KEPT)
            if (!metadata.located) add(EditWarning.LOCATION_NOT_READABLE)
        }
    }

    fun inferredOffset(metadata: SourceMetadata, dateTaken: Long?): String? =
        if (metadata.capturedOffset != null) null else CaptureOffset.infer(metadata.captured, dateTaken)

    fun write(target: File, metadata: SourceMetadata, width: Int, height: Int, offset: String?) {
        val out = X(target)
        loadDefaults.forEach { out.setAttribute(it, null) }
        metadata.exif?.let { source ->
            copiedTags.forEach { tag ->
                if (!metadata.located && tag.startsWith("GPS")) return@forEach
                if (present(source, tag)) source.getAttribute(tag)?.let { out.setAttribute(tag, it) }
            }
        }
        offset?.let { out.setAttribute(X.TAG_OFFSET_TIME_ORIGINAL, it) }
        out.setAttribute(X.TAG_ORIENTATION, X.ORIENTATION_NORMAL.toString())
        out.setAttribute(X.TAG_PIXEL_X_DIMENSION, width.toString())
        out.setAttribute(X.TAG_PIXEL_Y_DIMENSION, height.toString())
        out.saveAttributes()
        RandomAccessFile(target, "rw").use { it.fd.sync() }
    }

    fun writeKeepingGainMap(target: File, metadata: SourceMetadata, width: Int, height: Int, offset: String?) {
        val primary = File(target.parentFile, target.name + ".primary.jpg")
        try {
            RandomAccessFile(target, "r").use { input ->
                val end = JpegStrip.segments(input.channel).last().end
                RandomAccessFile(primary, "rw").use { input.channel.copyRange(it.channel, 0, end) }
            }
            write(primary, metadata, width, height, offset)
            val exif = RandomAccessFile(primary, "r").use { file ->
                JpegStrip.segments(file.channel).asSequence().filter { it.marker == 0xE1 }.map { JpegStrip.payload(file.channel, it) }
                    .firstOrNull { it.startsWith(EXIF_PREFIX) }
            } ?: throw IOException("No EXIF written")
            UltraHdrJpeg.replaceExif(target, exif)
            RandomAccessFile(target, "rw").use { it.fd.sync() }
        } finally {
            primary.delete()
        }
    }

    fun block(directory: File, metadata: SourceMetadata, width: Int, height: Int, offset: String?): ByteArray {
        val carrier = File(directory, "exif-${UUID.randomUUID()}.jpg")
        try {
            val bitmap = Bitmap.createBitmap(CARRIER_SIZE, CARRIER_SIZE, Bitmap.Config.ARGB_8888)
            try {
                FileOutputStream(carrier).use { if (!bitmap.compress(Bitmap.CompressFormat.JPEG, 50, it)) throw IOException("No carrier") }
            } finally {
                bitmap.recycle()
            }
            write(carrier, metadata, width, height, offset)
            return RandomAccessFile(carrier, "r").use { file ->
                JpegStrip.segments(file.channel).asSequence().filter { it.marker == 0xE1 }.map { JpegStrip.payload(file.channel, it) }
                    .firstOrNull { it.startsWith(EXIF_PREFIX) }
            } ?: throw IOException("No EXIF written")
        } finally {
            carrier.delete()
        }
    }

    private fun onlyGainMapXmp(resolver: ContentResolver, uri: Uri, head: String): Boolean = try {
        resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).channel.use { UltraHdrJpeg.onlyGainMapXmp(it, head) }
        } == true
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun exif(resolver: ContentResolver, uri: Uri): X? = try {
        resolver.openFileDescriptor(uri, "r")?.use { X(it.fileDescriptor) }
    } catch (_: FileNotFoundException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: UnsupportedOperationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IOException) {
        null
    }

    private fun xmp(exif: X): String? = exif.getAttributeBytes(X.TAG_XMP)?.takeIf { it.isNotEmpty() }?.toString(Charsets.ISO_8859_1)

    private fun head(resolver: ContentResolver, uri: Uri): String = try {
        resolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).use { input ->
                val bytes = ByteArray(HEAD_SCAN_BYTES)
                var read = 0
                while (read < bytes.size) {
                    val count = input.read(bytes, read, bytes.size - read)
                    if (count < 0) break
                    read += count
                }
                String(bytes, 0, read, Charsets.ISO_8859_1)
            }
        }.orEmpty()
    } catch (_: IOException) {
        ""
    } catch (_: SecurityException) {
        ""
    }
}
