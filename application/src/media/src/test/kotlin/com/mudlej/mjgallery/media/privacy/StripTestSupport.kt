package com.mudlej.mjgallery.media.privacy

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption.READ
import java.nio.file.StandardOpenOption.WRITE
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.fail

internal fun bin(build: ByteWriter.() -> Unit): ByteArray = ByteWriter().apply(build).toByteArray()

internal fun ascii(value: String): ByteArray = value.latin1()

internal fun <T> withFile(content: ByteArray, block: (FileChannel) -> T): T {
    val path = Files.createTempFile("strip", ".bin")
    return try {
        Files.write(path, content)
        FileChannel.open(path, READ).use(block)
    } finally {
        Files.deleteIfExists(path)
    }
}

internal fun ContainerStrip.stripBytes(input: ByteArray, staleOutput: ByteArray = ByteArray(0)): ByteArray {
    val source = Files.createTempFile("strip-in", ".bin")
    val target: Path = Files.createTempFile("strip-out", ".bin")
    return try {
        Files.write(source, input)
        Files.write(target, staleOutput)
        FileChannel.open(source, READ).use { input -> FileChannel.open(target, READ, WRITE).use { strip(input, it) } }
        Files.readAllBytes(target)
    } finally {
        Files.deleteIfExists(source)
        Files.deleteIfExists(target)
    }
}

internal fun ContainerStrip.inspectBytes(bytes: ByteArray) = withFile(bytes) { inspect(it) }

internal fun assertRejected(block: () -> Unit) {
    assertThrows(StripRejected::class.java) { block() }
}

internal fun ContainerStrip.assertStripRejected(input: ByteArray) = assertRejected { stripBytes(input) }

internal fun ContainerStrip.assertInspectRejected(input: ByteArray) = assertRejected { inspectBytes(input) }

internal fun ByteArray.indexOf(needle: ByteArray, from: Int = 0): Int =
    (from..size - needle.size).firstOrNull { start -> needle.indices.all { this[start + it] == needle[it] } } ?: -1

internal fun assertAbsent(haystack: ByteArray, vararg needles: String) {
    for (needle in needles) {
        if (haystack.indexOf(ascii(needle)) >= 0) fail<Unit>("Found '$needle' in output")
    }
}

internal fun assertBytes(expected: ByteArray, actual: ByteArray) {
    assertEquals(expected.toList(), actual.toList())
}

internal fun concat(vararg parts: ByteArray): ByteArray = bin { parts.forEach { bytes(it) } }

internal fun privateExif(orientation: Int): ByteArray {
    val make = ascii("SecretCam\u0000")
    val date = ascii("2024:05:06 07:08:09\u0000")
    val thumbnail = concat(byteArrayOf(0xFF.toByte(), 0xD8.toByte()), ascii("THUMBNAILDATA"), byteArrayOf(0xFF.toByte(), 0xD9.toByte()))
    val ifd0 = 8
    val makeAt = ifd0 + 2 + 4 * 12 + 4
    val dateAt = makeAt + make.size
    val gpsAt = dateAt + date.size
    val latitudeAt = gpsAt + 2 + 2 * 12 + 4
    val ifd1 = latitudeAt + 24
    val thumbnailAt = ifd1 + 2 + 2 * 12 + 4
    return bin {
        ascii("MM"); u16(42); u32(ifd0.toLong())
        u16(4)
        entry(0x010F, 2, make.size.toLong(), makeAt.toLong())
        u16(0x0112); u16(3); u32(1); u16(orientation); u16(0)
        entry(0x0132, 2, date.size.toLong(), dateAt.toLong())
        entry(0x8825, 4, 1, gpsAt.toLong())
        u32(ifd1.toLong())
        bytes(make); bytes(date)
        u16(2)
        u16(0x0001); u16(2); u32(2); ascii("N"); u8(0); u16(0)
        entry(0x0002, 5, 3, latitudeAt.toLong())
        u32(0)
        u32(0x12345678); u32(1); u32(0x2468ACE0); u32(1); u32(0x13579BDF); u32(1)
        u16(2)
        entry(0x0201, 4, 1, thumbnailAt.toLong())
        entry(0x0202, 4, 1, thumbnail.size.toLong())
        u32(0)
        bytes(thumbnail)
    }
}

internal val PRIVATE_NEEDLES = arrayOf("SecretCam", "2024:05:06", "THUMBNAILDATA")

internal fun assertNoPrivateExif(output: ByteArray) {
    assertAbsent(output, *PRIVATE_NEEDLES)
    if (output.indexOf(bin { u32(0x12345678) }) >= 0) fail<Unit>("Found GPS latitude in output")
}

private fun ByteWriter.entry(tag: Int, type: Int, count: Long, value: Long) {
    u16(tag); u16(type); u32(count); u32(value)
}
