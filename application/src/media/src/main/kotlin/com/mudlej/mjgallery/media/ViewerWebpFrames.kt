package com.mudlej.mjgallery.media

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.edit.StillFormat
import com.mudlej.mjgallery.media.webp.WebpAnimation
import com.mudlej.mjgallery.media.webp.WebpCompositor
import com.mudlej.mjgallery.media.webp.WebpLimits
import com.mudlej.mjgallery.media.webp.WebpProblem
import java.io.FileInputStream
import java.io.IOException

private val VIEWER_WEBP_LIMITS = WebpLimits(maxCanvasPixels = 16_777_216)
private const val MAX_VIEWER_SNAPSHOT_BYTES = 32L * 1024 * 1024

internal fun prepareWebp(context: Context, source: MediaTile, position: Long, reservedBytes: Long): PrepareOutcome {
    var animation: WebpAnimation? = null
    val buffers = ArrayList<Bitmap>(2)
    var accepted = false
    return try {
        val descriptor = context.contentResolver.openFileDescriptor(source.viewerUri(), "r")
            ?: return PrepareOutcome.Failed(GifFailure.UNAVAILABLE)
        descriptor.use {
            val animated = FileInputStream(descriptor.fileDescriptor).channel.let { StillFormat.probe(it)?.animated }
                ?: return PrepareOutcome.Failed(GifFailure.UNSUPPORTED)
            if (!animated) return PrepareOutcome.Static
            val opened = WebpAnimation.open(descriptor, VIEWER_WEBP_LIMITS)
                .fold({ error ->
                    return PrepareOutcome.Failed(when (error.problem) {
                        WebpProblem.TOO_LARGE, WebpProblem.NO_MEMORY -> GifFailure.TOO_LARGE
                        WebpProblem.UNREADABLE -> GifFailure.UNAVAILABLE
                        else -> GifFailure.UNSUPPORTED
                    })
                }, { it })
            animation = opened
            val facts = opened.facts
            if (facts.frames.size < 2 || !facts.animated) return PrepareOutcome.Static
            val canvas = facts.canvasPixels.toLong()
            val allocation = canvas * 16 + facts.maxFramePixels * 4
            if (reservedBytes + allocation > MAX_ANIMATION_ALLOCATION_BYTES) return PrepareOutcome.Failed(GifFailure.TOO_LARGE)
            val timeline = GifTimeline(facts.width, facts.height, facts.delaysMs.toList(), facts.totalPlays, facts.maxFramePixels)
            repeat(2) { buffers += Bitmap.createBitmap(facts.width, facts.height, Bitmap.Config.ARGB_8888) }
            val snapshots = (MAX_ANIMATION_ALLOCATION_BYTES - reservedBytes - allocation).coerceIn(0, MAX_VIEWER_SNAPSHOT_BYTES)
            val value = WebpViewerFrames(timeline, allocation + snapshots, opened, WebpCompositor(opened, snapshots),
                FlipBitmaps(buffers.toTypedArray()))
            value.seek(timeline.frameAt(position))
            accepted = true
            PrepareOutcome.Ready(value)
        }
    } catch (_: IOException) {
        PrepareOutcome.Failed(GifFailure.UNAVAILABLE)
    } catch (_: SecurityException) {
        PrepareOutcome.Failed(GifFailure.UNAVAILABLE)
    } catch (_: IllegalArgumentException) {
        PrepareOutcome.Failed(GifFailure.UNSUPPORTED)
    } catch (_: OutOfMemoryError) {
        PrepareOutcome.Failed(GifFailure.TOO_LARGE)
    } finally {
        if (!accepted) {
            animation?.close()
            buffers.forEach(Bitmap::recycle)
        }
    }
}

private class WebpViewerFrames(
    override val timeline: GifTimeline,
    override val allocationBytes: Long,
    private val animation: WebpAnimation,
    private val compositor: WebpCompositor,
    private val display: FlipBitmaps,
) : ViewerAnimationFrames {
    @Volatile private var closed = false
    override val currentFrame: Int get() = display.frame

    override fun fits(width: Int, height: Int): Boolean = true

    override fun decode(frame: Int) {
        if (closed || frame == currentFrame) return
        publish(frame)
    }

    override fun seek(frame: Int) {
        if (closed) return
        publish(frame)
    }

    private fun publish(frame: Int) {
        val pixels = compositor.picture(frame) ?: return
        display.publish(frame) { it.setPixels(pixels, 0, timeline.width, 0, 0, timeline.width, timeline.height) }
    }

    override fun draw(scope: DrawScope) = display.draw(scope)

    override fun close() = display.close {
        closed = true
        animation.close()
    }
}
