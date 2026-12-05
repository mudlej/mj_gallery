package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.os.Build
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import java.io.File
import java.lang.reflect.InvocationTargetException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HideExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)
    private val width = 1600
    private val height = 1200
    private val source = PixelSize(width, height)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun log(text: String) = Log.i("HideExport", "API${Build.VERSION.SDK_INT} $text")

    private fun area(id: Long, style: HideStyle, l: Float, t: Float, r: Float, b: Float, shape: EditShape = EditShape.RECTANGLE,
        color: Int = OPAQUE_BLACK, strength: Int = 0) = HideArea(id, shape, ImageRect(l, t, r, b), style, strength, color)

    private val hides = listOf(
        area(1, HideStyle.REDACT, 201f, 153f, 777f, 501f),
        area(2, HideStyle.REDACT, 900f, 300f, 1400f, 900f, EditShape.ELLIPSE, color = -1),
        area(3, HideStyle.PIXELATE, 600f, 400f, 1000f, 800f, strength = 20),
        area(4, HideStyle.BLUR, 100f, 700f, 500f, 1100f, EditShape.ELLIPSE),
        area(5, HideStyle.REDACT, 1450f, 1000f, 1480f, 1021f, color = 0xff808080.toInt()),
    )
    private val recipe = EditRecipe(EditCrop(40, 30, 1560, 1170), EditOrientation(1, true), ToneColor(contrast = 30, exposure = 15),
        finish = EditFinish(vignette = 40, grain = 25, grainSeed = 3), hides = hides)

    private fun sourceFile(output: StillOutput): File? {
        val values = fixtures.photo(width, height, 11).also { v -> for (i in v.indices) if ((i / width + i % width) % 7 == 0) v[i] = v[i] xor 0x00ffffff }
        if (!output.heifFamily) return fixtures.write("hide-source.${output.extension}", width, height, values, checkNotNull(output.format), 95)
        if (StillWriters.support(output, fixtures.staging.apply { mkdirs() }) == null) return null
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, false, fixtures.srgb)
        bitmap.setPixels(values, 0, width, 0, 0, width, height)
        return fixtures.file("hide-source.${output.extension}").also {
            StillWriters.of(output).write(bitmap, fixtures.srgb, it, null)
            bitmap.recycle()
        }
    }

    private fun decoded(file: File): IntArray {
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isUnpremultipliedRequired = true
            decoder.setTargetColorSpace(fixtures.srgb)
        }
        return IntArray(bitmap.width * bitmap.height).also { bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height); bitmap.recycle() }
    }

    @Test fun aRedactedAreaIsItsColourInTheSavedFileOfEveryFormatTheDeviceWrites() = runBlocking {
        val outputs = listOf(StillOutput.PNG, StillOutput.WEBP_LOSSLESS, StillOutput.JPEG, StillOutput.WEBP_LOSSY, StillOutput.HEIC, StillOutput.AVIF)
        val written = mutableListOf<StillOutput>()
        for (output in outputs) {
            val file = sourceFile(output)
            if (file == null) {
                log("$output not written on this device")
                continue
            }
            val staged = core.export(fixtures.uri(file), null, recipe).value()
            if (staged.mimeType != output.mimeType) { log("$output saved as ${staged.mimeType}"); core.discard(staged.file); continue }
            written += output
            val size = EditGeometry.displaySize(recipe.crop.width, recipe.crop.height, recipe.orientation)
            val values = decoded(staged.file)
            val targets = HideTargets(recipe, source, HideCheck.tolerance(output))
            targets.judge(EditCrop(0, 0, size.width, size.height), values)
            val result = targets.result()
            log("$output checked ${result.checked} largest ${result.largest}")
            assertTrue("$output ${result.checked} ${result.largest}", result.passed && result.checked.all { it > 0 })
            if (output == StillOutput.PNG || output == StillOutput.WEBP_LOSSLESS) {
                val exact = HideTargets(recipe, source, HideTolerance(0, 0))
                exact.judge(EditCrop(0, 0, size.width, size.height), values)
                assertEquals(0, exact.result().largest)
            }
            core.discard(staged.file)
        }
        log("formats written: $written")
        assertTrue(written.containsAll(listOf(StillOutput.PNG, StillOutput.JPEG, StillOutput.WEBP_LOSSY, StillOutput.WEBP_LOSSLESS)))
    }

    private val items = HashMap<ContentHash, ByteArray>()
    private val contents = EditContents { items[it] }

    private fun brushed(id: Long, style: HideStyle, points: List<ImagePoint>, color: Int = OPAQUE_BLACK): HideArea {
        val bytes = StrokePoints.encode(points)
        val hash = ContentHash(java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        items[hash] = bytes
        return HideArea(id, EditShape.STROKE, StrokePoints.bounds(points), style, 10, color, hash, 0.06f)
    }

    @Test fun aBrushedRedactIsItsColourInTheSavedFileAndAnUnreadableStrokeRefusesTheExport() = runBlocking {
        val path = listOf(ImagePoint(200f, 200f), ImagePoint(700f, 260f), ImagePoint(900f, 800f), ImagePoint(400f, 950f), ImagePoint(1300f, 1000f))
        val brush = recipe.copy(hides = listOf(brushed(1, HideStyle.REDACT, path, color = -1),
            brushed(2, HideStyle.BLUR, path.map { ImagePoint(1500f - it.x, it.y) }), area(3, HideStyle.REDACT, 1000f, 100f, 1300f, 300f)))
        val strokes = checkNotNull(HideStrokeLibrary(contents).of(brush))
        val size = EditGeometry.displaySize(brush.crop.width, brush.crop.height, brush.orientation)
        for (output in listOf(StillOutput.PNG, StillOutput.JPEG, StillOutput.WEBP_LOSSY)) {
            val file = checkNotNull(sourceFile(output))
            val staged = core.export(fixtures.uri(file), null, brush, contents = contents).value()
            val values = decoded(staged.file)
            val targets = HideTargets(brush, source, HideCheck.tolerance(output), strokes = strokes)
            targets.judge(EditCrop(0, 0, size.width, size.height), values)
            val result = targets.result()
            log("brushed $output checked ${result.checked} largest ${result.largest} margin ${targets.areas.map { it.margin }}")
            assertTrue("$output ${result.checked} ${result.largest}", result.passed && result.checked.all { it > 10_000 })
            if (output == StillOutput.PNG) {
                val exact = HideTargets(brush, source, HideTolerance(0, 0), strokes = strokes)
                exact.judge(EditCrop(0, 0, size.width, size.height), values)
                assertEquals(0, exact.result().largest)
                val layout = HideLayout.of(brush, source, strokes)
                var redacted = 0L
                for (y in 0 until size.height) for (x in 0 until size.width) {
                    val p = EditGeometry.toSource(x + 0.5, y + 0.5, brush.crop.width, brush.crop.height, brush.orientation)
                    val top = layout.top(p.x + brush.crop.left, p.y + brush.crop.top)
                    if (top >= 0 && layout.places[top].area.style == HideStyle.REDACT) redacted++
                }
                assertEquals("every redacted pixel is judged", redacted, exact.result().checked.sum())
            }
            val plain = core.export(fixtures.uri(file), null, brush.copy(hides = brush.hides.drop(1)), contents = contents).value()
            val refused = runCatching { HideCheck.verify(resolver, plain.file, output, brush, source, strokes = strokes) }.exceptionOrNull()
            assertEquals("$output", EditFailure.VERIFY_FAILED, (refused as? Refusal)?.error?.failure)
            core.discard(plain.file)
            core.discard(staged.file)
        }
        val file = checkNotNull(sourceFile(StillOutput.JPEG))
        assertEquals(EditFailure.UNREADABLE, core.export(fixtures.uri(file), null, brush).leftOrNull()?.failure)
        items[checkNotNull(brush.hides[1].points)] = byteArrayOf(1, 2, 3)
        assertEquals(EditFailure.UNREADABLE, core.export(fixtures.uri(file), null, brush, contents = contents).leftOrNull()?.failure)
    }

    @Test fun aSavedFileWhoseRedactedAreaIsNotItsColourFailsTheCheck() = runBlocking {
        for (output in listOf(StillOutput.PNG, StillOutput.JPEG, StillOutput.WEBP_LOSSY)) {
            val file = checkNotNull(sourceFile(output))
            val plain = core.export(fixtures.uri(file), null, recipe.copy(hides = hides.filter { it.style != HideStyle.REDACT })).value()
            val refused = runCatching { HideCheck.verify(resolver, plain.file, output, recipe, source) }.exceptionOrNull()
            assertEquals("$output", EditFailure.VERIFY_FAILED, (refused as? Refusal)?.error?.failure)
            val hidden = core.export(fixtures.uri(file), null, recipe).value()
            assertTrue("$output", checkNotNull(HideCheck.verify(resolver, hidden.file, output, recipe, source)).passed)
            core.discard(plain.file)
            core.discard(hidden.file)
        }
    }

    @Test fun theGainMapFollowsEachHiddenAreaExactlyWithNoBlocksAround() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34 && UltraHdrMaps.encoderWritesMap)
        val maps = UltraHdrFixtures(fixtures)
        for (channels in listOf(1, 3)) {
            val file = maps.write("hide-hdr-$channels.jpg", 640, 480, maps.map(160, 120, channels, edge = true))
            val picture = PixelSize(640, 480)
            val hdr = EditRecipe(EditCrop(37, 21, 601, 459), EditOrientation(1), ToneColor(exposure = 10), hides = listOf(
                area(1, HideStyle.REDACT, 120f, 150f, 330f, 370f), area(2, HideStyle.BLUR, 400f, 60f, 560f, 260f, EditShape.ELLIPSE)))
            val staged = core.export(fixtures.uri(file), fixtures.uri(file), hdr).value()
            val uri = fixtures.uri(file)
            val prepared = checkNotNull(UltraHdrMaps.prepare(resolver, uri, 640, 480))
            val original = checkNotNull(UltraHdrMaps.read(resolver, uri, prepared))
            val savedSource = checkNotNull(UltraHdrMaps.prepare(resolver, fixtures.uri(staged.file), staged.width, staged.height))
            val saved = checkNotNull(UltraHdrMaps.read(resolver, fixtures.uri(staged.file), savedSource))
            val neutral = GainMapResampler.neutral(NeutralGainMap.encoding(prepared.metadata), channels)
            val expected = GainMapResampler.carry(MarkGainMap.exact(original, picture, MarkGainMap.target(picture), hdr, null, null, neutral),
                640, 480, hdr.crop, hdr.orientation)
            val (largest, mean) = UltraHdrMaps.difference(expected, saved)
            log("gain map $channels channels: ${saved.width}x${saved.height}, largest $largest, mean $mean")
            assertTrue(UltraHdrMaps.matches(expected, saved))
            val output = PixelSize(staged.width, staged.height)
            val layout = HideLayout.of(hdr, picture)
            var redacted = 0
            var furthest = 0
            for (j in 0 until saved.height) for (i in 0 until saved.width) {
                val x = ((i + 0.5) * output.width / saved.width).toInt()
                val y = ((j + 0.5) * output.height / saved.height).toInt()
                val p = EditGeometry.toSource(x + 0.5, y + 0.5, hdr.crop.width, hdr.crop.height, hdr.orientation)
                val sx = p.x + hdr.crop.left
                val sy = p.y + hdr.crop.top
                val top = layout.top(sx, sy)
                if (top < 0 || layout.places[top].area.style != HideStyle.REDACT) continue
                if ((-1..1).any { dy -> (-1..1).any { dx -> layout.top(sx + 3 * dx, sy + 3 * dy) != top } }) continue
                redacted++
                furthest = maxOf(furthest, difference(saved.pixels[j * saved.width + i], neutral, channels))
            }
            assertTrue(redacted > 1_000)
            assertTrue("furthest $furthest", furthest <= 16)
            core.discard(staged.file)
        }
    }

    @Test fun anEmbeddedThumbnailIsNeverSavedAndTheCheckRefusesOne() = runBlocking {
        val plain = fixtures.write("thumb.jpg", width, height, fixtures.photo(width, height, 2), Bitmap.CompressFormat.JPEG, 90).readBytes()
        val withThumbnail = fixtures.file("with-thumbnail.jpg").apply { writeBytes(insertExif(plain, thumbnailExif())) }
        assertTrue(ExifInterface(withThumbnail).hasThumbnail())
        for (policy in EditMetadataPolicy.entries) {
            val staged = core.export(fixtures.uri(withThumbnail), fixtures.uri(withThumbnail), recipe, policy = policy).value()
            assertFalse("$policy", ExifInterface(staged.file).hasThumbnail())
            val injected = fixtures.file("injected-$policy.jpg").apply { writeBytes(insertExif(staged.file.readBytes(), thumbnailExif())) }
            assertTrue(ExifInterface(injected).hasThumbnail())
            val verify = StillEditCore::class.java.declaredMethods.single { it.name == "verify" }.apply { isAccessible = true }
            val metadata = EditMetadata.read(resolver, fixtures.uri(withThumbnail), fixtures.uri(withThumbnail))
            val size = PixelSize(staged.width, staged.height)
            val failure = try {
                verify.invoke(core, injected, StillOutput.JPEG, size, metadata, null)
                null
            } catch (thrown: InvocationTargetException) {
                (thrown.targetException as? Refusal)?.error?.failure
            }
            assertEquals(EditFailure.VERIFY_FAILED, failure)
            core.discard(staged.file)
        }
    }

    private fun difference(a: Int, b: Int, channels: Int): Int = if (channels == 1) abs((a and 0xff) - (b and 0xff)) else
        maxOf(abs(((a shr 16) and 0xff) - ((b shr 16) and 0xff)), abs(((a shr 8) and 0xff) - ((b shr 8) and 0xff)), abs((a and 0xff) - (b and 0xff)))

    private fun thumbnailExif(): ByteArray {
        val thumb = fixtures.write("tiny.jpg", 32, 24, fixtures.photo(32, 24, 9), Bitmap.CompressFormat.JPEG, 80).readBytes()
        val ifd1 = 8 + 2 + 12 + 4
        val thumbAt = ifd1 + 2 + 2 * 12 + 4
        val tiff = ByteBuffer.allocate(thumbAt + thumb.size).order(ByteOrder.LITTLE_ENDIAN)
        fun entry(tag: Int, type: Int, count: Int, value: Int) {
            tiff.putShort(tag.toShort()); tiff.putShort(type.toShort()); tiff.putInt(count); tiff.putInt(value)
        }
        tiff.put("II".toByteArray()).putShort(42).putInt(8)
        tiff.putShort(1)
        entry(0x0112, 3, 1, 1)
        tiff.putInt(ifd1)
        tiff.putShort(2)
        entry(0x0201, 4, 1, thumbAt)
        entry(0x0202, 4, 1, thumb.size)
        tiff.putInt(0)
        tiff.put(thumb)
        val body = "Exif\u0000\u0000".toByteArray(Charsets.US_ASCII) + tiff.array()
        return byteArrayOf(0xff.toByte(), 0xe1.toByte(), ((body.size + 2) shr 8).toByte(), (body.size + 2).toByte()) + body
    }

    private fun insertExif(jpeg: ByteArray, segment: ByteArray) = jpeg.copyOf(2) + segment + jpeg.copyOfRange(2, jpeg.size)
}
