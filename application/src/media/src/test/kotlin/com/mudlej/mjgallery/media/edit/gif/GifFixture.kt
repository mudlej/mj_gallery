package com.mudlej.mjgallery.media.edit.gif

import java.io.ByteArrayOutputStream

internal enum class TestLzw { LITERAL, NO_CLEAR, ENGINE }

internal class GifFixture(
    val width: Int,
    val height: Int,
    global: IntArray? = null,
    version: String = "GIF89a",
    background: Int = 0,
) {
    private val out = ByteArrayOutputStream()

    init {
        out.write(version.toByteArray(Charsets.US_ASCII))
        word(width); word(height)
        out.write(if (global == null) 0 else 0x80 or 0x70 or (bits(global.size) - 1))
        out.write(background)
        out.write(0)
        if (global != null) table(global)
    }

    fun loop(repeats: Int, name: String = "NETSCAPE2.0") = apply {
        out.write(0x21); out.write(0xff); out.write(11); out.write(name.toByteArray(Charsets.US_ASCII))
        out.write(3); out.write(1); word(repeats); out.write(0)
    }

    fun comment(text: String) = extension(0xfe, text.toByteArray())

    fun plainText() = extension(0x01, ByteArray(12) { 1 }, "hi".toByteArray())

    fun application(name: String, vararg data: ByteArray) = apply {
        out.write(0x21); out.write(0xff); out.write(11); out.write(name.toByteArray(Charsets.US_ASCII))
        data.forEach { out.write(it.size); out.write(it) }
        out.write(0)
    }

    fun extension(label: Int, vararg data: ByteArray) = apply {
        out.write(0x21); out.write(label)
        data.forEach { out.write(it.size); out.write(it) }
        out.write(0)
    }

    fun control(delayCs: Int = 10, disposal: Int = 0, transparent: Int = -1, flags: Int = 0) = apply {
        out.write(0x21); out.write(0xf9); out.write(4)
        out.write((disposal shl 2) or flags or if (transparent >= 0) 1 else 0)
        word(delayCs); out.write(maxOf(transparent, 0)); out.write(0)
    }

    fun image(left: Int, top: Int, w: Int, h: Int, indices: IntArray, local: IntArray? = null, interlaced: Boolean = false,
        lzw: TestLzw = TestLzw.LITERAL, minCodeSize: Int? = null) = apply {
        require(indices.size == w * h)
        out.write(0x2c); word(left); word(top); word(w); word(h)
        out.write((if (local != null) 0x80 or (bits(local.size) - 1) else 0) or if (interlaced) 0x40 else 0)
        if (local != null) table(local)
        val ordered = if (interlaced) interlace(indices, w, h) else indices
        val size = minCodeSize ?: maxOf(2, bits((local?.size ?: 256).coerceAtLeast((ordered.maxOrNull() ?: 0) + 1)))
        out.write(size)
        out.write(encode(ordered, size, lzw))
    }

    fun frame(left: Int, top: Int, w: Int, h: Int, indices: IntArray, delayCs: Int = 10, disposal: Int = 0, transparent: Int = -1,
        local: IntArray? = null, interlaced: Boolean = false, lzw: TestLzw = TestLzw.LITERAL) =
        control(delayCs, disposal, transparent).image(left, top, w, h, indices, local, interlaced, lzw)

    fun raw(vararg values: Int) = apply { values.forEach(out::write) }

    fun bytes(trailer: Boolean = true): ByteArray = out.toByteArray().let { if (trailer) it + 0x3b.toByte() else it }

    private fun table(colors: IntArray) {
        val size = 1 shl bits(colors.size)
        for (index in 0 until size) {
            val color = colors.getOrElse(index) { 0 }
            out.write((color shr 16) and 0xff); out.write((color shr 8) and 0xff); out.write(color and 0xff)
        }
    }

    private fun word(value: Int) { out.write(value and 0xff); out.write((value shr 8) and 0xff) }

    companion object {
        fun bits(colors: Int): Int {
            var bits = 1
            while ((1 shl bits) < colors) bits++
            return bits
        }

        fun interlace(indices: IntArray, w: Int, h: Int): IntArray {
            val rows = listOf(0 to 8, 4 to 8, 2 to 4, 1 to 2).flatMap { (start, step) -> (start until h step step).toList() }
            return IntArray(w * h) { indices[rows[it / w] * w + it % w] }
        }

        fun encode(indices: IntArray, minCodeSize: Int, lzw: TestLzw): ByteArray = when (lzw) {
            TestLzw.ENGINE -> ByteArrayOutputStream().also {
                GifLzwEncoder.encode(ByteArray(indices.size) { i -> indices[i].toByte() }, indices.size, minCodeSize, it)
            }.toByteArray().let { it.copyOfRange(1, it.size) }
            else -> Bits().apply {
                val clear = 1 shl minCodeSize
                if (lzw == TestLzw.LITERAL) literal(indices, clear, minCodeSize + 1) else noClear(indices, clear, minCodeSize)
            }.blocks()
        }

        private fun Bits.literal(indices: IntArray, clear: Int, size: Int) {
            var since = 0
            code(clear, size)
            for (value in indices) {
                if (since == clear - 2) { code(clear, size); since = 0 }
                code(value, size)
                since++
            }
            code(clear + 1, size)
        }

        private fun Bits.noClear(indices: IntArray, clear: Int, minCodeSize: Int) {
            val table = HashMap<Long, Int>()
            var next = clear + 2
            var size = minCodeSize + 1
            code(clear, size)
            var prefix = indices[0]
            for (position in 1 until indices.size) {
                val key = (prefix.toLong() shl 8) or indices[position].toLong()
                val found = table[key]
                if (found != null) { prefix = found; continue }
                code(prefix, size)
                if (next < 4096) {
                    table[key] = next
                    if (next == 1 shl size) size++
                    next++
                }
                prefix = indices[position]
            }
            code(prefix, size)
            if (next == 1 shl size && size < 12) size++
            code(clear + 1, size)
        }
    }

    private class Bits {
        private val bytes = ByteArrayOutputStream()
        private var datum = 0L
        private var count = 0

        fun code(value: Int, size: Int) {
            datum = datum or (value.toLong() shl count)
            count += size
            while (count >= 8) { bytes.write((datum and 0xff).toInt()); datum = datum ushr 8; count -= 8 }
        }

        fun blocks(): ByteArray {
            if (count > 0) bytes.write((datum and 0xff).toInt())
            val data = bytes.toByteArray()
            val out = ByteArrayOutputStream()
            data.toList().chunked(255).forEach { chunk -> out.write(chunk.size); out.write(chunk.toByteArray()) }
            out.write(0)
            return out.toByteArray()
        }
    }
}

internal fun opaque(rgb: Int): Int = (0xff shl 24) or rgb

internal fun palette(vararg rgb: Int): IntArray = rgb

internal fun filled(w: Int, h: Int, value: Int) = IntArray(w * h) { value }
