package com.mudlej.mjgallery.media.edit

import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class LossyErrorTest {
    private val width = 200
    private val height = 150

    private fun photo(seed: Int) = Random(seed).let { random ->
        IntArray(width * height) {
            val x = it % width
            val y = it / width
            val r = (x * 255 / width + random.nextInt(-3, 4)).coerceIn(0, 255)
            val g = (y * 255 / height + random.nextInt(-3, 4)).coerceIn(0, 255)
            val b = ((x + y) * 128 / (width + height) + 64).coerceIn(0, 255)
            -0x1000000 or (r shl 16) or (g shl 8) or b
        }
    }

    private fun measure(expected: IntArray, actual: IntArray, rows: Int = LossyError.REGION): LossyError {
        val error = LossyError(width)
        var top = 0
        while (top < height) {
            val band = minOf(rows, height - top)
            error.add(expected.copyOfRange(top * width, (top + band) * width), actual.copyOfRange(top * width, (top + band) * width), band)
            top += band
        }
        return error
    }

    private fun shifted(values: IntArray, dx: Int, dy: Int, delta: Int = 0) = IntArray(values.size) {
        val x = (it % width - dx).coerceIn(0, width - 1)
        val y = (it / width - dy).coerceIn(0, height - 1)
        val c = values[y * width + x]
        if (delta == 0) c else {
            val r = ((c shr 16 and 0xff) + delta).coerceIn(0, 255)
            -0x1000000 or (r shl 16) or (c and 0xffff)
        }
    }

    @Test
    fun `identical pictures have no error, and bands of whole regions give the same answer as one band`() {
        val values = photo(1)
        assertEquals(0.0, measure(values, values).region)
        val noisy = values.copyOf().also { array -> val random = Random(2); array.indices.forEach { if (random.nextInt(4) == 0) array[it] = array[it] xor 1 } }
        val banded = measure(values, noisy)
        val whole = measure(values, noisy, rows = height)
        assertEquals(whole.region, banded.region, 1e-9)
        assertEquals(whole.blockLuma, banded.blockLuma, 1e-9)
        assertEquals(whole.blockChroma, banded.blockChroma, 1e-9)
        assertEquals(whole.mean, banded.mean, 1e-9)
        assertTrue(banded.within(StillLossyCheck.BOUND))
    }

    @Test
    fun `a band after a partial region is refused`() {
        val values = photo(1)
        val error = LossyError(width)
        error.add(values.copyOf(width * 10), values.copyOf(width * 10), 10)
        assertThrows<IllegalArgumentException> { error.add(values.copyOf(width * 10), values.copyOf(width * 10), 10) }
    }

    @Test
    fun `a shifted, missing or recoloured part is outside the bound`() {
        val values = photo(3)
        val bound = StillLossyCheck.BOUND
        assertFalse(measure(values, IntArray(values.size) { if (it % width < 64) -0x1000000 else values[it] }).within(bound), "missing")
        assertFalse(measure(values, shifted(values, 0, 0, delta = 60)).within(bound), "recoloured")
        val stripes = IntArray(values.size) { if ((it % width) / 4 % 2 == 0) -0x1 else -0x1000000 }
        assertFalse(measure(stripes, shifted(stripes, 4, 0)).within(bound), "shifted")
    }

    @Test
    fun `the ICC profile is read from every APP2 chunk in sequence order`() {
        fun segment(marker: Int, payload: ByteArray) = byteArrayOf(0xff.toByte(), marker.toByte(), ((payload.size + 2) shr 8).toByte(),
            (payload.size + 2).toByte()) + payload
        val signature = "ICC_PROFILE\u0000".toByteArray(Charsets.ISO_8859_1)
        val first = ByteArray(40) { it.toByte() }
        val second = ByteArray(25) { (100 + it).toByte() }
        val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte()) + segment(0xe0, ByteArray(14)) +
            segment(0xe2, signature + byteArrayOf(2, 2) + second) + segment(0xe2, signature + byteArrayOf(1, 2) + first) +
            byteArrayOf(0xff.toByte(), 0xda.toByte(), 0, 2)
        assertArrayEquals(first + second, jpegIcc(jpeg))
        assertNull(jpegIcc(byteArrayOf(0xff.toByte(), 0xd8.toByte()) + segment(0xe2, signature + byteArrayOf(1, 2) + first)))
        assertNull(jpegIcc(byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xda.toByte(), 0, 2)))
    }

    @Test
    fun `a save writes JPEG only when chosen or when an odd size cannot be written`() {
        val heic = StillSource(101, 80, "image/heic", "image/heic", "heic", emptySet(), jpegOnFailure = true, oddSizes = false)
        val even = EditRecipe(EditCrop(0, 0, 100, 80))
        val odd = EditRecipe(EditCrop(0, 0, 101, 80))
        assertEquals(StillOutputPlan("image/heic", "heic", emptySet()), heic.plan(even))
        assertEquals(StillOutputPlan("image/jpeg", "jpg", setOf(EditWarning.FORMAT_CONVERSION)), heic.plan(odd))
        assertEquals("image/jpeg", heic.plan(even, StillOutputChoice.JPEG).mimeType)
        assertEquals("image/heic", heic.copy(oddSizes = true).plan(odd).mimeType)
        assertEquals("image/jpeg", heic.copy(oddSizes = true, maxSide = 100).plan(odd).mimeType)
        assertEquals("image/heic", heic.copy(maxSide = 100).plan(even).mimeType)
        val png = StillSource(101, 80, "image/png", "image/png", "png", emptySet())
        assertEquals("image/png", png.plan(odd, StillOutputChoice.JPEG).mimeType)
    }
}
