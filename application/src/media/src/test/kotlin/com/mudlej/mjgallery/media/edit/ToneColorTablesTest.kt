package com.mudlej.mjgallery.media.edit

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ToneColorTablesTest {
    private val levels = listOf(-100, -50, 0, 50, 100)
    private val sliders: List<(ToneColor, Int) -> ToneColor> = listOf(
        { t, v -> t.copy(exposure = v) }, { t, v -> t.copy(brightness = v) }, { t, v -> t.copy(contrast = v) },
        { t, v -> t.copy(highlights = v) }, { t, v -> t.copy(shadows = v) }, { t, v -> t.copy(blackPoint = v) },
        { t, v -> t.copy(saturation = v) }, { t, v -> t.copy(vibrance = v) }, { t, v -> t.copy(warmth = v) },
        { t, v -> t.copy(tint = v) },
    )

    private fun tones(): List<ToneColor> {
        val single = sliders.flatMap { slider -> levels.map { slider(ToneColor(), it) } }
        val extremes = listOf(
            ToneColor(100, 100, 100, 100, 100, 100, 100, 100, 100, 100),
            ToneColor(-100, -100, -100, -100, -100, -100, -100, -100, -100, -100),
            ToneColor(100, -100, 100, -100, 100, -100, 100, -100, 100, -100),
            ToneColor(-100, 100, -100, 100, -100, 100, -100, 100, -100, 100),
            ToneColor(exposure = 100, contrast = 100, shadows = -100, highlights = 100),
            ToneColor(exposure = -100, contrast = -100, shadows = 100, highlights = -100, blackPoint = 100),
            ToneColor(brightness = 100, contrast = 100, blackPoint = -100, warmth = 100, tint = -100),
            ToneColor(brightness = -100, contrast = 100, blackPoint = 100, warmth = -100, tint = 100),
        )
        val random = Random(1)
        val mixed = List(300) {
            ToneColor(random.nextInt(-100, 101), random.nextInt(-100, 101), random.nextInt(-100, 101), random.nextInt(-100, 101),
                random.nextInt(-100, 101), random.nextInt(-100, 101), random.nextInt(-100, 101), random.nextInt(-100, 101),
                random.nextInt(-100, 101), random.nextInt(-100, 101))
        }
        return single + extremes + mixed
    }

    private fun argb(a: Int, r: Int, g: Int, b: Int) = (a shl 24) or (r shl 16) or (g shl 8) or b

    @Test fun `identity tables are exact for every value`() {
        val identity = IntArray(256) { it }
        (0..2).forEach { assertArrayEquals(identity, ToneColorTables.table(ToneColor(), it)) }
        val tables = ToneColorTables.of(ToneColor())
        assertTrue(tables.isIdentity)
        val pixels = IntArray(1 shl 16) { it * 65537 + 0x1234567 }
        val copy = pixels.copyOf()
        tables.apply(pixels, 0, pixels.size)
        assertArrayEquals(copy, pixels)
    }

    @Test fun `zero light with zero colour applies the identity tables exactly`() {
        val tables = ToneColorTables.of(ToneColor(saturation = 1).copy(saturation = 0, vibrance = 0))
        assertTrue(tables.isIdentity)
    }

    @Test fun `every table is non-decreasing and in range`() {
        tones().forEach { tone ->
            (0..2).forEach { channel ->
                val table = ToneColorTables.table(tone, channel)
                assertEquals(256, table.size)
                (0..255).forEach { assertTrue(table[it] in 0..255, "$tone $channel $it") }
                (1..255).forEach { assertTrue(table[it] >= table[it - 1], "$tone channel $channel at $it: ${table.toList()}") }
            }
        }
    }

    @Test fun `greys stay grey under saturation and vibrance alone`() {
        for (saturation in -100..100 step 10) for (vibrance in -100..100 step 10) {
            val tables = ToneColorTables.of(ToneColor(saturation = saturation, vibrance = vibrance))
            val pixels = IntArray(256) { argb(0xff, it, it, it) }
            tables.apply(pixels, 0, 256)
            assertArrayEquals(IntArray(256) { argb(0xff, it, it, it) }, pixels, "$saturation $vibrance")
        }
    }

    @Test fun `greys stay grey through neutral light`() {
        tones().filter { it.warmth == 0 && it.tint == 0 }.forEach { tone ->
            val tables = ToneColorTables.of(tone)
            val pixels = IntArray(256) { argb(0xff, it, it, it) }
            tables.apply(pixels, 0, 256)
            pixels.forEach { p -> assertTrue((p shr 16 and 0xff) == (p shr 8 and 0xff) && (p shr 8 and 0xff) == (p and 0xff), "$tone") }
        }
    }

    @Test fun `saturation minus 100 gives the luma in every channel`() {
        val random = Random(2)
        val tables = ToneColorTables.of(ToneColor(saturation = -100))
        repeat(100_000) {
            val r = random.nextInt(256)
            val g = random.nextInt(256)
            val b = random.nextInt(256)
            val pixels = intArrayOf(argb(random.nextInt(256), r, g, b))
            tables.apply(pixels, 0, 1)
            val y = (54 * r + 183 * g + 19 * b + 128) shr 8
            assertEquals(argb(pixels[0] ushr 24, y, y, y), pixels[0])
        }
    }

    @Test fun `outputs stay in range and alpha is untouched`() {
        val random = Random(3)
        tones().forEach { tone ->
            val tables = ToneColorTables.of(tone)
            val pixels = IntArray(2000) { random.nextInt() }
            val alpha = pixels.map { it ushr 24 }
            tables.apply(pixels, 0, pixels.size)
            assertEquals(alpha, pixels.map { it ushr 24 }, "$tone")
        }
        val tables = ToneColorTables.of(ToneColor(saturation = 100, vibrance = 100, contrast = 100))
        for (r in 0..255 step 5) for (g in 0..255 step 5) for (b in 0..255 step 5) {
            val pixels = intArrayOf(argb(0x80, r, g, b))
            tables.apply(pixels, 0, 1)
            assertEquals(0x80, pixels[0] ushr 24)
        }
    }

    @Test fun `apply touches only the requested range`() {
        val tables = ToneColorTables.of(ToneColor(exposure = 60))
        val pixels = IntArray(10) { argb(0xff, 100, 100, 100) }
        tables.apply(pixels, 3, 4)
        assertEquals(argb(0xff, 100, 100, 100), pixels[2])
        assertEquals(argb(0xff, 100, 100, 100), pixels[7])
        assertTrue(pixels[3] != argb(0xff, 100, 100, 100))
    }

    @Test fun `table golden values computed independently`() {
        fun eotf(c: Double) = if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        fun oetf(l: Double) = if (l <= 0.0031308) l * 12.92 else 1.055 * l.pow(1 / 2.4) - 0.055
        fun out(u: Double) = (u.coerceIn(0.0, 1.0) * 255).roundToInt()

        val exposure = ToneColorTables.table(ToneColor(exposure = 50), 1)
        assertEquals(out(oetf((eotf(64 / 255.0) * 2.0).coerceAtMost(1.0))), exposure[64])
        assertEquals(255, exposure[250])
        assertEquals(0, exposure[0])

        val brightness = ToneColorTables.table(ToneColor(brightness = 100), 0)
        assertEquals(out((128 / 255.0).pow(0.5)), brightness[128])

        val contrastDown = ToneColorTables.table(ToneColor(contrast = -100), 2)
        assertEquals(out(0.5 + (200 / 255.0 - 0.5) * 0.5), contrastDown[200])
        assertEquals(64, contrastDown[0])

        fun sigmoid(x: Double) = 1 / (1 + kotlin.math.exp(-x))
        val contrastUp = ToneColorTables.table(ToneColor(contrast = 50), 0)
        val u = 100 / 255.0
        assertEquals(out((sigmoid(4 * (u - 0.5)) - sigmoid(-2.0)) / (sigmoid(2.0) - sigmoid(-2.0))), contrastUp[100])

        val black = ToneColorTables.table(ToneColor(blackPoint = 100), 0)
        assertEquals(0, black[51])
        assertEquals(out((100 / 255.0 - 0.2) / 0.8), black[100])
        assertEquals(out(0.1), ToneColorTables.table(ToneColor(blackPoint = -50), 0)[0])

        val shadows = ToneColorTables.table(ToneColor(shadows = 100), 0)
        val s = 60 / 255.0
        assertEquals(out(s + 0.945 * s * (1 - s) * (1 - s)), shadows[60])
        val highlights = ToneColorTables.table(ToneColor(highlights = -100), 0)
        val h = 200 / 255.0
        assertEquals(out(h - 0.945 * h * h * (1 - h)), highlights[200])

        val warm = ToneColor(warmth = 100)
        val n = 1 / (0.2126 * 1.25 + 0.7152 * 1.0 + 0.0722 * 0.75)
        assertEquals(out(oetf((eotf(150 / 255.0) * 1.25 * n).coerceAtMost(1.0))), ToneColorTables.table(warm, 0)[150])
        assertEquals(out(oetf(eotf(150 / 255.0) * n)), ToneColorTables.table(warm, 1)[150])
        assertEquals(out(oetf(eotf(150 / 255.0) * 0.75 * n)), ToneColorTables.table(warm, 2)[150])
        val tint = ToneColor(tint = 100)
        val m = 1 / (0.2126 * 1.1 + 0.7152 * 0.8 + 0.0722 * 1.1)
        assertEquals(out(oetf(eotf(90 / 255.0) * 0.8 * m)), ToneColorTables.table(tint, 1)[90])
    }

    @Test fun `saturation and vibrance golden pixels`() {
        fun one(tone: ToneColor, pixel: Int) = intArrayOf(pixel).also { ToneColorTables.of(tone).apply(it, 0, 1) }[0]
        val red = argb(0xff, 200, 50, 50)
        assertEquals(argb(0xff, 255, 18, 18), one(ToneColor(saturation = 100), red))
        val pixel = argb(0x40, 120, 140, 100)
        val y = (54 * 120 + 183 * 140 + 19 * 100 + 128) shr 8
        val kv = 256 + (50 * (255 - 40) * 256) / 25500
        val k = (256 * kv + 128) shr 8
        fun c(v: Int) = (y + (((v - y) * k + 128) shr 8)).coerceIn(0, 255)
        assertEquals(argb(0x40, c(120), c(140), c(100)), one(ToneColor(vibrance = 50), pixel))
        val ks = 256 + (-33 * 256) / 100
        val k2 = (ks * 256 + 128) shr 8
        fun d(v: Int) = (y + (((v - y) * k2 + 128) shr 8)).coerceIn(0, 255)
        assertEquals(argb(0x40, d(120), d(140), d(100)), one(ToneColor(saturation = -33), pixel))
    }

    @Test fun `vibrance boosts dull colours more than vivid ones`() {
        val gains = ToneColorTables.chromaGains(0, 100)
        assertEquals(512, gains[0])
        assertEquals(256, gains[255])
        (1..255).forEach { assertTrue(gains[it] <= gains[it - 1]) }
    }
}
