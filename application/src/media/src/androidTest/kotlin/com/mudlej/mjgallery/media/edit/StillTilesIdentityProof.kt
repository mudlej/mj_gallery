package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.media.privacy.ImageContainer
import java.io.File
import java.io.FileInputStream
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillTilesIdentityProof {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val fixtures = StillFixtures(context)
    private val margins = listOf(0, 1, 2, 4, 8, 16, 32)

    @After fun cleanUp() = fixtures.cleanUp()

    private class Reference(val width: Int, val height: Int, val values: IntArray, val alpha: Boolean, val space: android.graphics.ColorSpace)

    private class Outcome(val served: Boolean, val matches: Boolean?, val rects: Int, val wrong: Int, val wrongPixels: Long, val maxDiff: Int) {
        val identical get() = served && wrong == 0 && matches == true
        override fun toString() = if (!served) "whole" else "rects=$rects wrong=$wrong px=$wrongPixels max=$maxDiff check=$matches"
    }

    private fun log(line: String) {
        Log.i(TAG, line)
        instrumentation.sendStatus(0, android.os.Bundle().apply { putString("stream", "$TAG $line\n") })
    }

    private fun reference(file: File): Reference {
        val decoded = StillDecoder.decode(resolver, fixtures.uri(file))
        val bitmap = decoded.bitmap
        StillDecoder.relabel(bitmap, StillDecoder.srgb())
        val values = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(values, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return Reference(bitmap.width, bitmap.height, values, bitmap.hasAlpha(), decoded.colorSpace).also { bitmap.recycle() }
    }

    private fun container(file: File) = FileInputStream(file).channel.use { checkNotNull(ImageContainer.sniff(it)) }

    private fun pulled(name: String): File? {
        val target = fixtures.file(name)
        val pipe = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/photo-s2/p1/$name")
        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input -> target.outputStream().use { input.copyTo(it) } }
        return target.takeIf { it.length() > 0 }
    }

    private fun asset(name: String): File = fixtures.file(name).also { file ->
        instrumentation.context.assets.open(name).use { input -> file.outputStream().use { input.copyTo(it) } }
    }

    private fun oriented(source: File, orientation: Int): File = fixtures.file("o$orientation-${source.name}").also { file ->
        source.copyTo(file, overwrite = true)
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
    }

    private fun rectangles(width: Int, height: Int, seed: Int): List<EditCrop> {
        val random = Random(seed)
        val out = ArrayList<EditCrop>()
        fun grid(w: Int, h: Int) {
            var y = 0
            while (y < height) {
                var x = 0
                while (x < width) {
                    out += EditCrop(x, y, minOf(width, x + w), minOf(height, y + h))
                    x += w
                }
                y += h
            }
        }
        listOf(64 to 64, 100 to 37, 257 to 129, width to 16, width to 113, width / 3 + 1 to height / 2 + 1).forEach { (w, h) ->
            grid(maxOf(1, w), maxOf(1, h))
        }
        (listOf(0, width - 1) + List(30) { random.nextInt(width) }).forEach { out += EditCrop(it, 0, it + 1, height) }
        (listOf(0, height - 1) + List(30) { random.nextInt(height) }).forEach { out += EditCrop(0, it, width, it + 1) }
        repeat(120) {
            val left = random.nextInt(width)
            val top = random.nextInt(height)
            out += EditCrop(left, top, left + 1 + random.nextInt(width - left), top + 1 + random.nextInt(height - top))
        }
        return out
    }

    private fun evaluate(file: File, margin: Int, reference: Reference): Outcome {
        val uri = fixtures.uri(file)
        val header = StillHeaders.read(ImageDecoder.createSource(file))
        assertEquals("${file.name} size", reference.width to reference.height, header.width to header.height)
        assertEquals("${file.name} space", reference.space, header.colorSpace)
        val container = container(file)
        val tiles = RegionTiles.open(resolver, uri, container, header, RegionPolicy(margin, RegionTiles.alignment(container)))
            ?: return Outcome(false, null, 0, 0, 0, 0)
        tiles.use {
            val matches = try {
                tiles.matchesWholeDecode(ImageDecoder.createSource(file))
            } catch (failure: Exception) {
                log("${file.name} check threw $failure")
                false
            }
            var wrong = 0
            var wrongPixels = 0L
            var maxDiff = 0
            val rects = rectangles(reference.width, reference.height, file.name.hashCode())
            for (rect in rects) {
                val buffer = IntArray(rect.width * rect.height)
                tiles.region(rect).use { region ->
                    assertEquals("${file.name} alpha", reference.alpha, region.alpha)
                    region.read(rect, buffer)
                }
                var bad = 0
                for (i in buffer.indices) {
                    val expected = reference.values[(rect.top + i / rect.width) * reference.width + rect.left + i % rect.width]
                    if (expected != buffer[i]) {
                        bad++
                        for (shift in intArrayOf(24, 16, 8, 0)) {
                            maxDiff = maxOf(maxDiff, kotlin.math.abs((expected ushr shift and 0xff) - (buffer[i] ushr shift and 0xff)))
                        }
                    }
                }
                if (bad > 0) wrong++
                wrongPixels += bad
            }
            val inner = EditCrop(reference.width / 4, reference.height / 4, reference.width * 3 / 4, reference.height * 3 / 4)
            tiles.region(EditCrop(0, 0, reference.width, reference.height)).use { region ->
                val buffer = IntArray(inner.width * inner.height)
                region.read(inner, buffer)
                val expected = IntArray(buffer.size) { reference.values[(inner.top + it / inner.width) * reference.width + inner.left + it % inner.width] }
                if (!expected.contentEquals(buffer)) wrong++
            }
            return Outcome(true, matches, rects.size + 1, wrong, wrongPixels, maxDiff)
        }
    }

    private fun diagnose(name: String, file: File) {
        val header = StillHeaders.read(ImageDecoder.createSource(file))
        @Suppress("DEPRECATION")
        FileInputStream(file).use { stream ->
            val decoder = BitmapRegionDecoder.newInstance(stream.fd, false) ?: return log("$name diag: no region decoder")
            val options = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inPremultiplied = false
                inPreferredColorSpace = header.colorSpace
            }
            val bitmap = decoder.decodeRegion(Rect(0, 0, decoder.width, decoder.height), options)
            log("$name diag: header=${header.colorSpace.name} region=${bitmap?.config} ${bitmap?.colorSpace?.name} alpha=${bitmap?.hasAlpha()} " +
                "${bitmap?.width}x${bitmap?.height} stored=${decoder.width}x${decoder.height}")
            bitmap?.recycle()
            decoder.recycle()
        }
    }

    private fun search(name: String, file: File): Int? {
        val reference = reference(file)
        for (margin in margins) {
            val outcome = try {
                evaluate(file, margin, reference)
            } catch (failure: Exception) {
                log("$name margin=$margin threw $failure")
                diagnose(name, file)
                return null
            }
            log("$name ${container(file)} ${reference.width}x${reference.height} margin=$margin $outcome")
            if (!outcome.served) return null
            if (outcome.identical) return margin
        }
        return null
    }

    private fun sources(): List<Pair<String, File>> {
        val out = ArrayList<Pair<String, File>>()
        out += "jpeg-device-420" to fixtures.write("device.jpg", 1001, 667, fixtures.photo(1001, 667, 1), Bitmap.CompressFormat.JPEG, 90)
        out += "png-opaque" to fixtures.write("opaque.png", 1001, 667, fixtures.photo(1001, 667, 2), Bitmap.CompressFormat.PNG)
        out += "png-alpha" to fixtures.write("alpha.png", 513, 257, fixtures.noise(513, 257, 3, alpha = true), Bitmap.CompressFormat.PNG,
            alpha = true)
        out += "png-p3" to fixtures.write("p3.png", 301, 203, fixtures.noise(301, 203, 4), Bitmap.CompressFormat.PNG,
            space = android.graphics.ColorSpace.get(android.graphics.ColorSpace.Named.DISPLAY_P3))
        out += "webp-lossy" to fixtures.write("lossy.webp", 1001, 667, fixtures.photo(1001, 667, 5), Bitmap.CompressFormat.WEBP_LOSSY, 90)
        out += "webp-lossy-alpha" to fixtures.write("lossy-alpha.webp", 513, 257, fixtures.noise(513, 257, 6, alpha = true),
            Bitmap.CompressFormat.WEBP_LOSSY, 90, alpha = true)
        out += "webp-lossless" to fixtures.write("lossless.webp", 1001, 667, fixtures.noise(1001, 667, 7), Bitmap.CompressFormat.WEBP_LOSSLESS)
        out += "webp-lossless-alpha" to fixtures.write("lossless-alpha.webp", 513, 257, fixtures.noise(513, 257, 8, alpha = true),
            Bitmap.CompressFormat.WEBP_LOSSLESS, alpha = true)
        val photo = fixtures.photo(1001, 667, 9)
        HeicFixture.write(fixtures.file("grid.heic"), 1000, 666) { x, y -> photo[y * 1001 + x] }?.let { out += "heic-grid-512" to it }
            ?: log("heic: no encoder")
        HeicFixture.write(fixtures.file("single.heic"), 512, 512) { x, y -> photo[y * 1001 + x] }?.let { out += "heic-single-512" to it }
        listOf("j444.jpg", "j422.jpg", "j420.jpg", "jprog.jpg", "jtiny.jpg", "a420.avif", "a444.avif").forEach { name ->
            pulled(name)?.let { out += "host-$name" to it } ?: log("missing pushed fixture $name")
        }
        out += "asset-privacy-still.avif" to asset("privacy-still.avif")
        return out.filter { (name, file) ->
            try {
                ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)).recycle()
                true
            } catch (failure: Exception) {
                log("$name not decodable on API ${Build.VERSION.SDK_INT}: $failure")
                false
            }
        }
    }

    @Test fun regionTilesEqualTheFullDecode() {
        log("API ${Build.VERSION.SDK_INT}")
        val found = LinkedHashMap<String, Int?>()
        val sources = sources()
        for ((name, file) in sources) found[name] = search(name, file)
        val orientable = sources.filter { (name, _) -> name.startsWith("jpeg") || name.startsWith("host-j4") || name.startsWith("host-j420") ||
            name.startsWith("host-jprog") || name == "webp-lossy" || name == "png-opaque" || name == "heic-grid-512" }
        for ((name, file) in orientable) for (tag in 2..8) {
            val variant = try {
                oriented(file, tag)
            } catch (failure: Exception) {
                log("$name o$tag not writable: $failure")
                continue
            }
            val reference = reference(variant)
            val candidates = listOfNotNull(0, found[name]).distinct()
            for (margin in candidates) {
                val outcome = runCatching { evaluate(variant, margin, reference) }
                log("$name o$tag ${reference.width}x${reference.height} margin=$margin ${outcome.getOrNull() ?: outcome.exceptionOrNull()}")
            }
        }
        val photo = fixtures.photo(1000, 666, 12)
        for (rotation in listOf(90, 180, 270)) {
            val file = HeicFixture.write(fixtures.file("r$rotation.heic"), 1000, 666, rotation = rotation) { x, y -> photo[y * 1000 + x] } ?: continue
            val reference = reference(file)
            val policy = checkNotNull(RegionTiles.policy(ImageContainer.HEIC))
            val outcome = evaluate(file, policy.margin, reference)
            log("heic irot=$rotation ${reference.width}x${reference.height} production $outcome")
            assertTrue("rotated HEIC served wrong: $outcome", !outcome.served || outcome.matches == false || outcome.identical)
        }
        log("summary " + found.entries.joinToString { "${it.key}=${it.value ?: "none"}" })
        val production = sources.mapNotNull { (name, file) ->
            val reference = reference(file)
            val margin = RegionTiles.policy(container(file))?.margin ?: return@mapNotNull null
            val outcome = runCatching { evaluate(file, margin, reference) }.getOrElse { return@mapNotNull name to it.toString() }
            (name to outcome.toString()).takeUnless { !outcome.served || outcome.identical }
        }
        assertTrue("production margins not identical: $production", production.isEmpty())
    }

    @Test fun regionDecoderAcceptsTruncatedFilesWhereTheFullDecodeRefuses() {
        val good = fixtures.write("full.jpg", 1001, 667, fixtures.photo(1001, 667, 11), Bitmap.CompressFormat.JPEG, 90)
        val cut = fixtures.truncate(good, "cut.jpg", (good.length() / 2).toInt())
        val refused = runCatching { ImageDecoder.decodeBitmap(ImageDecoder.createSource(cut)).recycle() }.isFailure
        @Suppress("DEPRECATION")
        val bottom = FileInputStream(cut).use { stream ->
            BitmapRegionDecoder.newInstance(stream.fd, false)?.let { decoder ->
                decoder.decodeRegion(Rect(0, 600, 1001, 667), BitmapFactory.Options()).also { decoder.recycle() }
            }
        }
        log("truncated: full decode refused=$refused region bottom=${bottom?.let { "${it.width}x${it.height}" }}")
        bottom?.recycle()
        val header = StillHeaders.read(ImageDecoder.createSource(cut))
        val check = RegionTiles.open(resolver, fixtures.uri(cut), ImageContainer.JPEG, header, RegionPolicy(0))?.use {
            runCatching { it.matchesWholeDecode(ImageDecoder.createSource(cut)) }
        }
        log("truncated: region check=$check")
        assertTrue(refused)
        assertTrue("$check", check == null || check.isFailure || check.getOrNull() == false)
    }

    private companion object {
        const val TAG = "StillTilesProof"
    }
}
