package com.mudlej.mjgallery.media

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PorterDuff
import android.os.ParcelFileDescriptor
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.mudlej.mjgallery.domain.media.MediaTile
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.max
import kotlinx.coroutines.CancellationException
import pl.droidsonroids.gif.GifDecoder
import pl.droidsonroids.gif.GifOptions
import pl.droidsonroids.gif.InputSource

internal const val MAX_ANIMATION_ALLOCATION_BYTES = 64L * 1024 * 1024

internal fun prepareGif(context: Context, source: MediaTile, width: Int, height: Int, position: Long, reservedBytes: Long): PrepareOutcome {
    var decoder: GifDecoder? = null
    val buffers = ArrayList<Bitmap>(3)
    var accepted = false
    return try {
        val asset = context.contentResolver.openAssetFileDescriptor(source.viewerUri(), "r")
            ?: return PrepareOutcome.Failed(GifFailure.UNAVAILABLE)
        val outcome = asset.use {
            asset.createInputStream().use { input ->
                val timeline = GifTimeline.read(input)
                val parsed = timeline.getOrNull() ?: return PrepareOutcome.Failed(timeline.leftOrNull()!!)
                if (!parsed.animated) return PrepareOutcome.Static
                val sample = gifSampleSize(parsed, width, height)
                val pixels = max(1, parsed.width / sample).toLong() * max(1, parsed.height / sample)
                if (reservedBytes + pixels * 16 + parsed.maxFramePixels > MAX_ANIMATION_ALLOCATION_BYTES)
                    return PrepareOutcome.Failed(GifFailure.TOO_LARGE)
                AssetFileDescriptor(ParcelFileDescriptor.dup(asset.fileDescriptor), asset.startOffset,
                    asset.declaredLength).use { nativeSource ->
                    decoder = GifDecoder(InputSource.AssetFileDescriptorSource(nativeSource),
                        GifOptions().apply { setInSampleSize(sample) })
                }
                val opened = checkNotNull(decoder)
                if (opened.numberOfFrames != parsed.durationsMs.size ||
                    opened.width != max(1, parsed.width / sample) || opened.height != max(1, parsed.height / sample))
                    return PrepareOutcome.Failed(GifFailure.UNSUPPORTED)
                val allocation = maxOf(opened.allocationByteCount, parsed.maxFramePixels + pixels * 4) + pixels * 12
                if (reservedBytes + allocation > MAX_ANIMATION_ALLOCATION_BYTES)
                    return PrepareOutcome.Failed(GifFailure.TOO_LARGE)
                repeat(3) { buffers += Bitmap.createBitmap(opened.width, opened.height, Bitmap.Config.ARGB_8888) }
                val value = GifFrames(parsed, sample, allocation, opened, buffers[0], FlipBitmaps(arrayOf(buffers[1], buffers[2])))
                value.seek(parsed.frameAt(position))
                PrepareOutcome.Ready(value)
            }
        }
        accepted = outcome is PrepareOutcome.Ready
        outcome
    } catch (_: IOException) {
        PrepareOutcome.Failed(GifFailure.UNAVAILABLE)
    } catch (_: SecurityException) {
        PrepareOutcome.Failed(GifFailure.UNAVAILABLE)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        PrepareOutcome.Failed(GifFailure.UNSUPPORTED)
    } catch (_: OutOfMemoryError) {
        PrepareOutcome.Failed(GifFailure.TOO_LARGE)
    } finally {
        if (!accepted) {
            decoder?.recycle()
            buffers.forEach(Bitmap::recycle)
        }
    }
}

private fun gifSampleSize(timeline: GifTimeline, width: Int, height: Int): Int = max(1,
    max(ceil(timeline.width.toDouble() / width).toInt(), ceil(timeline.height.toDouble() / height).toInt()))
    .coerceAtMost(Character.MAX_VALUE.code)

private class GifFrames(
    override val timeline: GifTimeline,
    private val sample: Int,
    override val allocationBytes: Long,
    private val decoder: GifDecoder,
    private val decodeBuffer: Bitmap,
    private val display: FlipBitmaps,
) : ViewerAnimationFrames {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    @Volatile private var closed = false
    override val currentFrame: Int get() = display.frame

    override fun fits(width: Int, height: Int): Boolean = gifSampleSize(timeline, width, height) == sample

    override fun decode(frame: Int) {
        if (closed || frame == currentFrame) return
        decoder.seekToFrame(frame, decodeBuffer)
        publish(frame)
    }

    override fun seek(frame: Int) {
        if (closed) return
        decoder.seekToFrame(0, decodeBuffer)
        if (frame > 0) decoder.seekToFrame(frame, decodeBuffer)
        publish(frame)
    }

    private fun publish(frame: Int) = display.publish(frame) { bitmap ->
        Canvas(bitmap).apply {
            drawColor(Color.TRANSPARENT, PorterDuff.Mode.CLEAR)
            drawBitmap(decodeBuffer, 0f, 0f, paint)
        }
    }

    override fun draw(scope: DrawScope) = display.draw(scope)

    override fun close() = display.close {
        closed = true
        decoder.recycle()
        decodeBuffer.recycle()
    }
}
