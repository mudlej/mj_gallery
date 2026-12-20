package com.mudlej.mjgallery.media.edit

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.media.privacy.HeifAlpha
import com.mudlej.mjgallery.media.privacy.ImageContainer
import com.mudlej.mjgallery.media.privacy.StripRejected
import com.mudlej.mjgallery.media.privacy.verifyCleanImage
import com.mudlej.mjgallery.media.privacy.verifyCleanUltraHdr
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.exifinterface.media.ExifInterface as X

@OptIn(ExperimentalCoroutinesApi::class)
internal class StillEditCore(private val context: Context, private val fonts: MarkFonts = MarkFonts.PHONE) {
    private val resolver = context.contentResolver
    private val painter by lazy { AndroidMarkText(fonts) }
    private val pictures = AndroidPictureDecoder
    private val renderer = StillRender(resolver)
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
                val (format, plan) = format(uri)
                val metadata = EditMetadata.read(resolver, uri, original)
                currentCoroutineContext().ensureActive()
                val header = StillHeaders.read(ImageDecoder.createSource(resolver, uri))
                val keep = carries(format, plan.output, uri) && Build.VERSION.SDK_INT >= 34 &&
                    UltraHdrMaps.prepare(resolver, uri, header.width, header.height) != null
                val box = StillPreviewBudget.box(header.width, header.height, max(1, maxWidth), max(1, maxHeight))
                val decoded = StillDecoder.decode(resolver, uri, box.width, box.height, keepGainmap = keep)
                session(decoded, inspect(format, plan, metadata, decoded, uri, keep && decoded.gainMap),
                    StillAreaReader(resolver, uri, format.container, header))
            }
        }

    suspend fun export(uri: Uri, original: Uri?, recipe: EditRecipe, dateTaken: Long? = null,
        policy: EditMetadataPolicy = EditMetadataPolicy.KEEP, choice: StillOutputChoice = StillOutputChoice.PLANNED,
        contents: EditContents = EditContents.NONE, onProgress: (Int?) -> Unit = {}, recheck: suspend () -> EditError? = { null }): Either<EditError, StagedEdit> =
        withContext(exports) {
            stillRecipeRefusal(recipe)?.let { return@withContext it.left() }
            recheck()?.let { return@withContext it.left() }
            var target: File? = null
            var kept = false
            try {
                guarded(EditFailure.UNREADABLE) {
                    val (format, plan) = format(uri)
                    val planned = EditGeometry.displaySize(recipe.crop.width, recipe.crop.height, recipe.orientation)
                    val output = if (plan.jpegOnFailure && jpegInstead(planned.width, planned.height, choice, plan.oddSizes, plan.maxSide)) {
                        StillOutput.JPEG
                    } else plan.output
                    val metadata = EditMetadata.read(resolver, uri, original)
                    val offset = EditMetadata.inferredOffset(metadata, dateTaken)
                    val exif = if (policy == EditMetadataPolicy.KEEP && output.heifFamily) {
                        phase(EditFailure.ENCODE_FAILED) { EditMetadata.block(staging, metadata, planned.width, planned.height, offset) }
                    } else null
                    val file = File(staging, "edit-${UUID.randomUUID()}.${output.extension}").also { target = it }
                    val progress = StillProgress(output, onProgress)
                    val carry = carries(format, output, uri)
                    val writer = StillWriters.of(output)
                    val rendered = renderer.render(uri, format, recipe, output, availableMemory(), ::admit, progress, carry,
                        MarkSource(contents, painter, pictures)) { bitmap ->
                        val space = bitmap.colorSpace ?: StillDecoder.srgb()
                        if (output.heifFamily && bitmap.hasAlpha()) throw Refusal(EditFailure.ENCODE_FAILED)
                        phase(EditFailure.ENCODE_FAILED) { writer.write(bitmap, space, file, exif) }
                        if (output.heifFamily) phase(EditFailure.VERIFY_FAILED) { StillLossyCheck.verify(resolver, file, bitmap, space) }
                    }
                    val size = rendered.size
                    val map = rendered.map
                    currentCoroutineContext().ensureActive()
                    if (policy == EditMetadataPolicy.KEEP) {
                        phase(EditFailure.ENCODE_FAILED) {
                            if (map != null) EditMetadata.writeKeepingGainMap(file, metadata, size.width, size.height, offset)
                            else if (!output.heifFamily) EditMetadata.write(file, metadata, size.width, size.height, offset)
                        }
                        phase(EditFailure.VERIFY_FAILED) { verify(file, output, size, metadata, offset?.let { dateTaken }) }
                    } else phase(EditFailure.VERIFY_FAILED) { verifyClean(file, output, size, map != null) }
                    phase(EditFailure.VERIFY_FAILED) { verifyMap(file, size, map) }
                    phase(EditFailure.VERIFY_FAILED) { verifyHides(uri, file, output, recipe, contents) }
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

    private fun format(uri: Uri): Pair<StillFormat, StillPlan> {
        val format = StillFormat.probe(resolver, uri) ?: throw Refusal(EditFailure.UNSUPPORTED)
        if (format.animated) throw Refusal(EditFailure.UNSUPPORTED)
        val natural = (format.output ?: throw Refusal(EditFailure.UNSUPPORTED)).listedAs(resolver.getType(uri))
        if (!natural.heifFamily) return format to StillPlan(natural)
        if (alphaDeclared(uri)) return format to StillPlan(StillOutput.PNG, setOf(EditWarning.TRANSPARENCY_AS_PNG), alpha = true)
        val support = StillWriters.support(natural, staging)
            ?: return format to StillPlan(StillOutput.JPEG, setOf(EditWarning.FORMAT_CONVERSION))
        return format to StillPlan(natural, jpegOnFailure = true, oddSizes = support.oddSizes, maxSide = support.maxSide)
    }

    private fun alphaDeclared(uri: Uri): Boolean = try {
        resolver.openFileDescriptor(uri, "r")?.use { FileInputStream(it.fileDescriptor).channel.use(HeifAlpha::declared) } == true
    } catch (_: StripRejected) {
        false
    }

    private fun carries(format: StillFormat, output: StillOutput, uri: Uri): Boolean =
        UltraHdrMaps.carries(format.container, output) && UltraHdrMaps.locate(resolver, uri) != null

    private fun inspect(format: StillFormat, plan: StillPlan, metadata: SourceMetadata, decoded: DecodedStill, uri: Uri,
        hdrKept: Boolean): StillSource {
        val warnings = EditMetadata.warnings(resolver, uri, metadata, hdrKept).toMutableSet()
        warnings += plan.warnings
        if (plan.alpha && !decoded.bitmap.hasAlpha()) warnings += EditWarning.TRANSPARENCY_NOT_KEPT
        if ((decoded.gainMap && !hdrKept) || decoded.hdrTransfer) warnings += EditWarning.HDR_NOT_KEPT
        if (decoded.depthReduced || format.deep) warnings += EditWarning.DEPTH_REDUCED
        val output = plan.output
        return StillSource(decoded.uprightWidth, decoded.uprightHeight, format.container.mimeType, output.mimeType, output.extension,
            warnings, plan.jpegOnFailure, plan.oddSizes, plan.maxSide)
    }

    private fun session(decoded: DecodedStill, source: StillSource, areas: StillAreaRead): StillEditSession {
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
                    if (Build.VERSION.SDK_INT >= 34 && bitmap.hasGainmap()) it.gainmap = bitmap.gainmap
                    bitmap.recycle()
                }
            }
            StillDecoder.relabel(original, decoded.colorSpace)
            return StillPreviewSession(source, original, pixels, width, height, decoded.colorSpace, areas, painter, pictures)
        } catch (failure: Throwable) {
            bitmap.recycle()
            throw failure
        }
    }

    private fun availableMemory(): Long {
        val info = ActivityManager.MemoryInfo()
        checkNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(info)
        return max(0L, info.availMem - info.threshold)
    }

    private fun admit(required: Long, outputPixels: Long) {
        val available = availableMemory()
        if (required > available) throw Refusal(EditError(EditFailure.NO_MEMORY, required, available))
        val space = 4 * outputPixels + SPACE_MARGIN
        val usable = staging.usableSpace
        if (space > usable) throw Refusal(EditError(EditFailure.NO_SPACE, space, usable))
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

    private fun verifyClean(file: File, output: StillOutput, size: PixelSize, gainMap: Boolean) {
        decodes(file, output, size)
        val container = FileInputStream(file).channel.use(ImageContainer::sniff) ?: throw Refusal(EditFailure.VERIFY_FAILED)
        val exif = if (gainMap) verifyCleanUltraHdr(file) else verifyCleanImage(file, container)
        val orientation = exif.getAttributeInt(X.TAG_ORIENTATION, X.ORIENTATION_UNDEFINED)
        if (orientation != X.ORIENTATION_UNDEFINED && orientation != X.ORIENTATION_NORMAL) throw Refusal(EditFailure.VERIFY_FAILED)
    }

    private fun verifyMap(file: File, size: PixelSize, expected: CarriedGainMap?) {
        if (expected == null || Build.VERSION.SDK_INT < 34) return
        fun fail(): Nothing = throw Refusal(EditFailure.VERIFY_FAILED)
        val uri = Uri.fromFile(file)
        val source = UltraHdrMaps.prepare(resolver, uri, size.width, size.height) ?: fail()
        if (!UltraHdrMaps.sameMetadata(expected.metadata, UltraHdrMaps.describe(source.metadata))) fail()
        val actual = UltraHdrMaps.read(resolver, uri, source) ?: fail()
        if (!UltraHdrMaps.matches(expected.plane, actual)) fail()
    }

    private suspend fun verifyHides(uri: Uri, file: File, output: StillOutput, recipe: EditRecipe, contents: EditContents) {
        if (recipe.hides.none { it.style == HideStyle.REDACT }) return
        val header = StillHeaders.read(ImageDecoder.createSource(resolver, uri))
        val source = PixelSize(header.width, header.height)
        val marks = if (recipe.marks.isEmpty()) null else MarkSource(contents, painter).library { it }.of(recipe, pictures = false)
        val strokes = HideStrokeLibrary(contents).of(recipe)
        if (strokes != null && strokes.missing) throw Refusal(EditFailure.UNREADABLE)
        HideCheck.verify(resolver, file, output, recipe, source, MarkCovers.of(recipe, source, marks), strokes)
    }

    private fun decodes(file: File, output: StillOutput, size: PixelSize) {
        fun fail(): Nothing = throw Refusal(EditFailure.VERIFY_FAILED)
        val format = FileInputStream(file).channel.use(StillFormat::probe) ?: fail()
        if (format.container !in output.containers || format.animated || (!output.heifFamily && format.output != output)) fail()
        val header = try {
            StillHeaders.read(ImageDecoder.createSource(file))
        } catch (_: Refusal) {
            fail()
        }
        val mimeTypes = if (output == StillOutput.HEIC || output == StillOutput.HEIF) HEVC_MIME_TYPES else setOf(output.mimeType)
        if (header.mimeType !in mimeTypes || header.width != size.width || header.height != size.height) fail()
        StillHeaders.sampled(ImageDecoder.createSource(file), header, StillHeaders.sample(size.width, size.height, VERIFY_PIXELS)).recycle()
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

    internal companion object {
        const val STAGING = "edit-staging"
        const val SPACE_MARGIN = 8L shl 20
    }
}

private const val VERIFY_PIXELS = 4L shl 20
private val HEVC_MIME_TYPES = setOf("image/heif", "image/heic")

private class StillPlan(val output: StillOutput, val warnings: Set<EditWarning> = emptySet(), val jpegOnFailure: Boolean = false,
    val oddSizes: Boolean = true, val maxSide: Int = Int.MAX_VALUE, val alpha: Boolean = false)
