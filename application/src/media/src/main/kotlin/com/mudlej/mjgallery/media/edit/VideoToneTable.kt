package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.GlUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.ColorLut
import kotlin.math.roundToInt

internal object VideoToneTable {
    const val SIZE = 52
    const val STEP = 255 / (SIZE - 1)
    private const val ALPHA = -0x1000000

    fun sample(tone: ToneColor): IntArray {
        val cube = IntArray(SIZE * SIZE * SIZE)
        var index = 0
        for (r in 0 until SIZE) for (g in 0 until SIZE) for (b in 0 until SIZE) {
            cube[index++] = ALPHA or (r * STEP shl 16) or (g * STEP shl 8) or (b * STEP)
        }
        ToneColorTables.of(tone).apply(cube, 0, cube.size)
        return cube
    }

    fun lumaCurve(tone: ToneColor, fullRange: Boolean): IntArray? {
        if (tone.isIdentity) return null
        val tables = ToneColorTables.of(tone)
        val grey = IntArray(256) { code ->
            val level = if (fullRange) code else ((code - 16) * 255.0 / 219).roundToInt().coerceIn(0, 255)
            ALPHA or (level shl 16) or (level shl 8) or level
        }
        tables.apply(grey, 0, grey.size)
        return IntArray(256) { code ->
            val p = grey[code]
            val luma = 0.2126 * (p shr 16 and 0xff) + 0.7152 * (p shr 8 and 0xff) + 0.0722 * (p and 0xff)
            (if (fullRange) luma else 16 + luma * 219 / 255).roundToInt().coerceIn(0, 255)
        }
    }

    fun effect(tone: ToneColor): ToneTableEffect = ToneTableEffect(tone)
}

@OptIn(UnstableApi::class)
internal class ToneTableEffect(tone: ToneColor) : ColorLut {
    @Volatile private var cube = VideoToneTable.sample(tone)
    private var uploaded: IntArray? = null
    private var texture = C.INDEX_UNSET

    fun set(tone: ToneColor) {
        cube = VideoToneTable.sample(tone)
    }

    override fun getLutTextureId(presentationTimeUs: Long): Int {
        val current = cube
        if (current !== uploaded || texture == C.INDEX_UNSET) {
            if (texture != C.INDEX_UNSET) GlUtil.deleteTexture(texture)
            val size = VideoToneTable.SIZE
            val bitmap = Bitmap.createBitmap(current, size, size * size, Bitmap.Config.ARGB_8888)
            texture = GlUtil.createTexture(bitmap)
            bitmap.recycle()
            uploaded = current
        }
        return texture
    }

    override fun getLength(presentationTimeUs: Long) = VideoToneTable.SIZE

    override fun release() {
        if (texture != C.INDEX_UNSET) GlUtil.deleteTexture(texture)
        texture = C.INDEX_UNSET
        uploaded = null
    }
}
