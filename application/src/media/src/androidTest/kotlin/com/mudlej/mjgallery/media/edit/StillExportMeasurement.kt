package com.mudlej.mjgallery.media.edit

import android.app.ActivityManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Bundle
import android.os.Debug
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.media.privacy.ImageContainer
import java.io.File
import java.io.FileInputStream
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillExportMeasurement {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun log(line: String) {
        Log.i(TAG, line)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "$TAG $line\n") })
    }

    private fun pulled(name: String): File? {
        val target = fixtures.file(name)
        if (target.length() > 0) return target
        val pipe = instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/photo-s2/p2/$name")
        ParcelFileDescriptor.AutoCloseInputStream(pipe).use { input -> target.outputStream().use { input.copyTo(it, 1 shl 20) } }
        return target.takeIf { it.length() > 0 } ?: null.also { log("missing $name") }
    }

    private fun available(): Long {
        val info = ActivityManager.MemoryInfo()
        checkNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(info)
        return info.availMem - info.threshold
    }

    private class Peak(val millis: Long, val nativePeak: Long, val javaPeak: Long, val rssPeak: Long, val base: Long) {
        override fun toString() = "time=${millis}ms peakNativeJava=${mb(nativePeak + javaPeak)}MB (native=${mb(nativePeak)} java=${mb(javaPeak)}) " +
            "aboveBase=${mb(nativePeak + javaPeak - base)}MB rss=${mb(rssPeak)}MB"
    }

    private fun <T> measured(block: () -> T): Pair<T, Peak> {
        System.gc()
        System.runFinalization()
        val runtime = Runtime.getRuntime()
        val base = Debug.getNativeHeapAllocatedSize() + runtime.totalMemory() - runtime.freeMemory()
        val running = AtomicBoolean(true)
        var nativePeak = 0L
        var javaPeak = 0L
        var both = 0L
        var rss = 0L
        val page = 4096L
        val sampler = Thread {
            while (running.get()) {
                val native = Debug.getNativeHeapAllocatedSize()
                val java = runtime.totalMemory() - runtime.freeMemory()
                if (native + java > both) {
                    both = native + java
                    nativePeak = native
                    javaPeak = java
                }
                val resident = runCatching { File("/proc/self/statm").readText().split(' ')[1].toLong() * page }.getOrDefault(0)
                if (resident > rss) rss = resident
                SystemClock.sleep(2)
            }
        }.apply { start() }
        val start = SystemClock.elapsedRealtime()
        try {
            val value = block()
            return value to Peak(SystemClock.elapsedRealtime() - start, nativePeak, javaPeak, rss, base)
        } finally {
            running.set(false)
            sampler.join()
        }
    }

    private fun dims(file: File): PixelSize = StillHeaders.read(ImageDecoder.createSource(file)).let { PixelSize(it.width, it.height) }

    private fun tone() = ToneColor(exposure = 10, contrast = 15, saturation = 10)

    private fun export(name: String, file: File, recipe: EditRecipe, label: String) = runBlocking {
        val before = available()
        val events = ArrayList<Pair<Int, Long>>()
        val start = SystemClock.elapsedRealtime()
        val (result, peak) = measured {
            runBlocking { core.export(fixtures.uri(file), null, recipe, onProgress = { events += (it ?: -1) to SystemClock.elapsedRealtime() - start }) }
        }
        val tilesEnd = events.dropLast(1).lastOrNull()?.second
        val encodeEnd = events.lastOrNull()?.second
        val percents = "progressEvents=${events.size} firstTile=${events.firstOrNull()?.second}ms tilesDone=${tilesEnd}ms encoded=${encodeEnd}ms"
        val outcome = result.fold({ "refused $it" }, { staged ->
            val verify = measured { StillHeaders.sampled(ImageDecoder.createSource(staged.file),
                StillHeaders.read(ImageDecoder.createSource(staged.file)), StillHeaders.sample(staged.width, staged.height, 4L shl 20)).recycle() }
            core.discard(staged.file)
            "ok ${staged.width}x${staged.height} ${staged.bytes / 1_000_000}MB sampledVerify=${verify.second.millis}ms"
        })
        log("export $name $label available=${mb(before)}MB $peak $percents $outcome")
    }

    private fun legacy(name: String, file: File, recipe: EditRecipe, label: String) {
        val before = available()
        val (result, peak) = measured {
            runCatching {
                val decoded = StillDecoder.decode(resolver, fixtures.uri(file))
                val source = decoded.bitmap
                val crop = recipe.crop
                val size = EditGeometry.displaySize(crop.width, crop.height, recipe.orientation)
                val out = Bitmap.createBitmap(size.width, size.height, Bitmap.Config.ARGB_8888, source.hasAlpha(), StillDecoder.srgb())
                val band = IntArray(crop.width * maxOf(1, minOf(crop.height, (1 shl 20) / crop.width)))
                val turned = IntArray(band.size)
                val rows = band.size / crop.width
                val tables = ToneColorTables.of(recipe.tone)
                var y = 0
                while (y < crop.height) {
                    val count = minOf(rows, crop.height - y)
                    source.getPixels(band, 0, crop.width, crop.left, crop.top + y, crop.width, count)
                    tables.apply(band, 0, crop.width * count)
                    EditGeometry.orientInto(band, crop.width, count, recipe.orientation, turned)
                    val placed = EditGeometry.toDisplay(EditCrop(0, y, crop.width, y + count), crop.width, crop.height, recipe.orientation)
                    out.setPixels(turned, 0, placed.width, placed.left, placed.top, placed.width, placed.height)
                    y += count
                }
                source.recycle()
                val target = fixtures.file("legacy.jpg")
                target.outputStream().buffered(1 shl 20).use { out.compress(Bitmap.CompressFormat.JPEG, 95, it) }
                out.recycle()
                val check = ImageDecoder.decodeBitmap(ImageDecoder.createSource(target)) { d, _, _ -> d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE }
                check.recycle()
                target.delete()
                "ok"
            }.getOrElse { "failed $it" }
        }
        log("legacy $name $label available=${mb(before)}MB $peak $result")
    }

    @Test fun p2JpegExports() {
        for (name in listOf("j12.jpg", "j48.jpg", "j108.jpg", "j200.jpg")) {
            val file = pulled(name) ?: continue
            val size = dims(file)
            val full = EditRecipe(EditCrop(0, 0, size.width, size.height), tone = tone())
            val cropped = EditRecipe(EditCrop(size.width / 10, size.height / 10, size.width * 9 / 10, size.height * 9 / 10), EditOrientation(1), tone())
            export(name, file, full, "tone")
            export(name, file, cropped, "crop80+rotate90+tone")
            file.delete()
        }
    }

    @Test fun p2LegacyJpeg() {
        for (name in listOf("j12.jpg", "j48.jpg", "j108.jpg")) {
            val file = pulled(name) ?: continue
            val size = dims(file)
            legacy(name, file, EditRecipe(EditCrop(size.width / 10, size.height / 10, size.width * 9 / 10, size.height * 9 / 10),
                EditOrientation(1), tone()), "crop80+rotate90+tone")
            file.delete()
        }
    }

    private fun before(source: Long, output: Long, inPlace: Boolean) = 4 * (source + if (inPlace) 0 else output) + (40L shl 20)

    @Test fun p2Ceiling() {
        for (name in listOf("j200.jpg", "j300.jpg")) {
            val file = pulled(name) ?: continue
            val size = dims(file)
            val pixels = size.width.toLong() * size.height
            val recipes = listOf(
                "tone" to EditRecipe(EditCrop(0, 0, size.width, size.height), tone = tone()),
                "rotate90+tone" to EditRecipe(EditCrop(0, 0, size.width, size.height), EditOrientation(1), tone()),
                "crop80+rotate90+tone" to EditRecipe(EditCrop(size.width / 10, size.height / 10, size.width * 9 / 10, size.height * 9 / 10),
                    EditOrientation(1), tone()),
            )
            for ((label, recipe) in recipes) {
                val out = recipe.crop.width.toLong() * recipe.crop.height
                val inPlace = label == "tone"
                log("ceiling $name $label beforeRequired=${mb(before(pixels, out, inPlace))}MB available=${mb(available())}MB")
                export(name, file, recipe, label)
            }
            if (name == "j300.jpg") file.delete()
        }
        val file = pulled("j200.jpg") ?: return
        val size = dims(file)
        legacy("j200.jpg", file, EditRecipe(EditCrop(0, 0, size.width, size.height), EditOrientation(1), tone()), "rotate90+tone")
    }

    @Test fun p2OtherFormats() {
        val heic = fixtures.file("h48.heic")
        val photo = fixtures.photo(1000, 750, 3)
        HeicFixture.write(heic, 8000, 6000) { x, y -> photo[(y / 8) * 1000 + x / 8] } ?: log("heic48 not written")
        for (name in listOf("p48.png", "w48.webp", "wl48.webp", "h48.heic")) {
            val file = if (name == "h48.heic") heic.takeIf { it.exists() } else pulled(name)
            file ?: continue
            val size = dims(file)
            export(name, file, EditRecipe(EditCrop(0, 0, size.width, size.height), tone = tone()), "tone")
            export(name, file, EditRecipe(EditCrop(size.width / 10, size.height / 10, size.width * 9 / 10, size.height * 9 / 10),
                EditOrientation(1), tone()), "crop80+rotate90+tone")
        }
    }

    @Test fun p2BandSweep() {
        val heic = fixtures.file("h48.heic")
        val photo = fixtures.photo(1000, 750, 3)
        HeicFixture.write(heic, 8000, 6000) { x, y -> photo[(y / 8) * 1000 + x / 8] }
        for (name in listOf("j48.jpg", "j108.jpg", "p48.png", "w48.webp", "wl48.webp", "h48.heic")) {
            val file = if (name == "h48.heic") heic.takeIf { it.exists() } else pulled(name)
            file ?: continue
            val container = FileInputStream(file).channel.use { checkNotNull(ImageContainer.sniff(it)) }
            val header = StillHeaders.read(ImageDecoder.createSource(file))
            val policy = checkNotNull(RegionTiles.policy(container))
            for (band in listOf(1L shl 20, 4L shl 20, 16L shl 20, 64L shl 20)) {
                val tiles = checkNotNull(RegionTiles.open(resolver, fixtures.uri(file), container, header, policy))
                val (count, peak) = tiles.use {
                    measured {
                        val bands = StillTilePlanner.bands(EditCrop(0, 0, header.width, header.height), header.width, header.height, tiles.layout,
                            band, policy.margin)
                        bands.forEach { tiles.region(it).close() }
                        bands.size
                    }
                }
                log("sweep $name band=${band shr 20}MP bands=$count decode $peak")
            }
            val check = checkNotNull(RegionTiles.open(resolver, fixtures.uri(file), container, header, policy)).use { tiles ->
                measured { tiles.matchesWholeDecode(ImageDecoder.createSource(file)) }
            }
            log("sweep $name guard=${check.first} ${check.second}")
            val whole = measured { StillDecoder.decode(resolver, fixtures.uri(file)).bitmap.recycle() }
            log("sweep $name fullDecode ${whole.second}")
            if (name != "h48.heic") file.delete()
        }
    }

    @Test fun p3EncoderMemory() {
        val source = pulled("j108.jpg") ?: return
        val header = StillHeaders.read(ImageDecoder.createSource(source))
        val perPixel = HashMap<StillOutput, Double>()
        for ((label, pixels) in listOf("48MP" to PixelSize(8000, 6000), "108MP" to PixelSize(header.width, header.height))) {
            val bitmap = Bitmap.createBitmap(pixels.width, pixels.height, Bitmap.Config.ARGB_8888)
            RegionTiles.open(resolver, fixtures.uri(source), ImageContainer.JPEG, header, RegionPolicy(16))!!.use { tiles ->
                val row = IntArray(pixels.width * 256)
                var y = 0
                while (y < pixels.height) {
                    val rows = minOf(256, pixels.height - y)
                    val rect = EditCrop(0, y, pixels.width, y + rows)
                    tiles.region(rect).use { it.read(rect, row) }
                    bitmap.setPixels(row, 0, pixels.width, 0, y, pixels.width, rows)
                    y += rows
                }
            }
            for (output in StillOutput.entries.filter { it.format != null }) {
                val count = pixels.width.toLong() * pixels.height
                val predicted = perPixel[output]?.let { (it * count).toLong() }
                if (predicted != null && predicted > available() * 9 / 10) {
                    log("encoder $label $output skipped: predicted ${mb(predicted)}MB over available ${mb(available())}MB")
                    continue
                }
                val target = fixtures.file("encoded.${output.extension}")
                val (ok, peak) = measured {
                    runCatching { target.outputStream().buffered(1 shl 20).use { bitmap.compress(checkNotNull(output.format), output.quality, it) } }
                }
                val above = (peak.nativePeak + peak.javaPeak - peak.base).toDouble() / count
                perPixel[output] = maxOf(perPixel[output] ?: 0.0, above)
                log("encoder $label $output ${ok.getOrNull() ?: ok.exceptionOrNull()} $peak bytes=${target.length() / 1_000_000}MB " +
                    "perPixel=${"%.2f".format(above)}")
                target.delete()
            }
            bitmap.recycle()
        }
    }

    private companion object {
        const val TAG = "StillMeasure"
        fun mb(bytes: Long) = bytes / (1 shl 20)
    }
}
