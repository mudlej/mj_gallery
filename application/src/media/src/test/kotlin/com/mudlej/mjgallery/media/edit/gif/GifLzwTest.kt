package com.mudlej.mjgallery.media.edit.gif

import java.io.ByteArrayOutputStream
import kotlin.random.Random
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class GifLzwTest {
    @Test
    fun `the specification sample decodes to its published pixels`() {
        val data = hex("16 8C 2D 99 87 2A 1C DC 33 A0 02 75 EC 95 FA A8 DE 60 8C 04 91 4C 01 00")
        val expected = """
            1111122222
            1111122222
            1111122222
            1110000222
            1110000222
            2220000111
            2220000111
            2222211111
            2222211111
            2222211111
        """.trimIndent().filter(Char::isDigit).map { it - '0' }.toIntArray()
        assertArrayEquals(expected, decode(data, 2, 100))
    }

    @Test
    fun `independent literal and never-cleared streams decode exactly at every code size`() {
        val random = Random(7)
        for (size in 2..8) for (length in listOf(1, 2, 3, 255, 256, 5_000, 70_000)) {
            val indices = IntArray(length) { if (it % 97 < 40) random.nextInt(1 shl size) else (it / 13) % (1 shl size) }
            for (lzw in listOf(TestLzw.LITERAL, TestLzw.NO_CLEAR)) {
                assertArrayEquals(indices, decode(GifFixture.encode(indices, size, lzw), size, length), "$lzw size $size length $length")
            }
        }
    }

    @Test
    fun `the engine encoder round trips runs, noise, a full table and single pixels`() {
        val random = Random(11)
        val cases = listOf(
            IntArray(1) { 3 },
            IntArray(2) { 1 },
            IntArray(100_000) { 0 },
            IntArray(200_000) { random.nextInt(256) },
            IntArray(150_000) { (it * 7 + it / 300) % 200 },
            IntArray(9_000) { if (it % 3 == 0) 1 else 0 },
        )
        for (indices in cases) {
            val size = maxOf(2, GifFixture.bits((indices.maxOrNull() ?: 0) + 1))
            assertArrayEquals(indices, decode(GifFixture.encode(indices, size, TestLzw.ENGINE), size, indices.size))
        }
        for (size in 2..8) {
            val indices = IntArray(30_000) { random.nextInt(1 shl size) }
            assertArrayEquals(indices, decode(GifFixture.encode(indices, size, TestLzw.ENGINE), size, indices.size))
        }
    }

    @Test
    fun `the engine encoder compresses repetitive pictures`() {
        val indices = IntArray(480 * 480) { (it % 480) / 60 }
        val encoded = GifFixture.encode(indices, 3, TestLzw.ENGINE)
        assertTrue(encoded.size < indices.size / 8, "${encoded.size} bytes")
    }

    @Test
    fun `short, undefined and early-ended data are malformed, extra data is ignored`() {
        val indices = IntArray(500) { it % 4 }
        val full = GifFixture.encode(indices, 2, TestLzw.LITERAL)
        assertEquals(GifProblem.MALFORMED, failure(full, 2, 501).problem)
        assertArrayEquals(indices.copyOf(300), decode(full, 2, 300))
        val bits = BitWriter()
        bits.code(4, 3); bits.code(7, 3)
        assertEquals(GifProblem.MALFORMED, failure(bits.blocks(), 2, 4).problem)
        val undefined = BitWriter()
        undefined.code(4, 3); undefined.code(1, 3); undefined.code(7, 3)
        assertEquals(GifProblem.MALFORMED, failure(undefined.blocks(), 2, 4).problem)
        val early = BitWriter()
        early.code(4, 3); early.code(1, 3); early.code(5, 3)
        assertEquals(GifProblem.MALFORMED, failure(early.blocks(), 2, 4).problem)
        val kwk = BitWriter()
        kwk.code(4, 3); kwk.code(1, 3); kwk.code(6, 3); kwk.code(5, 3)
        assertArrayEquals(intArrayOf(1, 1, 1), decode(kwk.blocks(), 2, 3))
    }

    private fun decode(blocks: ByteArray, size: Int, count: Int): IntArray {
        val out = ByteArray(count)
        GifLzwDecoder().decode(GifCursor(GifBytes.of(blocks), 0), size, out, count, 0)
        return IntArray(count) { out[it].toInt() and 0xff }
    }

    private fun failure(blocks: ByteArray, size: Int, count: Int): GifError =
        assertThrows<GifFault> { decode(blocks, size, count) }.error

    private class BitWriter {
        private val out = ByteArrayOutputStream()
        private var datum = 0
        private var bits = 0
        fun code(value: Int, size: Int) {
            datum = datum or (value shl bits)
            bits += size
            while (bits >= 8) { out.write(datum and 0xff); datum = datum ushr 8; bits -= 8 }
        }
        fun blocks(): ByteArray {
            if (bits > 0) out.write(datum and 0xff)
            val data = out.toByteArray()
            return byteArrayOf(data.size.toByte()) + data + 0
        }
    }
}

internal fun hex(text: String): ByteArray = text.split(' ').filter(String::isNotBlank).map { it.toInt(16).toByte() }.toByteArray()
