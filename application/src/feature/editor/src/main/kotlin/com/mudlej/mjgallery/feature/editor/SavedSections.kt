package com.mudlej.mjgallery.feature.editor

import java.nio.BufferUnderflowException
import java.nio.ByteBuffer

internal object SavedSections {
    const val VERSION = 1
    private const val MAGIC = 0x4D4A

    fun write(records: List<Map<Int, ByteArray>>): ByteArray {
        val bodies = records.map { record ->
            val size = record.values.sumOf { 6 + it.size }
            ByteBuffer.allocate(size).apply {
                record.toSortedMap().forEach { (tag, bytes) ->
                    require(tag in 1..0xFFFF)
                    putShort(tag.toShort())
                    putInt(bytes.size)
                    put(bytes)
                }
            }.array()
        }
        return ByteBuffer.allocate(7 + bodies.sumOf { 4 + it.size }).apply {
            putShort(MAGIC.toShort())
            put(VERSION.toByte())
            putInt(bodies.size)
            bodies.forEach { putInt(it.size); put(it) }
        }.array()
    }

    fun read(bytes: ByteArray): List<Map<Int, ByteArray>>? = try {
        val buffer = ByteBuffer.wrap(bytes)
        if (buffer.short.toInt() and 0xFFFF != MAGIC) null
        else if (buffer.get().toInt() !in 1..VERSION) null
        else {
            val count = buffer.int
            if (count < 0 || count > buffer.remaining() / 4) null
            else List(count) {
                val size = buffer.int
                if (size < 0 || size > buffer.remaining()) return null
                val end = buffer.position() + size
                val record = HashMap<Int, ByteArray>()
                while (buffer.position() < end) {
                    val tag = buffer.short.toInt() and 0xFFFF
                    val length = buffer.int
                    if (length < 0 || buffer.position() + length > end || tag in record) return null
                    record[tag] = ByteArray(length).also(buffer::get)
                }
                record
            }.takeIf { !buffer.hasRemaining() }
        }
    } catch (_: BufferUnderflowException) {
        null
    }
}
