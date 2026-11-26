package com.mudlej.mjgallery.media.edit

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

object StrokePoints {
    const val VERSION = 1
    const val MAX_POINTS = 1 shl 20
    private const val MAGIC = 0x4d4a5350
    private const val ONE = 65535.0

    fun bounds(points: List<ImagePoint>): ImageRect {
        require(points.isNotEmpty())
        return ImageRect(points.minOf { it.x }, points.minOf { it.y }, points.maxOf { it.x }, points.maxOf { it.y })
    }

    fun encode(points: List<ImagePoint>, bounds: ImageRect = bounds(points)): ByteArray {
        require(points.size in 1..MAX_POINTS)
        val out = ByteArrayOutputStream(9 + 4 * points.size)
        DataOutputStream(out).use { data ->
            data.writeInt(MAGIC)
            data.writeByte(VERSION)
            data.writeInt(points.size)
            for (point in points) {
                data.writeShort(fraction(point.x, bounds.left, bounds.width))
                data.writeShort(fraction(point.y, bounds.top, bounds.height))
            }
        }
        return out.toByteArray()
    }

    fun decode(bytes: ByteArray): FloatArray? = try {
        DataInputStream(bytes.inputStream()).use { data ->
            if (data.readInt() != MAGIC || data.readUnsignedByte() != VERSION) return null
            val count = data.readInt()
            if (count !in 1..MAX_POINTS || bytes.size != 9 + 4 * count) return null
            FloatArray(2 * count) { (data.readUnsignedShort() / ONE).toFloat() }
        }
    } catch (_: IOException) {
        null
    }

    private fun fraction(value: Float, start: Float, length: Float): Int =
        if (length <= 0f) 0 else (((value - start) / length).toDouble().coerceIn(0.0, 1.0) * ONE + 0.5).toInt()
}

data class MarkTextBody(val text: String, val rightToLeft: Boolean, val locale: String) {
    val lines: List<String> get() = text.split('\n')

    fun encode(): ByteArray {
        val out = ByteArrayOutputStream()
        DataOutputStream(out).use { data ->
            data.writeInt(MAGIC)
            data.writeByte(VERSION)
            data.writeByte(if (rightToLeft) 1 else 0)
            val tag = locale.toByteArray(Charsets.UTF_8)
            data.writeShort(tag.size)
            data.write(tag)
            val body = text.toByteArray(Charsets.UTF_8)
            data.writeInt(body.size)
            data.write(body)
        }
        return out.toByteArray()
    }

    companion object {
        const val VERSION = 1
        const val MAX_CHARS = 2000
        private const val MAGIC = 0x4d4a5458

        fun decode(bytes: ByteArray): MarkTextBody? = try {
            DataInputStream(bytes.inputStream()).use { data ->
                if (data.readInt() != MAGIC || data.readUnsignedByte() != VERSION) return null
                val flags = data.readUnsignedByte()
                if (flags and 1.inv() != 0) return null
                val tag = ByteArray(data.readUnsignedShort()).also { data.readFully(it) }
                val size = data.readInt()
                if (size < 0 || size > 4 * MAX_CHARS || size != data.available()) return null
                val text = ByteArray(size).also { data.readFully(it) }.toString(Charsets.UTF_8)
                MarkTextBody(text, flags and 1 != 0, tag.toString(Charsets.UTF_8))
            }
        } catch (_: IOException) {
            null
        }
    }
}
