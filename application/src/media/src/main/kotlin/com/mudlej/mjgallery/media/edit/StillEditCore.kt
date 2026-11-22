package com.mudlej.mjgallery.media.edit

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.media.privacy.ImageContainer
import com.mudlej.mjgallery.media.privacy.verifyCleanImage
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.exifinterface.media.ExifInterface as X

@OptIn(ExperimentalCoroutinesApi::class)
internal class StillEditCore(private val context: Context) {
    private val resolver = context.contentResolver
    private val exports: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val staging: File by lazy {
        File(context.noBackupFilesDir, STAGING).apply {
            deleteRecursively()
            mkdirs()
        }
    }

    suspend fun open(uri: Uri, original: Uri?, maxWidth: Int, maxHeight: Int): Either<EditError, StillEditSession> =
        withContext(Dispatchers.IO) {
            guarded(EditFailure.UNREADABLE) {
                val (format, output) = format(uri)
                val metadata = EditMetadata.read(resolver, uri, original)
                currentCoroutineContext().ensureActive()
                val decoded = StillDecoder.decode(resolver, uri, max(1, maxWidth), max(1, maxHeight))
                session(decoded, inspect(format, output, metadata, decoded, uri))
            }
        }

    suspend fun export(uri: Uri, original: Uri?, recipe: EditRecipe, dateTaken: Long? = null,
        policy: EditMetadataPolicy = EditMetadataPolicy.KEEP, recheck: suspend () -> EditError? = { null }): Either<EditError, StagedEdit> =
        withContext(exports) {
            recheck()?.let { return@withContext it.left() }
            var target: File? = null
            var kept = false
            try {
                guarded(EditFailure.UNREADABLE) {
                    val (_, output) = format(uri)
                    val metadata = EditMetadata.read(resolver, uri, original)
                    val file = File(staging, "edit-${UUID.randomUUID()}.${output.extension}").also { target = it }
                    val size = render(uri, recipe, output, file)
                    currentCoroutineContext().ensureActive()
                    if (policy == EditMetadataPolicy.KEEP) {
                        val offset = EditMetadata.inferredOffset(metadata, dateTaken)
                        phase(EditFailure.ENCODE_FAILED) { EditMetadata.write(file, metadata, size.width, size.height, offset) }
                        phase(EditFailure.VERIFY_FAILED) { verify(file, output, size, metadata, offset?.let { dateTaken }) }
                    } else phase(EditFailure.VERIFY_FAILED) { verifyClean(file, output, size) }
                    val staged = StagedEdit(file, output.mimeType, output.extension, size.width, size.height, file.length(),
                        phase(EditFailure.VERIFY_FAILED) { sha256(file) }, policy)
                    recheck()?.let { throw Refusal(it) }
                    kept = true
                    staged
                }
            } finally {
                if (!kept) target?.delete()
            }
        }

    fun discard(file: File) {
        if (file.parentFile == staging) file.delete()
    }

    private fun format(uri: Uri): Pair<StillFormat, StillOutput> {
        val format = StillFormat.probe(resolver, uri) ?: throw Refusal(EditFailure.UNSUPPORTED)
        if (format.animated) throw Refusal(EditFailure.UNSUPPORTED)
        return format to (format.output ?: throw Refusal(EditFailure.UNSUPPORTED))
    }

    private fun inspect(format: StillFormat, output: StillOutput, metadata: SourceMetadata, decoded: DecodedStill, uri: Uri): StillSource {
        val warnings = EditMetadata.warnings(resolver, uri, metadata).toMutableSet()
        if (format.converted) warnings += EditWarning.FORMAT_CONVERSION
        if (decoded.gainMap) warnings += EditWarning.HDR_NOT_KEPT
        if (decoded.depthReduced) warnings += EditWarning.DEPTH_REDUCED
        return StillSource(decoded.uprightWidth, decoded.uprightHeight, format.container.mimeType, output.mimeType, output.extension, warnings)
    }

    private fun session(decoded: DecodedStill, source: StillSource): StillEditSession {
        val bitmap = decoded.bitmap
        val width = bitmap.width
        val height = bitmap.height
        val pixels = IntArray(width * height)
        try {
            StillDecoder.relabel(bitmap, StillDecoder.srgb())
            bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
            val original = if (bitmap.isPremultiplied) bitmap else {
                Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, bitmap.hasAlpha(), StillDecoder.srgb()).also {
                    it.setPixels(pixels, 0, width, 0, 0, width, height)
                    bitmap.recycle()
                }
            }
            StillDecoder.relabel(original, decoded.colorSpace)
            return StillPreviewSession(source, original, pixels, width, height, decoded.colorSpace)
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }

    private suspend fun render(uri: Uri, recipe: EditRecipe, output: StillOutput, file: File): PixelSize {
        var outSize = PixelSize(0, 0)
        val decoded = StillDecoder.decode(resolver, uri) { width, height ->
            val crop = recipe.crop
            if (crop.left < 0 || crop.top < 0 || crop.right > width || crop.bottom > height || crop.width <= 0 || crop.height <= 0) {
                throw Refusal(EditFailure.SOURCE_CHANGED)
            }
            outSize = EditGeometry.displaySize(crop.width, crop.height, recipe.orientation)
            val inPlace = crop.isFull(width, height) && recipe.orientation.isIdentity
            preflight(width.toLong() * height, outSize.width.toLong() * outSize.height, inPlace)
        }
        val source = decoded.bitmap
        val inPlace = recipe.crop.isFull(source.width, source.height) && recipe.orientation.isIdentity
        var target: Bitmap? = null
        try {
            if (decoded.uprightWidth != source.width || decoded.uprightHeight != source.height) throw Refusal(EditFailure.SOURCE_CHANGED)
            StillDecoder.relabel(source, StillDecoder.srgb())
            val out = if (inPlace) source else Bitmap.createBitmap(outSize.width, outSize.height, Bitmap.Config.ARGB_8888, source.hasAlpha(),
                StillDecoder.srgb()).also {
                target = it
                it.isPremultiplied = source.isPremultiplied
            }
            transform(source, out, recipe, inPlace)
            StillDecoder.relabel(out, decoded.colorSpace)
            phase(EditFailure.ENCODE_FAILED) { encode(out, output, file) }
            return outSize
        } finally {
            target?.recycle()
            source.recycle()
        }
    }

    private suspend fun transform(source: Bitmap, out: Bitmap, recipe: EditRecipe, inPlace: Boolean) {
        val tables = ToneColorTables.of(recipe.tone).takeUnless { it.isIdentity }
        if (inPlace && tables == null) return
        val crop = recipe.crop
        val width = crop.width
        val height = crop.height
        val orientation = recipe.orientation
        val bandRows = max(1, min(height, BAND_PIXELS / width))
        val band = IntArray(width * bandRows)
        val turned = if (orientation.isIdentity) null else IntArray(width * bandRows)
        var y = 0
        while (y < height) {
            currentCoroutineContext().ensureActive()
            val rows = min(bandRows, height - y)
            source.getPixels(band, 0, width, crop.left, crop.top + y, width, rows)
            if (tables != null) parallelRows(rows, width) { from, to -> tables.apply(band, from * width, (to - from) * width) }
            when {
                inPlace -> source.setPixels(band, 0, width, crop.left, crop.top + y, width, rows)
                turned == null -> out.setPixels(band, 0, width, 0, y, width, rows)
                else -> {
                    EditGeometry.orientInto(band, width, rows, orientation, turned)
                    val placed = EditGeometry.toDisplay(EditCrop(0, y, width, y + rows), width, height, orientation)
                    out.setPixels(turned, 0, placed.width, placed.left, placed.top, placed.width, placed.height)
                }
            }
            y += rows
        }
    }

    private fun preflight(sourcePixels: Long, outputPixels: Long, inPlace: Boolean) {
        val required = stillExportMemory(sourcePixels, outputPixels, inPlace)
        val info = ActivityManager.MemoryInfo()
        checkNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(info)
        val available = info.availMem - info.threshold
        if (required > available) throw Refusal(EditError(EditFailure.NO_MEMORY, required, max(0L, available)))
        val space = 4 * outputPixels + SPACE_MARGIN
        val usable = staging.usableSpace
        if (space > usable) throw Refusal(EditError(EditFailure.NO_SPACE, space, usable))
    }

    private fun encode(bitmap: Bitmap, output: StillOutput, file: File) {
        FileOutputStream(file).use { stream ->
            val buffered = BufferedOutputStream(stream, 1 shl 20)
            if (!bitmap.compress(output.format, output.quality, buffered)) throw Refusal(EditFailure.ENCODE_FAILED)
            buffered.flush()
            stream.fd.sync()
        }
    }

    private fun verify(file: File, output: StillOutput, size: PixelSize, metadata: SourceMetadata, pinnedDateTaken: Long?) {
        fun fail(): Nothing = throw Refusal(EditFailure.VERIFY_FAILED)
        decodes(file, output, size)
        val exif = X(file)
        if (exif.getAttributeInt(X.TAG_ORIENTATION, X.ORIENTATION_UNDEFINED) != X.ORIENTATION_NORMAL) fail()
        if (exif.hasThumbnail()) fail()
        metadata.captured?.let { if (exif.getAttribute(X.TAG_DATETIME_ORIGINAL) != it) fail() }
        metadata.capturedOffset?.let { if (exif.getAttribute(X.TAG_OFFSET_TIME_ORIGINAL) != it) fail() }
        if (pinnedDateTaken != null) {
            val local = CaptureOffset.localMillis(exif.getAttribute(X.TAG_DATETIME_ORIGINAL)) ?: fail()
            val offset = CaptureOffset.millis(exif.getAttribute(X.TAG_OFFSET_TIME_ORIGINAL)) ?: fail()
            if (pinnedDateTaken - (local - offset) !in 0L..999L) fail()
        }
    }

    private fun verifyClean(file: File, output: StillOutput, size: PixelSize) {
        decodes(file, output, size)
        val container = ImageContainer.entries.first { it.mimeType == output.mimeType }
        val orientation = verifyCleanImage(file, container).getAttributeInt(X.TAG_ORIENTATION, X.ORIENTATION_UNDEFINED)
        if (orientation != X.ORIENTATION_UNDEFINED && orientation != X.ORIENTATION_NORMAL) throw Refusal(EditFailure.VERIFY_FAILED)
    }

    private fun decodes(file: File, output: StillOutput, size: PixelSize) {
        fun fail(): Nothing = throw Refusal(EditFailure.VERIFY_FAILED)
        val format = FileInputStream(file).channel.use(StillFormat::probe) ?: fail()
        if (format.output != output || format.animated) fail()
        var header: Pair<String, android.util.Size>? = null
        val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
            header = info.mimeType to info.size
            if (info.isAnimated) fail()
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        val complete = decoded.width == size.width && decoded.height == size.height
        decoded.recycle()
        if (header?.first != output.mimeType || header?.second != android.util.Size(size.width, size.height) || !complete) fail()
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(1 shl 16)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { byte ->
            val value = byte.toInt() and 0xff
            "${Character.forDigit(value shr 4, 16)}${Character.forDigit(value and 0xf, 16)}"
        }
    }

    private inline fun <T> phase(failure: EditFailure, block: () -> T): T = try {
        block()
    } catch (refusal: Refusal) {
        throw refusal
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: OutOfMemoryError) {
        throw Refusal(EditFailure.NO_MEMORY)
    } catch (_: IOException) {
        throw Refusal(if (failure == EditFailure.ENCODE_FAILED && staging.usableSpace < SPACE_MARGIN) EditFailure.NO_SPACE else failure)
    } catch (_: RuntimeException) {
        throw Refusal(failure)
    }

    private inline fun <T> guarded(failure: EditFailure, block: () -> T): Either<EditError, T> = try {
        phase(failure, block).right()
    } catch (refusal: Refusal) {
        refusal.error.left()
    }

    private companion object {
        const val STAGING = "edit-staging"
        const val SPACE_MARGIN = 8L shl 20
    }
}

private const val BAND_PIXELS = 1 shl 20
private const val MEMORY_MARGIN = 32L shl 20

internal fun stillExportMemory(sourcePixels: Long, outputPixels: Long, inPlace: Boolean): Long =
    4 * (sourcePixels + if (inPlace) 0L else outputPixels) + 2 * 4L * BAND_PIXELS + MEMORY_MARGIN
