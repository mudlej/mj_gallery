package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.graphics.Gainmap
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.Typeface
import android.graphics.text.LineBreaker
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.annotation.RequiresApi
import java.util.Locale
import kotlin.math.ceil

fun interface MarkFonts {
    fun typeface(name: String): Typeface?

    companion object {
        val PHONE = MarkFonts { null }
        const val SANS = ""
        const val SERIF = "serif"
        const val MONOSPACE = "monospace"
    }
}

internal class AndroidMarkText(private val fonts: MarkFonts) : MarkTextPainter {
    private class Laid(val layout: StaticLayout, val extent: TextExtent)

    private val layouts = object : LinkedHashMap<Triple<MarkTextBody, String, MarkTextAlign>, Laid>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Triple<MarkTextBody, String, MarkTextAlign>, Laid>?) = size > 8
    }
    private var bitmap: Bitmap? = null

    @Synchronized
    override fun measure(body: MarkTextBody, font: String): TextExtent = laid(body, font, MarkTextAlign.START).extent

    @Synchronized
    override fun draw(body: MarkTextBody, font: String, look: TextLook, align: MarkTextAlign, color: Int, matrix: DoubleArray,
        into: IntArray, width: Int, height: Int) {
        val laid = laid(body, font, align)
        val target = bitmap?.takeIf { it.width >= width && it.height >= height }
            ?: Bitmap.createBitmap(maxOf(width, bitmap?.width ?: 0), maxOf(height, bitmap?.height ?: 0), Bitmap.Config.ARGB_8888).also {
                bitmap?.recycle()
                bitmap = it
            }
        val canvas = Canvas(target)
        canvas.clipRect(0, 0, width, height)
        canvas.drawColor(0, PorterDuff.Mode.CLEAR)
        canvas.concat(Matrix().apply {
            setValues(floatArrayOf(matrix[0].toFloat(), matrix[1].toFloat(), matrix[2].toFloat(), matrix[3].toFloat(), matrix[4].toFloat(),
                matrix[5].toFloat(), 0f, 0f, 1f))
        })
        val contrast = contrast(color)
        val paint = laid.layout.paint
        canvas.translate(PAD_X * MarkTextPainter.LAYOUT_SIZE, PAD_Y * MarkTextPainter.LAYOUT_SIZE)
        if (look == TextLook.OUTLINE) {
            paint.style = Paint.Style.STROKE
            paint.strokeJoin = Paint.Join.ROUND
            paint.strokeWidth = OUTLINE * MarkTextPainter.LAYOUT_SIZE
            paint.color = contrast
            laid.layout.draw(canvas)
            paint.style = Paint.Style.FILL
        }
        paint.color = if (look == TextLook.PLATE) contrast else color
        laid.layout.draw(canvas)
        target.getPixels(into, 0, width, 0, 0, width, height)
    }

    private fun laid(body: MarkTextBody, font: String, align: MarkTextAlign): Laid = layouts.getOrPut(Triple(body, font, align)) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
            textSize = MarkTextPainter.LAYOUT_SIZE
            typeface = typeface(font)
            if (body.locale.isNotBlank()) textLocale = Locale.forLanguageTag(body.locale)
        }
        val widest = body.lines.maxOf { Layout.getDesiredWidth(it, paint) }
        var slack = SLACK
        var layout: StaticLayout
        do {
            layout = layout(body, paint, align, ceil(widest * (1 + slack) + 4).toInt())
            slack *= 2
        } while (layout.lineCount > body.lines.size && slack < 1)
        val width = layout.width.toDouble()
        val extent = TextExtent(width + 2 * PAD_X * MarkTextPainter.LAYOUT_SIZE, layout.height + 2.0 * PAD_Y * MarkTextPainter.LAYOUT_SIZE)
        Laid(layout, extent)
    }

    private fun layout(body: MarkTextBody, paint: TextPaint, align: MarkTextAlign, width: Int): StaticLayout =
        StaticLayout.Builder.obtain(body.text, 0, body.text.length, paint, width.coerceAtLeast(1))
            .setAlignment(when (align) {
                MarkTextAlign.START -> Layout.Alignment.ALIGN_NORMAL
                MarkTextAlign.CENTER -> Layout.Alignment.ALIGN_CENTER
                MarkTextAlign.END -> Layout.Alignment.ALIGN_OPPOSITE
            })
            .setTextDirection(if (body.rightToLeft) TextDirectionHeuristics.RTL else TextDirectionHeuristics.LTR)
            .setIncludePad(true)
            .setBreakStrategy(LineBreaker.BREAK_STRATEGY_SIMPLE)
            .setHyphenationFrequency(Layout.HYPHENATION_FREQUENCY_NONE)
            .build()

    private fun typeface(font: String): Typeface = when (font) {
        MarkFonts.SANS -> Typeface.SANS_SERIF
        MarkFonts.SERIF -> Typeface.SERIF
        MarkFonts.MONOSPACE -> Typeface.MONOSPACE
        else -> fonts.typeface(font) ?: Typeface.SANS_SERIF
    }

    companion object {
        const val PAD_X = 0.3f
        const val PAD_Y = 0.15f
        const val OUTLINE = 0.12f
        private const val SLACK = 0.02f

        fun contrast(color: Int): Int {
            val luma = 0.2126 * ((color shr 16) and 0xff) + 0.7152 * ((color shr 8) and 0xff) + 0.0722 * (color and 0xff)
            return if (luma < 140) -0x1 else -0x1000000
        }
    }
}

class MarkTextMeasure(fonts: MarkFonts) {
    private val painter = AndroidMarkText(fonts)

    fun extent(body: MarkTextBody, font: String): TextExtent = painter.measure(body, font)
}

internal object MarkInk {
    fun of(space: ColorSpace): (Int) -> Int {
        val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
        if (space == srgb) return { it }
        val connector = ColorSpace.connect(srgb, space)
        return { color ->
            val out = connector.transform(((color shr 16) and 0xff) / 255f, ((color shr 8) and 0xff) / 255f, (color and 0xff) / 255f)
            fun channel(value: Float) = (value.coerceIn(0f, 1f) * 255 + 0.5f).toInt()
            (color and -0x1000000) or (channel(out[0]) shl 16) or (channel(out[1]) shl 8) or channel(out[2])
        }
    }
}

@RequiresApi(34)
internal fun gainNeutral(metadata: Gainmap, channels: Int): Int =
    GainMapResampler.neutral(GainEncoding(metadata.ratioMin, metadata.ratioMax, metadata.gamma), channels)
