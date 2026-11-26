package com.mudlej.mjgallery.media.edit

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.roundToInt

internal class ToneColorTables private constructor(
    val red: IntArray,
    val green: IntArray,
    val blue: IntArray,
    private val chromaGain: IntArray?,
) {
    val isIdentity: Boolean get() = chromaGain == null && red === IDENTITY_TABLE && green === IDENTITY_TABLE && blue === IDENTITY_TABLE

    fun apply(pixels: IntArray, offset: Int, count: Int) {
        if (isIdentity) return
        val r = red
        val g = green
        val b = blue
        val gains = chromaGain
        for (i in offset until offset + count) {
            val p = pixels[i]
            val cr = r[(p shr 16) and 0xff]
            val cg = g[(p shr 8) and 0xff]
            val cb = b[p and 0xff]
            if (gains == null) {
                pixels[i] = (p and ALPHA) or (cr shl 16) or (cg shl 8) or cb
                continue
            }
            val y = (54 * cr + 183 * cg + 19 * cb + 128) shr 8
            val k = gains[max(cr, max(cg, cb)) - minOf(cr, cg, cb)]
            pixels[i] = (p and ALPHA) or (chroma(cr, y, k) shl 16) or (chroma(cg, y, k) shl 8) or chroma(cb, y, k)
        }
    }

    companion object {
        private const val ALPHA = -0x1000000
        private val IDENTITY_TABLE = IntArray(256) { it }

        fun of(tone: ToneColor): ToneColorTables {
            val tables = if (tone.copy(saturation = 0, vibrance = 0).isIdentity) Triple(IDENTITY_TABLE, IDENTITY_TABLE, IDENTITY_TABLE)
            else Triple(table(tone, 0), table(tone, 1), table(tone, 2))
            val gains = if (tone.saturation == 0 && tone.vibrance == 0) null else chromaGains(tone.saturation, tone.vibrance)
            return ToneColorTables(tables.first, tables.second, tables.third, gains)
        }

        fun table(tone: ToneColor, channel: Int): IntArray {
            val warmth = tone.warmth / 100.0
            val tint = tone.tint / 100.0
            val raw = doubleArrayOf(1 + 0.25 * warmth + 0.10 * tint, 1 - 0.20 * tint, 1 - 0.25 * warmth + 0.10 * tint)
            val normalize = 1 / (0.2126 * raw[0] + 0.7152 * raw[1] + 0.0722 * raw[2])
            val gain = raw[channel] * normalize * 2.0.pow(2 * tone.exposure / 100.0)
            val black = tone.blackPoint / 100.0
            val power = 2.0.pow(-tone.brightness / 100.0)
            val contrast = tone.contrast / 100.0
            val shadows = 0.945 * tone.shadows / 100.0
            val highlights = 0.945 * tone.highlights / 100.0
            return IntArray(256) { i ->
                var u = srgbOetf(clamp01(srgbEotf(i / 255.0) * gain))
                if (black > 0) u = max(0.0, (u - 0.2 * black) / (1 - 0.2 * black))
                else if (black < 0) u = u * (1 - 0.2 * abs(black)) + 0.2 * abs(black)
                u = u.pow(power)
                if (contrast < 0) u = 0.5 + (u - 0.5) * (1 - 0.5 * abs(contrast))
                else if (contrast > 0) {
                    val s = 8 * contrast
                    u = (sigmoid(s * (u - 0.5)) - sigmoid(-s / 2)) / (sigmoid(s / 2) - sigmoid(-s / 2))
                }
                u += shadows * u * (1 - u) * (1 - u) + highlights * u * u * (1 - u)
                (clamp01(u) * 255).roundToInt()
            }
        }

        fun chromaGains(saturation: Int, vibrance: Int): IntArray {
            val ks = 256 + (saturation * 256) / 100
            return IntArray(256) { chroma ->
                val kv = 256 + (vibrance * (255 - chroma) * 256) / (100 * 255)
                (ks * kv + 128) shr 8
            }
        }

        fun srgbEotf(c: Double) = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)

        fun srgbOetf(l: Double) = if (l <= 0.0031308) l * 12.92 else 1.055 * l.pow(1 / 2.4) - 0.055

        private fun chroma(c: Int, y: Int, k: Int) = (y + (((c - y) * k + 128) shr 8)).coerceIn(0, 255)

        private fun clamp01(v: Double) = v.coerceIn(0.0, 1.0)

        private fun sigmoid(x: Double) = 1 / (1 + exp(-x))
    }
}

internal object ToneTablesStage : PictureStageFactory {
    override val slot = PictureSlot.TABLES

    override fun create(recipe: EditRecipe, picture: PixelSize): PictureStage? {
        val tables = ToneColorTables.of(recipe.tone).takeUnless { it.isIdentity } ?: return null
        return object : PictureStage {
            override val slot = PictureSlot.TABLES
            override fun on(frame: StageFrame): StageRows {
                val width = frame.width
                return StageRows { pixels, from, to -> tables.apply(pixels, from * width, (to - from) * width) }
            }
        }
    }

    override fun key(recipe: EditRecipe): Any = recipe.tone
}
