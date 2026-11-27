package com.mudlej.mjgallery.media.edit

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.OutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.max
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class StoredPicture(val bytes: ByteArray, val size: PixelSize)

enum class PictureFailure { UNREADABLE, NO_MEMORY, NO_ROOM }

fun interface PictureImport {
    suspend fun read(uri: Uri, room: Long): Either<PictureFailure, StoredPicture>
}

@Singleton
internal class AndroidPictureImport @Inject constructor(@ApplicationContext private val context: Context) : PictureImport {
    private val resolver = context.contentResolver

    override suspend fun read(uri: Uri, room: Long): Either<PictureFailure, StoredPicture> = withContext(Dispatchers.IO) {
        var bitmap: Bitmap? = null
        try {
            if (resolver.getType(uri)?.startsWith("image/") == false) return@withContext PictureFailure.UNREADABLE.left()
            var refusal: PictureFailure? = null
            val decoded = try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                    val size = PicturePolicy.size(info.size.width, info.size.height)
                    refusal = when {
                        size.width.toLong() * size.height > room -> PictureFailure.NO_ROOM
                        PicturePolicy.importBytes(size) > availableMemory() -> PictureFailure.NO_MEMORY
                        else -> null
                    }
                    if (refusal != null) throw IOException()
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isMutableRequired = true
                    decoder.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    if (size.width != info.size.width || size.height != info.size.height) decoder.setTargetSize(size.width, size.height)
                }
            } catch (failure: IOException) {
                return@withContext (refusal ?: PictureFailure.UNREADABLE).left()
            }
            bitmap = decoded
            if (Build.VERSION.SDK_INT >= 34 && decoded.hasGainmap()) decoded.gainmap = null
            val plain = if (decoded.config == Bitmap.Config.ARGB_8888) decoded else {
                (decoded.copy(Bitmap.Config.ARGB_8888, false) ?: return@withContext PictureFailure.UNREADABLE.left()).also {
                    decoded.recycle()
                    bitmap = it
                }
            }
            encoded(plain)?.right() ?: PictureFailure.UNREADABLE.left()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OutOfMemoryError) {
            PictureFailure.NO_MEMORY.left()
        } catch (_: IOException) {
            PictureFailure.UNREADABLE.left()
        } catch (_: RuntimeException) {
            PictureFailure.UNREADABLE.left()
        } finally {
            bitmap?.recycle()
        }
    }

    private fun encoded(first: Bitmap): StoredPicture? {
        val lossless = PicturePolicy.lossless(translucent(first))
        var current = first
        try {
            while (true) {
                val out = Capped(PicturePolicy.MAX_BYTES)
                val written = if (lossless) current.compress(Bitmap.CompressFormat.PNG, 100, out)
                    else current.compress(Bitmap.CompressFormat.JPEG, PicturePolicy.JPEG_QUALITY, out)
                if (!out.over) return if (written) StoredPicture(out.bytes(), PixelSize(current.width, current.height)) else null
                val next = PicturePolicy.smaller(PixelSize(current.width, current.height)) ?: return null
                val scaled = Bitmap.createScaledBitmap(current, next.width, next.height, true)
                if (current !== first) current.recycle()
                current = scaled
            }
        } finally {
            if (current !== first) current.recycle()
        }
    }

    private fun translucent(bitmap: Bitmap): Boolean {
        if (!bitmap.hasAlpha()) return false
        val row = IntArray(bitmap.width)
        for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, bitmap.width, 0, y, bitmap.width, 1)
            if (row.any { it ushr 24 != 0xff }) return true
        }
        return false
    }

    private fun availableMemory(): Long {
        val info = ActivityManager.MemoryInfo()
        checkNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(info)
        return max(0L, info.availMem - info.threshold)
    }

    private class Capped(private val limit: Int) : OutputStream() {
        private var buffer = ByteArray(1 shl 16)
        private var size = 0
        var over = false
            private set

        override fun write(value: Int) = write(byteArrayOf(value.toByte()), 0, 1)

        override fun write(source: ByteArray, offset: Int, count: Int) {
            if (over) return
            if (size + count > limit) {
                over = true
                buffer = ByteArray(0)
                return
            }
            if (size + count > buffer.size) buffer = buffer.copyOf(max(buffer.size * 2, size + count).coerceAtMost(limit))
            System.arraycopy(source, offset, buffer, size, count)
            size += count
        }

        fun bytes(): ByteArray = buffer.copyOf(size)
    }
}

internal object AndroidPictureDecoder : PictureDecoder {
    override fun decode(bytes: ByteArray, size: PixelSize): IntArray? {
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.ARGB_8888
            inPremultiplied = false
        }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        try {
            if (bitmap.width != size.width || bitmap.height != size.height || bitmap.config != Bitmap.Config.ARGB_8888) return null
            return IntArray(size.width * size.height).also { bitmap.getPixels(it, 0, size.width, 0, 0, size.width, size.height) }
        } finally {
            bitmap.recycle()
        }
    }
}
