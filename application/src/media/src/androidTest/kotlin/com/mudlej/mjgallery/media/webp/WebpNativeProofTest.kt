package com.mudlej.mjgallery.media.webp

import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipFile
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class WebpNativeProofTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val fixtures = WebpFixtures(instrumentation.targetContext)

    @After fun cleanUp() = fixtures.cleanUp()

    private fun report(line: String) {
        Log.i("WebpProof", line)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "WebpProof $line\n") })
    }

    @Test fun theBridgeIsPackagedForFourAbisWith16KibSegmentsAndLoadsHere() {
        val apks = listOf(instrumentation.context.applicationInfo.sourceDir, instrumentation.targetContext.applicationInfo.sourceDir)
        val apk = apks.map(::File).first { candidate -> ZipFile(candidate).use { it.getEntry("lib/x86_64/libmjwebp.so") != null } }
        ZipFile(apk).use { zip ->
            for (abi in listOf("arm64-v8a", "armeabi-v7a", "x86", "x86_64")) {
                val entry = zip.getEntry("lib/$abi/libmjwebp.so")
                assertNotNull("lib/$abi/libmjwebp.so", entry)
                val elf = zip.getInputStream(entry).use { it.readBytes() }
                val segments = loadSegments(elf)
                assertTrue("$abi has LOAD segments", segments.isNotEmpty())
                segments.forEach { (offset, address, align) ->
                    assertTrue("$abi align $align", align >= 16384 && align and (align - 1) == 0L)
                    assertEquals("$abi offset/address", address % 16384, offset % 16384)
                }
                report("$abi ${elf.size} bytes, ${segments.size} LOAD segments, min align ${segments.minOf { it.third }}")
            }
        }
        val animation = fixtures.open(fixtures.file("lossy-keyframes.webp"))
        animation.use { assertEquals(12, it.facts.frames.size) }
        report("loaded on ${Build.SUPPORTED_ABIS.first()} (API ${Build.VERSION.SDK_INT})")
    }

    @Test fun everyFrameEqualsLibwebpsOwnPictureInOrderAndBySeeking() {
        val random = Random(5)
        for (reference in fixtures.references) {
            fixtures.open(fixtures.file(reference.name)).use { animation ->
                val facts = animation.facts
                assertEquals(reference.name, reference.width to reference.height, facts.width to facts.height)
                assertEquals(reference.name, reference.loop, facts.loopCount)
                assertEquals(reference.name, reference.durations, facts.frames.map { it.durationMs })
                val ordered = WebpCompositor(animation)
                facts.frames.indices.forEach { index ->
                    assertEquals("${reference.name} frame $index", reference.pictures[index], WebpFixtures.hash(checkNotNull(ordered.picture(index))))
                }
                val seeking = WebpCompositor(animation, 4L * facts.canvasPixels * 2)
                repeat(40) {
                    val index = random.nextInt(facts.frames.size)
                    assertEquals("${reference.name} seek $index", reference.pictures[index], WebpFixtures.hash(checkNotNull(seeking.picture(index))))
                }
                report("${reference.name}: ${facts.frames.size} frames equal WebPAnimDecoder's, keys ${facts.keyFrames.count { it }}")
            }
        }
    }

    @Test fun damagedFilesAreRefusedOrDecodeWithoutCrashing() {
        val random = Random(9)
        var refused = 0
        var opened = 0
        var failedFrames = 0
        for (reference in fixtures.references) {
            val bytes = fixtures.bytes(reference.name)
            val cases = (1 until bytes.size step 7).map { bytes.copyOf(it) } + List(60) {
                bytes.copyOf().also { copy -> repeat(1 + random.nextInt(4)) { copy[random.nextInt(copy.size)] = random.nextInt(256).toByte() } }
            } + listOf(bytes + ByteArray(5), bytes.copyOf().also { it[4] = 0x7f })
            cases.forEachIndexed { index, case ->
                val file = fixtures.file("damaged-$index-${reference.name}", case)
                val result = android.os.ParcelFileDescriptor.open(file, android.os.ParcelFileDescriptor.MODE_READ_ONLY).use { WebpAnimation.open(it) }
                result.fold({ refused++ }, { animation ->
                    opened++
                    animation.use {
                        val compositor = WebpCompositor(it)
                        it.facts.frames.indices.forEach { frame -> if (compositor.picture(frame) == null) failedFrames++ }
                    }
                })
                file.delete()
            }
        }
        report("damaged inputs: refused $refused, opened $opened, frames that failed to decode $failedFrames")
        assertTrue(refused > 0)
    }

    private fun loadSegments(elf: ByteArray): List<Triple<Long, Long, Long>> {
        val buffer = ByteBuffer.wrap(elf).order(ByteOrder.LITTLE_ENDIAN)
        val wide = elf[4].toInt() == 2
        val table = if (wide) buffer.getLong(32) else buffer.getInt(28).toLong() and 0xffffffffL
        val size = buffer.getShort(if (wide) 54 else 42).toInt() and 0xffff
        val count = buffer.getShort(if (wide) 56 else 44).toInt() and 0xffff
        return (0 until count).mapNotNull { index ->
            val at = (table + index * size).toInt()
            if (buffer.getInt(at) != 1) return@mapNotNull null
            if (wide) Triple(buffer.getLong(at + 8), buffer.getLong(at + 16), buffer.getLong(at + 48))
            else Triple(buffer.getInt(at + 4).toLong() and 0xffffffffL, buffer.getInt(at + 8).toLong() and 0xffffffffL,
                buffer.getInt(at + 28).toLong() and 0xffffffffL)
        }
    }
}
