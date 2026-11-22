package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.Rect
import android.os.Build
import android.util.Half
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.random.Random
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeepPngProof {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val fixtures = StillFixtures(instrumentation.targetContext)
    private val probe = DeepProbe(instrumentation, TAG)

    @After fun cleanUp() = fixtures.cleanUp()

    private class Ramp(val name: String, val file: File, val channels: Int, val rampPixels: Int)

    private fun ramps(): List<Ramp> {
        val n = 65536
        fun perm(i: Int, k: Int, c: Int) = (i * k + c) and 0xffff
        val grey = IntArray(n) { it }
        val rgb = IntArray(3 * n) { val i = it / 3; when (it % 3) { 0 -> i; 1 -> 65535 - i; else -> perm(i, 40503, 0) } }
        val rgba = IntArray(4 * 2 * n) {
            val p = it / 4
            val i = p % n
            if (p < n) when (it % 4) { 0 -> i; 1 -> 65535 - i; 2 -> perm(i, 40503, 0); else -> 65535 }
            else when (it % 4) { 3 -> perm(i, 25033, 12345); else -> 40000 }
        }
        val p3 = iccProfile(ColorSpace.get(ColorSpace.Named.DISPLAY_P3))
        val adobe = iccProfile(ColorSpace.get(ColorSpace.Named.ADOBE_RGB))
        return listOf(
            Ramp("grey16", DeepPngFixture.write(fixtures.file("grey16.png"), 256, 256, DeepPngFixture.GREY, grey), 1, n),
            Ramp("rgb16", DeepPngFixture.write(fixtures.file("rgb16.png"), 256, 256, DeepPngFixture.RGB, rgb), 3, n),
            Ramp("rgba16", DeepPngFixture.write(fixtures.file("rgba16.png"), 256, 512, DeepPngFixture.RGBA, rgba), 4, n),
            Ramp("rgb16+P3", DeepPngFixture.write(fixtures.file("rgb16p3.png"), 256, 256, DeepPngFixture.RGB, rgb, icc = p3), 3, n),
            Ramp("rgb16+AdobeRGB", DeepPngFixture.write(fixtures.file("rgb16adobe.png"), 256, 256, DeepPngFixture.RGB, rgb, icc = adobe), 3, n),
        )
    }

    @Test fun p1WhatAndroidReads() {
        probe.log("API ${Build.VERSION.SDK_INT}")
        for (ramp in ramps()) {
            val stored = DeepPngFixture.read(ramp.file)
            probe.log("${ramp.name}: file depth=${stored.bitDepth} type=${stored.colorType} chunks=${stored.chunks}")
            for ((name, decode) in probe.decoders(ramp.file, region = true)) {
                val raw = probe.measure(name, decode) ?: continue
                val levels = (0 until 4).map { raw.levels(it, 0, ramp.rampPixels) }
                val alpha = if (ramp.name == "rgba16") " alphaRampLevels=${raw.levels(3, ramp.rampPixels, 2 * ramp.rampPixels)}" else ""
                probe.log("  $name: ${raw.describe()} rampLevels=$levels$alpha ${accuracy(ramp, stored, raw)}")
            }
            val still = StillDecoder.decode(instrumentation.targetContext.contentResolver, fixtures.uri(ramp.file))
            probe.log("  StillDecoder: config=${still.bitmap.config} space=${still.colorSpace.name} depthReduced=${still.depthReduced}")
            still.bitmap.recycle()
        }
    }

    private fun accuracy(ramp: Ramp, stored: PngSamples, raw: RawPixels): String {
        if (raw.config != Bitmap.Config.RGBA_F16) return ""
        var maxError = 0.0
        var nearest = 0
        var outside = 0
        for (i in 0 until ramp.rampPixels) {
            val v = stored.samples[i * stored.channels]
            val h = RawPixels.half(raw.channels[0][i])
            if (h < 0.0 || h > 1.0) outside++
            maxError = maxOf(maxError, abs(h * 65535 - v))
            if (raw.channels[0][i] == (Half.toHalf(v / 65535f).toInt() and 0xffff)) nearest++
        }
        return "ch0 maxErrU16=${"%.2f".format(maxError)} nearestHalf=$nearest/${ramp.rampPixels} outside01=$outside"
    }

    @Test fun p2WhatAndroidWrites() {
        probe.log("API ${Build.VERSION.SDK_INT}")
        for (ramp in ramps()) {
            val configs = mutableListOf<Pair<String, () -> Bitmap>>("ImageDecoder" to { probe.imageDecoder(ramp.file) })
            if (Build.VERSION.SDK_INT >= 33) configs += "BitmapFactory 1010102" to { probe.factory(ramp.file, Bitmap.Config.RGBA_1010102) }
            for ((name, decode) in configs) {
                val bitmap = try {
                    decode()
                } catch (failure: Throwable) {
                    probe.log("${ramp.name} $name: failed $failure")
                    continue
                }
                val first = RawPixels.of(bitmap)
                for (format in listOf(Bitmap.CompressFormat.PNG, Bitmap.CompressFormat.WEBP_LOSSLESS, Bitmap.CompressFormat.JPEG)) {
                    val out = fixtures.file("${ramp.name}-$name-${format.name}.out".replace(' ', '_'))
                    val written = out.outputStream().use { bitmap.compress(format, 100, it) }
                    if (!written) {
                        probe.log("${ramp.name} $name -> $format: compress returned false")
                        continue
                    }
                    val again = probe.measure("re-decode") { probe.imageDecoder(out) } ?: continue
                    val png = if (format == Bitmap.CompressFormat.PNG) DeepPngFixture.read(out) else null
                    val fileInfo = png?.let { p ->
                        val levels = (0 until p.channels).map { p.levels(it) }
                        "file depth=${p.bitDepth} type=${p.colorType} chunks=${p.chunks.filter { it != "IDAT" }} levels=$levels ${sourceKept(ramp, p)}"
                    } ?: ""
                    probe.log("${ramp.name} $name(${first.describe()}) -> $format: $fileInfo re-decode ${again.describe()} " +
                        "exactRoundTrip=${roundTrip(first, again)} ${writtenRule(first, png)}")
                }
                bitmap.recycle()
            }
        }
    }

    private fun sourceKept(ramp: Ramp, written: PngSamples): String {
        val stored = DeepPngFixture.read(ramp.file)
        if (written.channels < 1 || written.width != stored.width || written.height != stored.height) return ""
        var same = 0
        for (i in 0 until ramp.rampPixels) if (stored.samples[i * stored.channels] == written.samples[i * written.channels]) same++
        return "sourceSamplesKept=$same/${ramp.rampPixels}"
    }

    private fun roundTrip(first: RawPixels, again: RawPixels): String {
        if (first.config != again.config || first.width != again.width || first.height != again.height) return "no(config ${again.config})"
        var differing = 0
        for (c in 0 until 4) for (i in first.channels[c].indices) if (first.channels[c][i] != again.channels[c][i]) differing++
        return if (differing == 0) "yes" else "no($differing samples)"
    }

    private fun writtenRule(first: RawPixels, png: PngSamples?): String {
        if (png == null || png.bitDepth != 16 || first.config != Bitmap.Config.RGBA_F16) return ""
        var mismatched = 0
        val channels = minOf(png.channels, 3)
        for (i in 0 until first.width * first.height) for (c in 0 until channels) {
            val expected = (RawPixels.half(first.channels[c][i]).coerceIn(0.0, 1.0) * 65535).roundToInt()
            if (png.samples[i * png.channels + c] != expected) mismatched++
        }
        return "writtenIsRoundHalfTimes65535Mismatches=$mismatched"
    }

    @Test fun p2HalfRoundTrip() {
        probe.log("API ${Build.VERSION.SDK_INT}")
        for (named in listOf(ColorSpace.Named.EXTENDED_SRGB, ColorSpace.Named.LINEAR_EXTENDED_SRGB, ColorSpace.Named.DISPLAY_P3)) {
            val space = ColorSpace.get(named)
            val count = ONE + 1
            val side = 124
            val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.RGBA_F16, false, space)
            val buffer = java.nio.ByteBuffer.allocate(bitmap.rowBytes * side).order(java.nio.ByteOrder.nativeOrder())
            for (i in 0 until side * side) {
                val h = minOf(i, ONE).toShort()
                for (c in 0 until 3) buffer.putShort(i * 8 + 2 * c, h)
                buffer.putShort(i * 8 + 6, ONE.toShort())
            }
            bitmap.copyPixelsFromBuffer(buffer)
            var current = RawPixels.of(bitmap)
            val target: (android.graphics.ImageDecoder) -> Unit = { it.setTargetColorSpace(space) }
            for (cycle in 1..4) {
                val out = fixtures.file("halves-$named-$cycle.png")
                out.outputStream().use { check(bitmapOf(current, space).let { b -> b.compress(Bitmap.CompressFormat.PNG, 100, it).also { b.recycle() } }) }
                val png = DeepPngFixture.read(out)
                val again = RawPixels.of(android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(out)) { d, _, _ ->
                    d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                    d.isUnpremultipliedRequired = true
                    target(d)
                })
                var same = 0
                var moved = 0
                var maxUlps = 0
                val histogram = sortedMapOf<Int, Int>()
                for (i in 0 until count) {
                    val before = current.channels[0][i]
                    val after = again.channels[0][i]
                    if (before == after) same++ else moved++
                    val ulps = after - before
                    histogram[ulps] = (histogram[ulps] ?: 0) + 1
                    maxUlps = maxOf(maxUlps, abs(ulps))
                }
                probe.log("$named cycle $cycle: written depth=${png.bitDepth} type=${png.colorType} sBIT=${png.sbit} " +
                    "re-decode ${again.describe()} halvesUnchanged=$same/$count moved=$moved maxUlps=$maxUlps ulpHistogram=$histogram " +
                    "fileLevels=${png.levels(0)}")
                current = again
            }
            bitmap.recycle()
        }
    }

    @Test fun p2HalvesThatSurviveASave() {
        probe.log("API ${Build.VERSION.SDK_INT}")
        for (named in listOf(ColorSpace.Named.EXTENDED_SRGB, ColorSpace.Named.DISPLAY_P3, ColorSpace.Named.ADOBE_RGB)) {
            val space = ColorSpace.get(named)
            val all = IntArray(ONE + 1) { it }
            val back = saveAndDecode(all, space, "fixed-$named")
            val fixed = all.filter { back[it] == it }
            val snapped = IntArray(all.size) { h ->
                val at = fixed.binarySearch(h).let { if (it >= 0) it else -it - 1 }
                val value = RawPixels.half(h)
                listOfNotNull(fixed.getOrNull(at - 1), fixed.getOrNull(at)).minByOrNull { abs(RawPixels.half(it) - value) } ?: 0
            }
            val once = saveAndDecode(snapped, space, "snapped1-$named")
            val twice = saveAndDecode(once, space, "snapped2-$named")
            val top = fixed.filter { RawPixels.half(it) >= 0.5 }.map { RawPixels.half(it) * 65535 }
            val gap = top.zipWithNext { a, b -> b - a }.maxOrNull() ?: 0.0
            val largestStep = fixed.map { RawPixels.half(it) * 65535 }.zipWithNext { a, b -> b - a }.maxOrNull() ?: 0.0
            probe.log("$named: unchanged=${fixed.size}/${all.size} hash=${fixed.fold(17L) { acc, v -> acc * 31 + v }} " +
                "snappedExactOnce=${once.contentEquals(snapped)} snappedExactTwice=${twice.contentEquals(snapped)} " +
                "largestGapAboveHalfU16=${"%.1f".format(gap)} largestGapU16=${"%.1f".format(largestStep)} levelsAboveHalf=${top.size}")
        }
    }

    private fun saveAndDecode(halves: IntArray, space: ColorSpace, name: String): IntArray {
        val side = 124
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.RGBA_F16, false, space)
        val buffer = java.nio.ByteBuffer.allocate(bitmap.rowBytes * side).order(java.nio.ByteOrder.nativeOrder())
        for (i in 0 until side * side) {
            val h = halves[minOf(i, halves.size - 1)].toShort()
            for (c in 0 until 3) buffer.putShort(i * 8 + 2 * c, h)
            buffer.putShort(i * 8 + 6, ONE.toShort())
        }
        bitmap.copyPixelsFromBuffer(buffer)
        val out = fixtures.file("$name.png")
        out.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
        val decoded = android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(out)) { d, _, _ ->
            d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
            d.isUnpremultipliedRequired = true
            d.setTargetColorSpace(space)
        }
        val raw = RawPixels.of(decoded).also { decoded.recycle() }
        check(raw.config == Bitmap.Config.RGBA_F16)
        return IntArray(halves.size) { raw.channels[0][it] }
    }

    private fun bitmapOf(raw: RawPixels, space: ColorSpace): Bitmap {
        val bitmap = Bitmap.createBitmap(raw.width, raw.height, Bitmap.Config.RGBA_F16, false, space)
        val buffer = java.nio.ByteBuffer.allocate(bitmap.rowBytes * raw.height).order(java.nio.ByteOrder.nativeOrder())
        for (i in 0 until raw.width * raw.height) for (c in 0 until 4) buffer.putShort(i * 8 + 2 * c, raw.channels[c][i].toShort())
        bitmap.copyPixelsFromBuffer(buffer)
        return bitmap
    }

    @Test fun p3RegionsEqualFullDecode() {
        probe.log("API ${Build.VERSION.SDK_INT}")
        val random = Random(8)
        val width = 1203
        val height = 911
        for (type in listOf(DeepPngFixture.RGB, DeepPngFixture.RGBA, DeepPngFixture.GREY)) {
            val channels = channels(type)
            val samples = IntArray(width * height * channels) { i ->
                val p = i / channels
                val x = p % width
                val y = p / width
                ((x * 53 + y * 31) * 7 + random.nextInt(0, 2048) + (i % channels) * 9000) and 0xffff
            }
            val file = DeepPngFixture.write(fixtures.file("noise-$type.png"), width, height, type, samples)
            val whole = RawPixels.of(probe.imageDecoder(file).also { probe.log("type=$type full decode ${RawPixels.of(it).describe()}") })
            val configs = mutableListOf<Bitmap.Config?>(null, Bitmap.Config.RGBA_F16)
            if (Build.VERSION.SDK_INT >= 33) configs += Bitmap.Config.RGBA_1010102
            for (config in configs) {
                var wrong = 0
                var rects = 0
                var described = ""
                for (rect in rectangles(width, height, random)) {
                    val region = try {
                        probe.region(file, config, rect)
                    } catch (failure: Throwable) {
                        described = "failed $failure"
                        break
                    }
                    val raw = RawPixels.of(region).also { region.recycle() }
                    described = raw.describe()
                    rects++
                    if (!sameAs(whole, rect, raw)) wrong++
                }
                probe.log("type=$type region config=$config: $described rects=$rects notIdentical=$wrong")
            }
            for (sample in listOf(2, 4)) {
                val reduced = probe.measure("sampled") { probe.imageDecoder(file, sample = sample) } ?: continue
                val region = probe.measure("region sampled") { probe.region(file, Bitmap.Config.RGBA_F16, null, sample) } ?: continue
                val equal = reduced.width == region.width && reduced.height == region.height && reduced.config == region.config &&
                    (0 until 4).all { reduced.channels[it].contentEquals(region.channels[it]) }
                probe.log("type=$type sample=$sample full ${reduced.describe()} ${reduced.width}x${reduced.height} region ${region.describe()} " +
                    "${region.width}x${region.height} equal=$equal")
            }
        }
    }

    private fun rectangles(width: Int, height: Int, random: Random): List<Rect> {
        val out = ArrayList<Rect>()
        out += Rect(0, 0, width, height)
        out += Rect(0, 0, width, 1)
        out += Rect(0, height - 1, width, height)
        out += Rect(width - 1, 0, width, height)
        repeat(40) {
            val left = random.nextInt(0, width - 1)
            val top = random.nextInt(0, height - 1)
            out += Rect(left, top, random.nextInt(left + 1, width + 1), random.nextInt(top + 1, height + 1))
        }
        for (band in 0 until 7) out += Rect(0, height * band / 7, width, height * (band + 1) / 7)
        return out
    }

    private fun sameAs(whole: RawPixels, rect: Rect, region: RawPixels): Boolean {
        if (region.config != whole.config || region.width != rect.width() || region.height != rect.height()) return false
        for (y in 0 until rect.height()) for (x in 0 until rect.width()) {
            val i = (rect.top + y) * whole.width + rect.left + x
            val j = y * region.width + x
            for (c in 0 until 4) if (whole.channels[c][i] != region.channels[c][j]) return false
        }
        return true
    }

    private companion object {
        const val TAG = "DeepPngProof"
        const val ONE = 0x3C00
    }
}
