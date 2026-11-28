package com.mudlej.mjgallery

import java.io.ByteArrayOutputStream

internal fun createViewerTestGif(infinite: Boolean): ByteArray {
    val output = ByteArrayOutputStream()
    fun raw(vararg bytes: Int) = bytes.forEach(output::write)
    fun word(value: Int) = raw(value and 255, value shr 8)
    fun frame(colorIndex: Int) {
        raw(0x21, 0xf9, 4, 0)
        word(50)
        raw(0, 0)
        raw(0x2c)
        repeat(2) { word(0) }
        repeat(2) { word(1) }
        raw(0, 2, 2, if (colorIndex == 0) 0x44 else 0x4c, 0x01, 0)
    }
    output.write("GIF89a".toByteArray(Charsets.US_ASCII))
    word(1); word(1)
    raw(0x80, 0, 0)
    raw(0, 0, 0, 255, 64, 32)
    if (infinite) {
        raw(0x21, 0xff, 11)
        output.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        raw(3, 1, 0, 0, 0)
    }
    frame(0)
    frame(1)
    raw(0x3b)
    return output.toByteArray()
}
