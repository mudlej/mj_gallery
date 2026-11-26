package com.mudlej.mjgallery.media.edit.gif

import java.io.ByteArrayOutputStream

private const val MAX_CODES = 4096

internal class GifLzwDecoder {
    private val prefix = ShortArray(MAX_CODES)
    private val suffix = ByteArray(MAX_CODES)
    private val stack = ByteArray(MAX_CODES + 1)

    fun decode(cursor: GifCursor, minCodeSize: Int, out: ByteArray, count: Int, frame: Int) {
        val clear = 1 shl minCodeSize
        val end = clear + 1
        var size = minCodeSize + 1
        var mask = (1 shl size) - 1
        var next = clear + 2
        var old = -1
        var first = 0
        var datum = 0
        var bits = 0
        var block = 0
        var written = 0
        while (written < count) {
            while (bits < size) {
                if (block == 0) {
                    block = cursor.byte()
                    if (block == 0) fault(GifProblem.MALFORMED, "Frame $frame image data ends after $written of $count pixels")
                }
                datum = datum or (cursor.byte() shl bits)
                bits += 8
                block--
            }
            var code = datum and mask
            datum = datum ushr size
            bits -= size
            if (code == clear) {
                size = minCodeSize + 1
                mask = (1 shl size) - 1
                next = clear + 2
                old = -1
                continue
            }
            if (code == end) fault(GifProblem.MALFORMED, "Frame $frame image data ends after $written of $count pixels")
            if (old == -1) {
                if (code > clear) fault(GifProblem.MALFORMED, "Frame $frame starts with an undefined code")
                out[written++] = code.toByte()
                old = code
                first = code
                continue
            }
            val incoming = code
            var top = 0
            if (code > next || (code == next && next >= MAX_CODES)) fault(GifProblem.MALFORMED, "Frame $frame has an undefined code")
            if (code == next) {
                stack[top++] = first.toByte()
                code = old
            }
            while (code > end) {
                stack[top++] = suffix[code]
                code = prefix[code].toInt()
            }
            first = code
            stack[top++] = code.toByte()
            if (next < MAX_CODES) {
                prefix[next] = old.toShort()
                suffix[next] = first.toByte()
                next++
                if (next and mask == 0 && next < MAX_CODES) {
                    size++
                    mask = (1 shl size) - 1
                }
            }
            while (top > 0 && written < count) out[written++] = stack[--top]
            old = incoming
        }
    }
}

internal object GifLzwEncoder {
    fun encode(indices: ByteArray, count: Int, minCodeSize: Int, out: ByteArrayOutputStream) {
        require(count > 0 && minCodeSize in 2..8)
        out.write(minCodeSize)
        val sink = BlockSink(out)
        val clear = 1 shl minCodeSize
        val keys = IntArray(TABLE)
        val values = IntArray(TABLE)
        keys.fill(-1)
        var size = minCodeSize + 1
        var next = clear + 2
        sink.code(clear, size)
        var prefix = indices[0].toInt() and 0xff
        for (position in 1 until count) {
            val symbol = indices[position].toInt() and 0xff
            val key = (prefix shl 8) or symbol
            var slot = (key * HASH) ushr (32 - TABLE_BITS)
            while (keys[slot] != -1 && keys[slot] != key) slot = (slot + 1) and (TABLE - 1)
            if (keys[slot] == key) {
                prefix = values[slot]
                continue
            }
            sink.code(prefix, size)
            if (next < MAX_CODES) {
                keys[slot] = key
                values[slot] = next
                if (next == 1 shl size) size++
                next++
            } else {
                sink.code(clear, size)
                keys.fill(-1)
                size = minCodeSize + 1
                next = clear + 2
            }
            prefix = symbol
        }
        sink.code(prefix, size)
        if (next == 1 shl size && size < 12) size++
        sink.code(clear + 1, size)
        sink.finish()
    }

    private class BlockSink(private val out: ByteArrayOutputStream) {
        private val block = ByteArray(255)
        private var length = 0
        private var datum = 0
        private var bits = 0

        fun code(code: Int, size: Int) {
            datum = datum or (code shl bits)
            bits += size
            while (bits >= 8) {
                put(datum and 0xff)
                datum = datum ushr 8
                bits -= 8
            }
        }

        fun finish() {
            if (bits > 0) put(datum and 0xff)
            flush()
            out.write(0)
        }

        private fun put(value: Int) {
            block[length++] = value.toByte()
            if (length == block.size) flush()
        }

        private fun flush() {
            if (length == 0) return
            out.write(length)
            out.write(block, 0, length)
            length = 0
        }
    }

    private const val TABLE_BITS = 13
    private const val TABLE = 1 shl TABLE_BITS
    private const val HASH = -0x61c88647
}
