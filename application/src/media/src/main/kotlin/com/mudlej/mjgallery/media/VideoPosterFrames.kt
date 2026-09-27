package com.mudlej.mjgallery.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import coil3.Extras
import coil3.disk.DiskCache
import coil3.video.preferVideoFrameEmbeddedThumbnail
import coil3.video.videoFrameMicros
import coil3.video.videoFrameOption
import com.mudlej.mjgallery.domain.media.MediaKey
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.FileNotFoundException
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import okio.buffer

internal const val PREVIEW_TRANSFORM_VIDEO_POSTER = "center-crop-poster-v2"
private const val POSTER_WINDOW_US = 30_000_000L
private const val POSTER_MIN_DURATION_US = 1_000_000L
internal const val POSTER_SAMPLE_PX = 64
private val POSTER_CANDIDATES = doubleArrayOf(0.10, 0.25, 0.50)

internal data class PosterFrameScore(val meanLuma: Double, val contrast: Double, val sharpness: Double) {
    val acceptable get() = meanLuma in 24.0..232.0 && contrast >= 12.0 && sharpness >= 3.0
    val value get() = contrast + 2 * sharpness - maxOf(0.0, 24.0 - meanLuma) - maxOf(0.0, meanLuma - 232.0)
}

internal fun posterCandidateMicros(durationUs: Long): List<Long> =
    if (durationUs < POSTER_MIN_DURATION_US) emptyList()
    else POSTER_CANDIDATES.map { (minOf(durationUs, POSTER_WINDOW_US) * it).toLong() }

internal fun <T> choosePoster(candidates: List<Long>, decode: (Long) -> Pair<T, PosterFrameScore>?, release: (T) -> Unit): Pair<Long, T>? {
    var best: Triple<Long, T, PosterFrameScore>? = null
    for (micros in candidates) {
        val (frame, score) = decode(micros) ?: continue
        if (score.acceptable) {
            best?.let { release(it.second) }
            return micros to frame
        }
        if (best == null || score.value > best.third.value) {
            best?.let { release(it.second) }
            best = Triple(micros, frame, score)
        } else release(frame)
    }
    return best?.let { it.first to it.second }
}

internal fun posterLumaGrid(width: Int, height: Int, pixels: IntArray, side: Int = POSTER_SAMPLE_PX): DoubleArray {
    val sums = DoubleArray(side * side)
    val counts = IntArray(side * side)
    for (y in 0 until height) {
        val row = y * side / height * side
        for (x in 0 until width) {
            val color = pixels[y * width + x]
            val cell = row + x * side / width
            sums[cell] += 0.299 * (color shr 16 and 0xff) + 0.587 * (color shr 8 and 0xff) + 0.114 * (color and 0xff)
            counts[cell]++
        }
    }
    return DoubleArray(side * side) { index ->
        if (counts[index] > 0) sums[index] / counts[index]
        else pixels[index / side * height / side * width + index % side * width / side].let {
            0.299 * (it shr 16 and 0xff) + 0.587 * (it shr 8 and 0xff) + 0.114 * (it and 0xff)
        }
    }
}

internal fun posterFrameScore(luma: DoubleArray, side: Int = POSTER_SAMPLE_PX): PosterFrameScore {
    val mean = luma.average()
    val contrast = sqrt(luma.sumOf { (it - mean) * (it - mean) } / luma.size)
    var edges = 0.0
    for (y in 0 until side - 1) for (x in 0 until side - 1) {
        val here = luma[y * side + x]
        edges += abs(luma[y * side + x + 1] - here) + abs(luma[(y + 1) * side + x] - here)
    }
    return PosterFrameScore(mean, contrast, edges / ((side - 1) * (side - 1)))
}

internal class PosterFrame(val micros: Long, val bitmap: Bitmap, val sampled: Boolean)

private fun argb() = MediaMetadataRetriever.BitmapParams().apply { setPreferredConfig(Bitmap.Config.ARGB_8888) }

internal fun posterFrameMissing(hasVideo: String?): IOException =
    if (hasVideo == "yes") IOException("Video frame temporarily unavailable") else PreviewUnreadable()

internal fun exactPosterBitmap(bitmap: Bitmap, width: Int, height: Int): Bitmap {
    if (bitmap.width == width && bitmap.height == height && bitmap.config == Bitmap.Config.ARGB_8888) return bitmap
    val software = if (bitmap.config == Bitmap.Config.ARGB_8888) bitmap else bitmap.copy(Bitmap.Config.ARGB_8888, false)
    val scaled = if (software.width == width && software.height == height) software
        else Bitmap.createScaledBitmap(software, width, height, true)
    for (intermediate in setOf(bitmap, software)) if (intermediate !== scaled) intermediate.recycle()
    return scaled
}

@Singleton
internal class VideoPosterFrames @Inject constructor(@ApplicationContext private val context: Context) {
    private val chosen = object : LinkedHashMap<String, Long>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?) = size > 2_048
    }

    @Synchronized fun known(key: MediaKey, generationModified: Long, size: Long): Long? = chosen[recordKey(key, generationModified, size)]

    fun frame(key: MediaKey, generationModified: Long, size: Long, uri: Uri, cache: DiskCache?,
        width: Int, height: Int, fill: Boolean, cancelled: () -> Boolean = { false }): PosterFrame {
        val record = recordKey(key, generationModified, size)
        val known = synchronized(this) { chosen[record] } ?: read(cache, record)
        val descriptor = try {
            context.contentResolver.openFileDescriptor(uri, "r")
        } catch (failure: FileNotFoundException) {
            throw IOException("Video poster source unavailable", failure)
        } ?: throw IOException("Video poster source unavailable")
        val retriever = MediaMetadataRetriever()
        try {
            try {
                retriever.setDataSource(descriptor.fileDescriptor)
            } catch (failure: RuntimeException) {
                throw PreviewUnreadable(failure)
            }
            val (sourceWidth, sourceHeight) = videoSize(retriever)
            val multiplier = if (sourceWidth <= 0 || sourceHeight <= 0) 1.0 else scale(sourceWidth, sourceHeight, width, height, fill)
            val targetWidth = (sourceWidth * multiplier).roundToInt().coerceAtLeast(1)
            val targetHeight = (sourceHeight * multiplier).roundToInt().coerceAtLeast(1)
            val sampled = multiplier < 1.0
            if (known == null || known == 0L) retriever.embeddedPicture?.let { embedded(it, width, height, fill) }?.let {
                remember(cache, record, known, 0L)
                return it
            }
            fun at(micros: Long): Bitmap? {
                if (cancelled()) throw CancellationException("Video poster no longer needed")
                return try {
                    val frame = if (sourceWidth > 0 && sourceHeight > 0) {
                        retriever.getScaledFrameAtTime(micros, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, targetWidth, targetHeight, argb())
                    } else retriever.getFrameAtTime(micros, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, argb())
                    frame?.let { exactPosterBitmap(it, if (sourceWidth > 0) targetWidth else it.width, if (sourceHeight > 0) targetHeight else it.height) }
                } catch (_: RuntimeException) {
                    null
                }
            }
            fun missing() = posterFrameMissing(retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
            if (known != null) return PosterFrame(known, at(known) ?: throw missing(), sampled)
            val durationUs = (retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1_000L
            val (micros, bitmap) = choosePoster(posterCandidateMicros(durationUs), { micros -> at(micros)?.let { it to score(it) } }, Bitmap::recycle)
                ?: (0L to (at(0L) ?: throw missing()))
            remember(cache, record, null, micros)
            return PosterFrame(micros, bitmap, sampled)
        } finally {
            retriever.release()
            descriptor.close()
        }
    }

    private fun remember(cache: DiskCache?, record: String, known: Long?, micros: Long) {
        if (known != micros) write(cache, record, micros)
        synchronized(this) { chosen[record] = micros }
    }

    private fun scale(sourceWidth: Int, sourceHeight: Int, width: Int, height: Int, fill: Boolean): Double {
        val horizontal = width.toDouble() / sourceWidth
        val vertical = height.toDouble() / sourceHeight
        return if (fill) maxOf(horizontal, vertical) else minOf(horizontal, vertical)
    }

    private fun videoSize(retriever: MediaMetadataRetriever): Pair<Int, Int> {
        fun int(key: Int) = retriever.extractMetadata(key)?.toIntOrNull() ?: 0
        val width = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
        val height = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
        val rotation = int(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
        return if (rotation % 180 == 0) width to height else height to width
    }

    private fun embedded(bytes: ByteArray, width: Int, height: Int, fill: Boolean): PosterFrame? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val multiplier = scale(bounds.outWidth, bounds.outHeight, width, height, fill)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= bounds.outWidth * multiplier &&
            bounds.outHeight / (sample * 2) >= bounds.outHeight * multiplier) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val target = exactPosterBitmap(bitmap, (bounds.outWidth * multiplier).roundToInt().coerceAtLeast(1),
            (bounds.outHeight * multiplier).roundToInt().coerceAtLeast(1))
        return PosterFrame(0L, target, multiplier < 1.0)
    }

    private fun score(bitmap: Bitmap): PosterFrameScore {
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return posterFrameScore(posterLumaGrid(bitmap.width, bitmap.height, pixels))
    }

    private fun read(cache: DiskCache?, record: String): Long? = try {
        cache?.openSnapshot(record)?.use { snapshot ->
            cache.fileSystem.source(snapshot.data).buffer().use { it.readLong() }
        }
    } catch (_: IOException) {
        null
    }

    private fun write(cache: DiskCache?, record: String, micros: Long) {
        val editor = cache?.openEditor(record) ?: return
        try {
            cache.fileSystem.sink(editor.metadata).buffer().use { }
            cache.fileSystem.sink(editor.data).buffer().use { it.writeLong(micros) }
            editor.commit()
        } catch (_: IOException) {
            editor.abort()
        }
    }

    private fun recordKey(key: MediaKey, generationModified: Long, size: Long) =
        "mj-video-poster|$PREVIEW_TRANSFORM_VIDEO_POSTER|${key.volumeName.length}:${key.volumeName}|${key.mediaStoreId}|$generationModified|$size"
}

internal fun Extras.withVideoPoster(micros: Long): Extras = newBuilder()
    .set(Extras.Key.videoFrameMicros, micros)
    .set(Extras.Key.videoFrameOption, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
    .set(Extras.Key.preferVideoFrameEmbeddedThumbnail, true)
    .build()
