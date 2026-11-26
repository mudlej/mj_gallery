package com.mudlej.mjgallery.media.edit

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Deflater
import java.util.zip.Inflater

internal class PngSamples(val width: Int, val height: Int, val bitDepth: Int, val colorType: Int, val samples: IntArray,
    val chunks: List<String>, val sbit: List<Int> = emptyList()) {
    val channels: Int get() = channels(colorType)

    fun levels(channel: Int): Int {
        val seen = HashSet<Int>()
        for (i in channel until samples.size step channels) seen += samples[i]
        return seen.size
    }
}

internal object DeepPngFixture {
    const val GREY = 0
    const val RGB = 2
    const val GREY_ALPHA = 4
    const val RGBA = 6

    fun write(file: File, width: Int, height: Int, colorType: Int, samples: IntArray, bitDepth: Int = 16, icc: ByteArray? = null): File {
        val channels = channels(colorType)
        require(samples.size == width * height * channels)
        val bytes = bitDepth / 8
        val row = 1 + width * channels * bytes
        val raw = ByteArray(height * row)
        for (y in 0 until height) {
            for (i in 0 until width * channels) {
                val value = samples[y * width * channels + i]
                val at = y * row + 1 + i * bytes
                if (bytes == 2) {
                    raw[at] = (value shr 8).toByte()
                    raw[at + 1] = value.toByte()
                } else raw[at] = value.toByte()
            }
        }
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        val header = ByteArrayOutputStream().also {
            DataOutputStream(it).apply {
                writeInt(width)
                writeInt(height)
                writeByte(bitDepth)
                writeByte(colorType)
                writeByte(0)
                writeByte(0)
                writeByte(0)
            }
        }.toByteArray()
        chunk(out, "IHDR", header)
        if (icc != null) chunk(out, "iCCP", "ICC".toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0, 0) + deflate(icc))
        chunk(out, "IDAT", deflate(raw))
        chunk(out, "IEND", ByteArray(0))
        file.writeBytes(out.toByteArray())
        return file
    }

    fun read(file: File): PngSamples {
        val bytes = file.readBytes()
        var at = 8
        var width = 0
        var height = 0
        var bitDepth = 0
        var colorType = 0
        val chunks = ArrayList<String>()
        val data = ByteArrayOutputStream()
        var sbit = emptyList<Int>()
        while (at + 8 <= bytes.size) {
            val length = int(bytes, at)
            val type = String(bytes, at + 4, 4, Charsets.US_ASCII)
            chunks += type
            val body = at + 8
            when (type) {
                "IHDR" -> {
                    width = int(bytes, body)
                    height = int(bytes, body + 4)
                    bitDepth = bytes[body + 8].toInt() and 0xff
                    colorType = bytes[body + 9].toInt() and 0xff
                    check(bytes[body + 12].toInt() == 0) { "interlaced" }
                }
                "IDAT" -> data.write(bytes, body, length)
                "sBIT" -> sbit = (0 until length).map { bytes[body + it].toInt() and 0xff }
            }
            at = body + length + 4
            if (type == "IEND") break
        }
        check(bitDepth == 8 || bitDepth == 16) { "bit depth $bitDepth" }
        val channels = channels(colorType)
        val sampleBytes = bitDepth / 8
        val pixelBytes = channels * sampleBytes
        val stride = width * pixelBytes
        val raw = inflate(data.toByteArray(), height * (stride + 1))
        val previous = ByteArray(stride)
        val current = ByteArray(stride)
        val samples = IntArray(width * height * channels)
        for (y in 0 until height) {
            val filter = raw[y * (stride + 1)].toInt()
            System.arraycopy(raw, y * (stride + 1) + 1, current, 0, stride)
            for (i in 0 until stride) {
                val a = if (i >= pixelBytes) current[i - pixelBytes].toInt() and 0xff else 0
                val b = previous[i].toInt() and 0xff
                val c = if (i >= pixelBytes) previous[i - pixelBytes].toInt() and 0xff else 0
                val x = current[i].toInt() and 0xff
                current[i] = when (filter) {
                    0 -> x
                    1 -> x + a
                    2 -> x + b
                    3 -> x + (a + b) / 2
                    4 -> x + paeth(a, b, c)
                    else -> error("filter $filter")
                }.toByte()
            }
            for (i in 0 until width * channels) {
                samples[y * width * channels + i] = if (sampleBytes == 2) {
                    ((current[2 * i].toInt() and 0xff) shl 8) or (current[2 * i + 1].toInt() and 0xff)
                } else current[i].toInt() and 0xff
            }
            System.arraycopy(current, 0, previous, 0, stride)
        }
        return PngSamples(width, height, bitDepth, colorType, samples, chunks, sbit)
    }

    private fun paeth(a: Int, b: Int, c: Int): Int {
        val p = a + b - c
        val pa = kotlin.math.abs(p - a)
        val pb = kotlin.math.abs(p - b)
        val pc = kotlin.math.abs(p - c)
        return if (pa <= pb && pa <= pc) a else if (pb <= pc) b else c
    }

    private fun chunk(out: ByteArrayOutputStream, type: String, body: ByteArray) {
        val name = type.toByteArray(Charsets.US_ASCII)
        DataOutputStream(out).writeInt(body.size)
        out.write(name)
        out.write(body)
        val crc = CRC32().apply {
            update(name)
            update(body)
        }
        DataOutputStream(out).writeInt(crc.value.toInt())
    }

    private fun deflate(data: ByteArray): ByteArray {
        val deflater = Deflater(9)
        deflater.setInput(data)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1 shl 16)
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
        deflater.end()
        return out.toByteArray()
    }

    private fun inflate(data: ByteArray, size: Int): ByteArray {
        val inflater = Inflater()
        inflater.setInput(data)
        val out = ByteArray(size)
        var at = 0
        while (at < size && !inflater.finished()) {
            val read = inflater.inflate(out, at, size - at)
            if (read == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
            at += read
        }
        inflater.end()
        check(at == size) { "inflated $at of $size" }
        return out
    }

    private fun int(bytes: ByteArray, at: Int) = ((bytes[at].toInt() and 0xff) shl 24) or ((bytes[at + 1].toInt() and 0xff) shl 16) or
        ((bytes[at + 2].toInt() and 0xff) shl 8) or (bytes[at + 3].toInt() and 0xff)
}

internal fun channels(colorType: Int): Int = when (colorType) {
    DeepPngFixture.GREY -> 1
    DeepPngFixture.RGB -> 3
    DeepPngFixture.GREY_ALPHA -> 2
    DeepPngFixture.RGBA -> 4
    else -> error("colour type $colorType")
}
