package com.mudlej.mjgallery.media

import android.graphics.Bitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import java.io.Closeable

internal interface ViewerAnimationFrames : Closeable {
    val timeline: GifTimeline
    val allocationBytes: Long
    val currentFrame: Int

    fun fits(width: Int, height: Int): Boolean

    fun decode(frame: Int)

    fun seek(frame: Int)

    fun draw(scope: DrawScope)
}

internal sealed interface PrepareOutcome {
    data object Static : PrepareOutcome
    data class Ready(val value: ViewerAnimationFrames) : PrepareOutcome
    data class Failed(val reason: GifFailure) : PrepareOutcome
}

internal class FlipBitmaps(private val bitmaps: Array<Bitmap>) : Closeable {
    private val lock = Any()
    private val images = bitmaps.map(Bitmap::asImageBitmap)
    private var index = 0
    private var closed = false
    var frame = -1
        private set

    fun publish(frame: Int, fill: (Bitmap) -> Unit) {
        val next = 1 - index
        fill(bitmaps[next])
        synchronized(lock) {
            if (closed) return
            index = next
            this.frame = frame
        }
    }

    fun draw(scope: DrawScope) = synchronized(lock) {
        val width = scope.size.width.toInt()
        val height = scope.size.height.toInt()
        if (closed || width <= 0 || height <= 0) return@synchronized
        val bitmap = bitmaps[index]
        val scale = minOf(width.toFloat() / bitmap.width, height.toFloat() / bitmap.height)
        val drawWidth = (bitmap.width * scale).toInt()
        val drawHeight = (bitmap.height * scale).toInt()
        scope.drawImage(images[index], dstOffset = IntOffset((width - drawWidth) / 2, (height - drawHeight) / 2),
            dstSize = IntSize(drawWidth, drawHeight), filterQuality = FilterQuality.Medium)
    }

    fun close(release: () -> Unit) = synchronized(lock) {
        if (closed) return@synchronized
        closed = true
        release()
        bitmaps.forEach(Bitmap::recycle)
    }

    override fun close() = close {}
}
