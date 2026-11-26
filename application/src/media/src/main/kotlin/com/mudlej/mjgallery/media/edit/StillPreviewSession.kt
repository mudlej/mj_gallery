package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.os.Build
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class StillPreviewSession(
    override val source: StillSource,
    override val original: Bitmap,
    private val pixels: IntArray,
    private val width: Int,
    private val height: Int,
    private val colorSpace: ColorSpace,
) : StillEditSession {
    private val renders = Mutex()
    private val lock = Any()
    private val outputs = arrayOfNulls<Bitmap>(OUTPUTS)
    private val scratch = IntArray(pixels.size)
    private var next = 0
    private var closed = false
    private var tables: Pair<ToneColor, ToneColorTables>? = null

    override suspend fun render(tone: ToneColor): Bitmap = renders.withLock {
        if (closed) throw CancellationException("Edit session closed")
        if (tone.isIdentity) return@withLock original
        val applied = tables?.takeIf { it.first == tone }?.second ?: ToneColorTables.of(tone).also { tables = tone to it }
        withContext(Dispatchers.Default) {
            parallelRows(height, width) { from, to ->
                val offset = from * width
                val count = (to - from) * width
                System.arraycopy(pixels, offset, scratch, offset, count)
                applied.apply(scratch, offset, count)
            }
            synchronized(lock) {
                if (closed) throw CancellationException("Edit session closed")
                val slot = next
                next = (next + 1) % OUTPUTS
                val target = outputs[slot] ?: Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, original.hasAlpha(),
                    StillDecoder.srgb()).also {
                        if (Build.VERSION.SDK_INT >= 34 && original.hasGainmap()) it.gainmap = original.gainmap
                        outputs[slot] = it
                    }
                StillDecoder.relabel(target, StillDecoder.srgb())
                target.setPixels(scratch, 0, width, 0, 0, width, height)
                StillDecoder.relabel(target, colorSpace)
                target
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            original.recycle()
            outputs.forEach { it?.recycle() }
        }
    }

    private companion object {
        const val OUTPUTS = 3
    }
}
