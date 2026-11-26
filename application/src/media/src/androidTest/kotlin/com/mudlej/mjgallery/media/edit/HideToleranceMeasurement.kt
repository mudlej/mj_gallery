package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.math.abs
import kotlin.math.max
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HideToleranceMeasurement {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = StillFixtures(context)
    private val margins = listOf(0, 1, 2, 3, 4, 6, 8, 12, 16, 20, 24, 32, 40, 48)
    private val sizes = listOf(5, 9, 16, 24, 33, 48, 64, 100, 211)
    private val colors = listOf(OPAQUE_BLACK, -1, 0xff808080.toInt())

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    @Test fun solidAreasNextToNoise() {
        val width = 1280
        val height = 960
        for (output in listOf(StillOutput.PNG, StillOutput.WEBP_LOSSLESS, StillOutput.JPEG, StillOutput.WEBP_LOSSY, StillOutput.HEIC,
            StillOutput.AVIF)) {
            if (output.heifFamily && StillWriters.support(output, fixtures.staging.apply { mkdirs() }) == null) {
                Log.i(TAG, "$output not written on this device")
                continue
            }
            for (content in listOf("noise", "photo")) {
                val values = if (content == "noise") fixtures.noise(width, height, 7) else fixtures.photo(width, height, 7)
                val rects = mutableListOf<Pair<EditCrop, Int>>()
                var x = 3
                var y = 5
                for (color in colors) for (size in sizes) {
                    if (x + size + 3 > width) { x = 3; y += 300 }
                    val rect = EditCrop(x, y, x + size, y + size + size / 3)
                    rects += rect to color
                    for (py in rect.top until rect.bottom) for (px in rect.left until rect.right) values[py * width + px] = color
                    x += size + 7 + (size % 5)
                }
                val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, fixtures.srgb)
                bitmap.setPixels(values, 0, width, 0, 0, width, height)
                val file = fixtures.file("tolerance-$content.${output.extension}")
                StillWriters.of(output).write(bitmap, fixtures.srgb, file, null)
                bitmap.recycle()
                val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.isUnpremultipliedRequired = true
                    decoder.setTargetColorSpace(fixtures.srgb)
                }
                val got = IntArray(width * height)
                decoded.getPixels(got, 0, width, 0, 0, width, height)
                decoded.recycle()
                val largest = IntArray(margins.size)
                val means = DoubleArray(margins.size)
                val smallest = mutableMapOf<Int, Int>()
                for ((index, margin) in margins.withIndex()) {
                    var sum = 0L
                    var count = 0L
                    for ((rect, color) in rects) {
                        for (py in rect.top + margin until rect.bottom - margin) for (px in rect.left + margin until rect.right - margin) {
                            val v = got[py * width + px]
                            val d = max(max(abs(((v shr 16) and 0xff) - ((color shr 16) and 0xff)), abs(((v shr 8) and 0xff) - ((color shr 8) and 0xff))),
                                abs((v and 0xff) - (color and 0xff)))
                            largest[index] = max(largest[index], d)
                            sum += d
                            count++
                            if (margin == 2) smallest[rect.width] = max(smallest[rect.width] ?: 0, d)
                        }
                    }
                    means[index] = if (count == 0L) 0.0 else sum.toDouble() / count
                }
                Log.i(TAG, "$output $content " + margins.indices.joinToString(" ") { "m${margins[it]}=${largest[it]}/${"%.2f".format(means[it])}" })
                Log.i(TAG, "$output $content margin2 by width " + smallest.entries.sortedBy { it.key }.joinToString(" ") { "${it.key}:${it.value}" })
            }
        }
    }

    private companion object {
        const val TAG = "HideTolerance"
    }
}
