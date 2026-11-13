package com.mudlej.mjgallery.media.privacy

import java.nio.channels.FileChannel

internal object GifStrip : ContainerStrip {
    private val KEPT_APPLICATIONS = setOf("NETSCAPE2.0", "ANIMEXTS1.0")
    private const val IMAGE = 0x2C
    private const val EXTENSION = 0x21
    private const val TRAILER = 0x3B
    private const val CONTROL = 0xF9
    private const val APPLICATION = 0xFF

    private class Block(val start: Long, val end: Long, val keep: Boolean)

    override fun strip(source: FileChannel, output: FileChannel) {
        output.position(0)
        blocks(source).filter { it.keep }.forEach { source.copyRange(output, it.start, it.end - it.start) }
        output.finishOutput()
    }

    override fun inspect(file: FileChannel) {
        val blocks = blocks(file)
        if (blocks.any { !it.keep }) throw StripRejected("Unexpected GIF extension")
        if (blocks.last().end != file.size()) throw StripRejected("Data after GIF trailer")
    }

    private fun blocks(file: FileChannel): List<Block> {
        if (file.size() < 13) throw StripRejected("Not a GIF")
        val header = file.readFully(0, 13)
        val signature = String(header, 0, 6, Charsets.ISO_8859_1)
        if (signature != "GIF87a" && signature != "GIF89a") throw StripRejected("Not a GIF")
        val headerEnd = 13L + colorTable(header[10].toInt())
        if (headerEnd > file.size()) throw StripRejected("Truncated color table")
        val blocks = mutableListOf(Block(0, headerEnd, true))
        val cursor = ChannelCursor(file, headerEnd)
        var images = 0
        while (true) {
            val start = cursor.position
            val keep = when (cursor.require()) {
                IMAGE -> {
                    val descriptor = cursor.bytes(9)
                    cursor.skip(colorTable(descriptor[8].toInt()))
                    if (cursor.require() !in 1..12) throw StripRejected("Bad LZW code size at $start")
                    skipSubBlocks(cursor)
                    images++
                    true
                }
                EXTENSION -> extension(cursor, start)
                TRAILER -> {
                    if (images == 0) throw StripRejected("GIF without images")
                    blocks += Block(start, cursor.position, true)
                    return blocks
                }
                else -> throw StripRejected("Unexpected GIF block at $start")
            }
            blocks += Block(start, cursor.position, keep)
        }
    }

    private fun extension(cursor: ChannelCursor, start: Long): Boolean = when (cursor.require()) {
        CONTROL -> {
            if (cursor.require() != 4) throw StripRejected("Bad graphic control at $start")
            cursor.skip(4)
            if (cursor.require() != 0) throw StripRejected("Bad graphic control at $start")
            true
        }
        APPLICATION -> {
            if (cursor.require() != 11) throw StripRejected("Bad application extension at $start")
            val identifier = String(cursor.bytes(11), Charsets.ISO_8859_1)
            if (identifier in KEPT_APPLICATIONS) {
                loopSubBlocks(cursor, start)
                true
            } else {
                skipSubBlocks(cursor)
                false
            }
        }
        else -> {
            skipSubBlocks(cursor)
            false
        }
    }

    private fun loopSubBlocks(cursor: ChannelCursor, start: Long) {
        while (true) {
            val length = cursor.require()
            if (length == 0) return
            val data = cursor.bytes(length)
            val valid = (length == 3 && data[0] == 1.toByte()) || (length == 5 && data[0] == 2.toByte())
            if (!valid) throw StripRejected("Unexpected loop extension data at $start")
        }
    }

    private fun skipSubBlocks(cursor: ChannelCursor) {
        while (true) {
            val length = cursor.require()
            if (length == 0) return
            cursor.skip(length.toLong())
        }
    }

    private fun colorTable(packed: Int): Long = if (packed and 0x80 != 0) 3L shl ((packed and 7) + 1) else 0L
}
