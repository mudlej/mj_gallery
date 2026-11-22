package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.os.Bundle
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.media.privacy.ImageContainer
import com.mudlej.mjgallery.media.privacy.isoBoxes
import com.mudlej.mjgallery.media.privacy.readFully
import com.mudlej.mjgallery.media.privacy.HeifMeta
import com.mudlej.mjgallery.media.privacy.verifyCleanImage
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HeifWriterProofTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)
    private val p3: ColorSpace = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
    private val orientations = (0..3).flatMap { listOf(EditOrientation(it, false), EditOrientation(it, true)) }

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun log(line: String) {
        Log.i("S3B", line)
        instrumentation.sendStatus(0, Bundle().apply { putString("stream", "S3B $line\n") })
    }

    private fun scratch() = fixtures.file("scratch").apply { mkdirs() }

    private fun support(output: StillOutput) = StillWriters.support(output, scratch())

    private fun bitmap(width: Int, height: Int, values: IntArray, space: ColorSpace = fixtures.srgb, alpha: Boolean = false): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888, alpha, fixtures.srgb).also {
            if (alpha) it.isPremultiplied = false
            it.setPixels(values, 0, width, 0, 0, width, height)
            if (space != fixtures.srgb) it.setColorSpace(space)
        }

    private fun source(output: StillOutput, name: String, width: Int, height: Int, values: IntArray, space: ColorSpace = fixtures.srgb,
        exif: ByteArray? = null): File {
        val file = fixtures.file("$name.${output.extension}")
        val picture = bitmap(width, height, values, space)
        StillWriters.of(output).write(picture, space, file, exif)
        picture.recycle()
        return file
    }

    private fun raw(file: File): Pixels = fixtures.read(file)

    private fun error(expected: Pixels, actual: Pixels): LossyError {
        assertEquals(expected.width to expected.height, actual.width to actual.height)
        val error = LossyError(expected.width)
        error.add(expected.values, actual.values, expected.height)
        return error
    }

    private suspend fun export(file: File, recipe: EditRecipe, policy: EditMetadataPolicy = EditMetadataPolicy.KEEP,
        choice: StillOutputChoice = StillOutputChoice.PLANNED) = core.export(fixtures.uri(file), fixtures.uri(file), recipe,
        policy = policy, choice = choice)

    private fun structure(file: File): String = RandomAccessFile(file, "r").use { input ->
        val channel = input.channel
        val boxes = channel.isoBoxes(0, channel.size())
        val box = boxes.single { it.type == "meta" }
        val meta = HeifMeta(channel.readFully(box.start, box.size.toInt()))
        "boxes=${boxes.map { it.type }} items=${meta.items.map { it.type }} properties=${meta.properties}"
    }

    private fun roundTrip(output: StillOutput) = runBlocking {
        val writer = support(output)
        assumeTrue("no $output writer on API ${android.os.Build.VERSION.SDK_INT}", writer != null)
        val width = 1100
        val height = 1040
        val file = source(output, "rt", width, height, fixtures.photo(width, height, 11))
        val decoded = raw(file)
        val opened = core.open(fixtures.uri(file), fixtures.uri(file), 4096, 4096).value()
        assertEquals(output.mimeType, opened.source.outputMimeType)
        assertTrue(opened.source.jpegOnFailure)
        assertEquals(writer!!.oddSizes, opened.source.oddSizes)
        assertFalse(EditWarning.FORMAT_CONVERSION in opened.source.warnings)
        opened.close()
        val crops = listOf(EditCrop(0, 0, 511, 511), EditCrop(1, 1, 513, 513), EditCrop(0, 0, 512, 512), EditCrop(30, 7, 1055, 1032),
            EditCrop(0, 0, width, height))
        for (crop in crops) for (orientation in if (crop.width == 1025) orientations else listOf(EditOrientation())) {
            val recipe = EditRecipe(crop, orientation, ToneColor(contrast = 12, warmth = 6))
            val size = EditGeometry.displaySize(crop.width, crop.height, orientation)
            val staged = export(file, recipe).value()
            val odd = size.width % 2 == 1 || size.height % 2 == 1
            val expectedOutput = if (odd && !writer.oddSizes) StillOutput.JPEG else output
            assertEquals("$crop $orientation", expectedOutput.mimeType, staged.mimeType)
            val expected = decoded.crop(crop).oriented(orientation).toned(recipe.tone)
            val measured = error(expected, raw(staged.file))
            log("P1 $output api=${android.os.Build.VERSION.SDK_INT} ${size.width}x${size.height} $orientation -> ${staged.mimeType} $measured")
            if (expectedOutput == output) assertTrue("$crop $orientation $measured", measured.within(StillLossyCheck.BOUND))
            core.discard(staged.file)
        }
    }

    @Test fun p1HeicRoundTripsWithinTheBoundForSizesAroundTheTileGridAndEveryOrientation() = roundTrip(StillOutput.HEIC)

    @Test fun p1AvifRoundTripsWhereTheDeviceHasAnAv1Writer() {
        if (support(StillOutput.AVIF) == null) log("P1 AVIF api=${android.os.Build.VERSION.SDK_INT}: no AV1 writer whose files read back")
        roundTrip(StillOutput.AVIF)
    }

    @Test fun qualityMeasurementsOnNoisePhotoAndFlatFixtures() {
        for (output in listOf(StillOutput.HEIC, StillOutput.AVIF)) {
            if (support(output) == null) continue
            for (quality in listOf(60, 70, 80, 90, 100)) for ((name, values) in listOf("noise" to fixtures.noise(1024, 768, 3),
                "photo" to fixtures.photo(1024, 768, 3), "flat" to IntArray(1024 * 768) { -0x1000000 or 0x3a7fc2 })) {
                val file = fixtures.file("q-$output-$quality-$name.${output.extension}")
                val picture = bitmap(1024, 768, values)
                HeifFamilyWriter(output == StillOutput.AVIF, quality).write(picture, fixtures.srgb, file, null)
                picture.recycle()
                val measured = runCatching { error(Pixels(1024, 768, values, null), raw(file)) }
                log("Q $output api=${android.os.Build.VERSION.SDK_INT} q=$quality $name bytes=${file.length()} " +
                    (measured.getOrNull()?.let { "$it within=${it.within(StillLossyCheck.BOUND)}" } ?: "unreadable ${measured.exceptionOrNull()?.message}"))
            }
        }
    }

    @Test fun theCheckRejectsAShiftedTileAMissingTileAndAWrongColourSpace() {
        assumeTrue(support(StillOutput.HEIC) != null)
        val width = 1024
        val height = 768
        val values = fixtures.photo(width, height, 5).mapIndexed { index, value ->
            if ((index % width / 16 + index / width / 16) % 2 == 0) value else value xor 0x404040
        }.toIntArray()
        val rendered = bitmap(width, height, values)
        fun encoded(name: String, pixels: IntArray, space: ColorSpace = fixtures.srgb): File {
            val file = fixtures.file("$name.heic")
            val picture = bitmap(width, height, pixels, space)
            StillWriters.of(StillOutput.HEIC).write(picture, space, file, null)
            picture.recycle()
            return file
        }
        fun rejected(file: File, space: ColorSpace = fixtures.srgb): Boolean = try {
            StillLossyCheck.verify(resolver, file, rendered, space)
            false
        } catch (refusal: Refusal) {
            refusal.error.failure == EditFailure.VERIFY_FAILED
        }
        log("check correct ${StillLossyCheck.verify(resolver, encoded("correct", values), rendered, fixtures.srgb)}")
        val shifted = IntArray(values.size) { index ->
            val x = index % width
            val y = index / width
            if (x >= 512 && y < 512) values[y * width + (x - 8).coerceAtLeast(512)] else values[index]
        }
        assertTrue("shifted tile", rejected(encoded("shifted", shifted)))
        val missing = IntArray(values.size) { index -> if (index % width >= 512 && index / width >= 512) -0x1000000 else values[index] }
        assertTrue("missing tile", rejected(encoded("missing", missing)))
        assertTrue("untagged file checked as Display P3", rejected(encoded("untagged", values), p3))
        assertTrue("Display P3 file checked as sRGB", rejected(encoded("tagged", values, p3)))
        rendered.recycle()
    }

    @Test fun p2DisplayP3ComesBackDisplayP3WithMatchingRawValues() = runBlocking {
        assumeTrue(support(StillOutput.HEIC) != null)
        val values = fixtures.photo(800, 600, 8)
        val file = source(StillOutput.HEIC, "p3", 800, 600, values, p3)
        assertEquals(p3, StillHeaders.read(ImageDecoder.createSource(file)).colorSpace)
        log("P2 source ${structure(file)}")
        val sourceError = error(Pixels(800, 600, values, p3), raw(file))
        log("P2 source raw error $sourceError")
        assertTrue(sourceError.within(StillLossyCheck.BOUND))
        val recipe = EditRecipe(EditCrop(10, 20, 790, 580), EditOrientation(1), ToneColor(saturation = 10))
        val staged = export(file, recipe).value()
        val pixels = raw(staged.file)
        assertEquals(p3, pixels.colorSpace)
        val measured = error(raw(file).crop(recipe.crop).oriented(recipe.orientation).toned(recipe.tone), pixels)
        log("P2 export api=${android.os.Build.VERSION.SDK_INT} $measured")
        assertTrue(measured.within(StillLossyCheck.BOUND))
    }

    @Test fun p3TheWritersDropTransparency() {
        for (output in listOf(StillOutput.HEIC, StillOutput.AVIF)) {
            if (support(output) == null) continue
            val values = fixtures.photo(256, 256, 4).mapIndexed { index, value -> (value and 0xffffff) or ((index % 256) shl 24) }.toIntArray()
            val file = fixtures.file("alpha.${output.extension}")
            val picture = bitmap(256, 256, values, alpha = true)
            StillWriters.of(output).write(picture, fixtures.srgb, file, null)
            picture.recycle()
            val decoded = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
            log("P3 $output api=${android.os.Build.VERSION.SDK_INT} decodedAlpha=${decoded.hasAlpha()} ${structure(file)}")
            assertFalse(decoded.hasAlpha())
            decoded.recycle()
        }
    }

    @Test fun p5ExifIsCarriedNormalisedAndRemovedOnRequest() = runBlocking {
        assumeTrue(support(StillOutput.HEIC) != null)
        val jpeg = fixtures.minimalExifJpeg("exif", 64, 48, "MakeHeic", "ModelHeic", 6, "2024:03:04 05:06:07")
        val block = RandomAccessFile(jpeg, "r").use { input ->
            com.mudlej.mjgallery.media.privacy.JpegStrip.segments(input.channel).filter { it.marker == 0xE1 }
                .map { com.mudlej.mjgallery.media.privacy.JpegStrip.payload(input.channel, it) }.first()
        }
        val file = source(StillOutput.HEIC, "exif-source", 640, 480, fixtures.photo(640, 480, 9), exif = block)
        assertEquals("MakeHeic", ExifInterface(file).getAttribute(ExifInterface.TAG_MAKE))
        val recipe = EditRecipe(EditCrop(0, 0, 640, 480), EditOrientation(1))
        val kept = export(file, recipe).value()
        val exif = ExifInterface(kept.file)
        log("P5 keep api=${android.os.Build.VERSION.SDK_INT} ${structure(kept.file)} orientation=${exif.getAttribute(ExifInterface.TAG_ORIENTATION)}")
        assertEquals("image/heic", kept.mimeType)
        assertEquals("MakeHeic", exif.getAttribute(ExifInterface.TAG_MAKE))
        assertEquals("2024:03:04 05:06:07", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals(ExifInterface.ORIENTATION_NORMAL, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        assertEquals(kept.width.toString(), exif.getAttribute(ExifInterface.TAG_PIXEL_X_DIMENSION))
        assertFalse(exif.hasThumbnail())
        val plain = source(StillOutput.HEIC, "plain", 640, 480, fixtures.photo(640, 480, 9))
        log("P5 plain privacy ${runCatching { verifyCleanImage(plain, ImageContainer.HEIC) }.exceptionOrNull()?.message ?: "passes"}")
        val removed = export(file, recipe, EditMetadataPolicy.REMOVE).value()
        log("P5 remove ${structure(removed.file)}")
        assertEquals(EditMetadataPolicy.REMOVE, removed.metadata)
        val clean = verifyCleanImage(removed.file, ImageContainer.HEIC)
        assertEquals(null, clean.getAttribute(ExifInterface.TAG_MAKE))
        val p3Removed = export(source(StillOutput.HEIC, "p3-remove", 640, 480, fixtures.photo(640, 480, 2), p3), recipe,
            EditMetadataPolicy.REMOVE).value()
        assertEquals(null, verifyCleanImage(p3Removed.file, ImageContainer.HEIC).getAttribute(ExifInterface.TAG_MAKE))
    }

    @Test fun aChosenJpegIsWrittenAsJpegAndTheSourceIsUnchanged() = runBlocking {
        assumeTrue(support(StillOutput.HEIC) != null)
        val file = source(StillOutput.HEIC, "choice", 640, 480, fixtures.photo(640, 480, 1))
        val before = file.readBytes()
        val staged = export(file, EditRecipe(EditCrop(0, 0, 640, 480), tone = ToneColor(contrast = 5)), choice = StillOutputChoice.JPEG).value()
        assertEquals("image/jpeg", staged.mimeType)
        assertEquals("jpg", staged.extension)
        assertTrue(before.contentEquals(file.readBytes()))
        val opened = core.open(fixtures.uri(file), null, 512, 512).value()
        val plan = opened.source.plan(EditRecipe(EditCrop(0, 0, 640, 480)), StillOutputChoice.JPEG)
        assertTrue(EditWarning.FORMAT_CONVERSION in plan.warnings)
        opened.close()
    }

    @Test fun aResultLongerThanTheTextureLimitIsNamedAsJpegBeforeSaving() = runBlocking {
        val limit = GlLimits.maxTextureSize
        assumeTrue(support(StillOutput.HEIC) != null && limit in 1..9000)
        val width = limit + 128
        val file = HeicFixture.write(fixtures.file("wide.heic"), width, 64) { x, y -> -0x1000000 or ((x * 255 / width) shl 16) or (y shl 2) }
        assumeTrue("no HEVC encoder for the fixture", file != null)
        val source = core.open(fixtures.uri(file!!), null, 2048, 2048).value().use { it.source }
        assertEquals(limit, source.maxSide)
        val full = EditRecipe(EditCrop(0, 0, width, 64))
        assertEquals("image/jpeg", source.plan(full).mimeType)
        assertTrue(EditWarning.FORMAT_CONVERSION in source.plan(full).warnings)
        assertEquals("image/heic", source.plan(EditRecipe(EditCrop(0, 0, limit, 64))).mimeType)
        val staged = export(file, full.copy(tone = ToneColor(contrast = 4))).value()
        log("texture limit api=${android.os.Build.VERSION.SDK_INT} limit=$limit ${width}x64 -> ${staged.mimeType}")
        assertEquals("image/jpeg", staged.mimeType)
    }

    @Test fun aDeviceWithoutAWriterNamesTheConversionBeforeSaving() = runBlocking {
        val avif = fixtures.file("still.avif")
        instrumentation.context.assets.open("privacy-still.avif").use { input -> avif.outputStream().use { input.copyTo(it) } }
        val decodable = runCatching { ImageDecoder.decodeBitmap(ImageDecoder.createSource(avif)).recycle() }.isSuccess
        assumeTrue("this device cannot read AVIF", decodable)
        val source = core.open(fixtures.uri(avif), fixtures.uri(avif), 4096, 4096).value().use { it.source }
        log("AVIF source api=${android.os.Build.VERSION.SDK_INT} output=${source.outputMimeType} warnings=${source.warnings}")
        if (support(StillOutput.AVIF) == null) {
            assertEquals("image/jpeg", source.outputMimeType)
            assertTrue(EditWarning.FORMAT_CONVERSION in source.warnings)
            assertFalse(source.jpegOnFailure)
        } else {
            assertEquals("image/avif", source.outputMimeType)
            assertFalse(EditWarning.FORMAT_CONVERSION in source.warnings)
        }
        val staged = export(avif, EditRecipe(EditCrop(0, 0, source.width, source.height), tone = ToneColor(contrast = 10))).value()
        assertEquals(source.outputMimeType, staged.mimeType)
        assertNotNull(StillHeaders.read(ImageDecoder.createSource(staged.file)))
        if (staged.mimeType != source.outputMimeType) fail()
    }
}
