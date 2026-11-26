package com.mudlej.mjgallery.media.edit

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class StillFormatDepthTest {
    private fun png(bitDepth: Int, colorType: Int): StillFormat {
        val bytes = ByteArrayOutputStream()
        bytes.write(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))
        DataOutputStream(bytes).apply {
            writeInt(13)
            writeBytes("IHDR")
            writeInt(64)
            writeInt(48)
            writeByte(bitDepth)
            writeByte(colorType)
            writeByte(0)
            writeByte(0)
            writeByte(0)
            writeInt(0)
            writeInt(0)
            writeBytes("IEND")
            writeInt(0)
        }
        val path = Files.createTempFile("depth", ".png")
        return try {
            Files.write(path, bytes.toByteArray())
            FileChannel.open(path, StandardOpenOption.READ).use { checkNotNull(StillFormat.probe(it)) }
        } finally {
            Files.delete(path)
        }
    }

    @Test fun aSixteenBitPngIsDeepInEveryColourType() {
        for (type in listOf(0, 2, 4, 6)) assertTrue(png(16, type).deep, "type $type")
    }

    @Test fun eightBitAndPalettePngsAreNot() {
        for (type in listOf(0, 2, 4, 6)) assertFalse(png(8, type).deep, "type $type")
        assertFalse(png(8, 3).deep)
        assertFalse(png(1, 0).deep)
        assertEquals(StillOutput.PNG, png(16, 2).output)
    }
}
