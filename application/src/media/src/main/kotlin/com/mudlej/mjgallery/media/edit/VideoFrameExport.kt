package com.mudlej.mjgallery.media.edit

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.time.ZoneId
import java.util.UUID
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.exifinterface.media.ExifInterface as X

data class StagedFrame(val staged: StagedEdit, val name: String, val date: FrameDate?, val hdr: Boolean, val located: Boolean)

internal class FrameSource(val uri: Uri, val original: Uri?, val videoName: String, val dateTaken: Long?, val localMillis: Long?)

internal class VideoFrameExport(private val context: Context, private val zone: () -> ZoneId = ZoneId::systemDefault) {
    private val staging: File by lazy {
        File(context.noBackupFilesDir, STAGING).apply {
            deleteRecursively()
            mkdirs()
        }
    }

    suspend fun export(source: FrameSource, recipe: EditRecipe, frameUs: Long, recheck: suspend () -> EditError? = { null }):
        Either<EditError, StagedFrame> = withContext(Dispatchers.IO) {
        recheck()?.let { return@withContext it.left() }
        var target: File? = null
        var kept = false
        try {
            val probed = VideoSourceProbe.probe(context, source.uri, source.original)
            val facts = probed.facts
            val crop = recipe.crop
            if (frameUs < 0 || crop.left < 0 || crop.top < 0 || crop.right > facts.width || crop.bottom > facts.height ||
                crop.width < 1 || crop.height < 1) throw Refusal(EditFailure.UNSUPPORTED)
            val size = EditGeometry.displaySize(crop.width, crop.height, recipe.orientation)
            memory(3L * facts.width * facts.height * 4)
            val job = coroutineContext[Job]
            val shaped = shape(decode(probed.read, facts, frameUs) { job?.ensureActive() }, crop, recipe.orientation, recipe.tone)
            val file = File(staging, "frame-${UUID.randomUUID()}.jpg")
            target = file
            if (staging.usableSpace < shaped.byteCount + SPACE_MARGIN) {
                shaped.recycle()
                throw Refusal(EditError(EditFailure.NO_SPACE, shaped.byteCount + SPACE_MARGIN, staging.usableSpace))
            }
            try {
                FileOutputStream(file).use { output ->
                    if (!shaped.compress(Bitmap.CompressFormat.JPEG, QUALITY, output)) throw Refusal(EditFailure.ENCODE_FAILED)
                    output.fd.sync()
                }
            } finally {
                shaped.recycle()
            }
            val positionMs = frameUs / 1000
            val date = VideoFrameNaming.date(source.dateTaken ?: probed.metadata.createdMs, source.localMillis, positionMs, zone())
            val location = probed.metadata.location.takeIf { facts.locationReadable }
            writeExif(file, size, date, location?.latitude, location?.longitude)
            verify(file, size, date, location != null)
            recheck()?.let { throw Refusal(it) }
            val staged = StagedEdit(file, JPEG, EXTENSION, size.width, size.height, file.length(), sha256(file), EditMetadataPolicy.KEEP)
            kept = true
            StagedFrame(staged, VideoFrameNaming.name(source.videoName, positionMs), date, facts.hdr, location != null).right()
        } catch (refusal: Refusal) {
            refusal.error.left()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            EditError(EditFailure.NO_MEMORY).left()
        } catch (_: IOException) {
            EditError(EditFailure.UNREADABLE).left()
        } catch (_: RuntimeException) {
            EditError(EditFailure.UNDECODABLE).left()
        } finally {
            if (!kept) target?.let { withContext(NonCancellable) { it.delete() } }
        }
    }

    fun discard(file: File) {
        if (file.parentFile == staging) file.delete()
    }

    private fun decode(uri: Uri, facts: VideoFacts, frameUs: Long, check: () -> Unit): DecodedFrame {
        val fromStart = facts.containerMimeType in VideoSources.SEARCHED
        val coded = (context.contentResolver.openFileDescriptor(uri, "r") ?: throw Refusal(EditFailure.UNREADABLE)).use { descriptor ->
            FileInputStream(descriptor.fileDescriptor).channel.use { VideoFrameDecoder.decode(it, frameUs, fromStart, check) }
        } ?: throw Refusal(EditFailure.UNDECODABLE)
        if (coded.width != facts.codedWidth || coded.height != facts.codedHeight) throw Refusal(EditFailure.VERIFY_FAILED)
        if (facts.rotation == 0) return coded
        val turn = EditOrientation(facts.rotation / 90)
        val upright = EditGeometry.displaySize(coded.width, coded.height, turn)
        return DecodedFrame(EditGeometry.orient(coded.pixels, coded.width, coded.height, turn), upright.width, upright.height, coded.tenBit)
    }

    private fun shape(frame: DecodedFrame, crop: EditCrop, orientation: EditOrientation, tone: ToneColor): Bitmap {
        val pixels = if (crop.isFull(frame.width, frame.height)) frame.pixels else IntArray(crop.width * crop.height).also { cut ->
            for (row in 0 until crop.height) System.arraycopy(frame.pixels, (crop.top + row) * frame.width + crop.left, cut, row * crop.width,
                crop.width)
        }
        ToneColorTables.of(tone).apply(pixels, 0, pixels.size)
        val oriented = if (orientation.isIdentity) pixels else EditGeometry.orient(pixels, crop.width, crop.height, orientation)
        val size = EditGeometry.displaySize(crop.width, crop.height, orientation)
        return Bitmap.createBitmap(oriented, size.width, size.height, Bitmap.Config.ARGB_8888)
    }

    private fun memory(bytes: Long) {
        val runtime = Runtime.getRuntime()
        val free = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        if (bytes + HEAP_MARGIN > free) throw Refusal(EditError(EditFailure.NO_MEMORY, bytes, free))
    }

    private fun writeExif(file: File, size: PixelSize, date: FrameDate?, latitude: Double?, longitude: Double?) {
        val exif = X(file)
        exif.setAttribute(X.TAG_ORIENTATION, X.ORIENTATION_NORMAL.toString())
        exif.setAttribute(X.TAG_PIXEL_X_DIMENSION, size.width.toString())
        exif.setAttribute(X.TAG_PIXEL_Y_DIMENSION, size.height.toString())
        if (date != null) {
            exif.setAttribute(X.TAG_DATETIME_ORIGINAL, VideoFrameNaming.exifDateTime(date.localMillis))
            exif.setAttribute(X.TAG_SUBSEC_TIME_ORIGINAL, VideoFrameNaming.exifSubSeconds(date.localMillis))
            date.offsetMillis?.let { exif.setAttribute(X.TAG_OFFSET_TIME_ORIGINAL, VideoFrameNaming.exifOffset(it)) }
        }
        if (latitude != null && longitude != null) exif.setLatLong(latitude, longitude)
        exif.saveAttributes()
        RandomAccessFile(file, "rw").use { it.fd.sync() }
    }

    private fun verify(file: File, size: PixelSize, date: FrameDate?, located: Boolean) {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outMimeType != JPEG || bounds.outWidth != size.width || bounds.outHeight != size.height) {
            throw Refusal(EditFailure.VERIFY_FAILED)
        }
        val exif = X(file)
        val dated = date == null || exif.getAttribute(X.TAG_DATETIME_ORIGINAL) == VideoFrameNaming.exifDateTime(date.localMillis)
        if (exif.rotationDegrees != 0 || exif.isFlipped || !dated || (exif.latLong != null) != located) {
            throw Refusal(EditFailure.VERIFY_FAILED)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE && hasGainmap(file)) throw Refusal(EditFailure.VERIFY_FAILED)
        var sample = 1
        while (maxOf(size.width, size.height) / sample > CHECK_SIDE) sample *= 2
        val check = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
            ?: throw Refusal(EditFailure.VERIFY_FAILED)
        check.recycle()
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun hasGainmap(file: File): Boolean {
        val bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = 16 }) ?: return false
        return bitmap.hasGainmap().also { bitmap.recycle() }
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
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    internal companion object {
        const val STAGING = "video-frame-staging"
        const val JPEG = "image/jpeg"
        const val EXTENSION = "jpg"
        const val QUALITY = 95
        const val SPACE_MARGIN = 8L shl 20
        const val HEAP_MARGIN = 16L shl 20
        const val CHECK_SIDE = 1024
    }
}
