package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.media.privacy.ImageContainer
import com.mudlej.mjgallery.media.privacy.verifyCleanImage
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileInputStream
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillEditExportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)
    private val orientations = (0..3).flatMap { listOf(EditOrientation(it, false), EditOrientation(it, true)) }

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private suspend fun export(file: File, recipe: EditRecipe, located: Boolean = true) =
        core.export(fixtures.uri(file), if (located) fixtures.uri(file) else null, recipe).value()

    private fun assertPixels(expected: Pixels, actual: Pixels, message: String) {
        assertEquals("$message size", expected.width to expected.height, actual.width to actual.height)
        assertArrayEquals(message, expected.values, actual.values)
    }

    @Test fun everyOrientationWithCropIsPixelExactOnPng() = runBlocking {
        val values = fixtures.noise(257, 131, 1)
        val file = fixtures.write("noise.png", 257, 131, values, Bitmap.CompressFormat.PNG)
        val source = Pixels(257, 131, values, null)
        val crop = EditCrop(13, 7, 250, 120)
        orientations.forEach { orientation ->
            val staged = export(file, EditRecipe(crop, orientation))
            assertEquals("image/png", staged.mimeType)
            val expected = source.crop(crop).oriented(orientation)
            assertEquals(expected.width to expected.height, staged.width to staged.height)
            assertPixels(expected, fixtures.read(staged.file), "$orientation")
            assertEquals(staged.bytes, staged.file.length())
            assertEquals(java.security.MessageDigest.getInstance("SHA-256").digest(staged.file.readBytes())
                .joinToString("") { "%02x".format(it) }, staged.sha256)
            core.discard(staged.file)
            assertFalse(staged.file.exists())
        }
    }

    @Test fun jpegGeometryKeepsCaptureMetadataAndWritesNormalOrientation() = runBlocking {
        val file = fixtures.write("camera.jpg", 640, 480, fixtures.photo(640, 480, 2), Bitmap.CompressFormat.JPEG, 92)
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:11:03 10:11:12")
            setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+03:00")
            setAttribute(ExifInterface.TAG_MAKE, "MJ Camera")
            setAttribute(ExifInterface.TAG_MODEL, "Model 7")
            setAttribute(ExifInterface.TAG_F_NUMBER, "1.8")
            setLatLong(37.4219, -122.084)
            saveAttributes()
        }
        val staged = export(file, EditRecipe(EditCrop(40, 30, 600, 430), EditOrientation(1, false)))
        assertEquals("image/jpeg" to "jpg", staged.mimeType to staged.extension)
        assertEquals(400 to 560, staged.width to staged.height)
        val decoded = fixtures.read(staged.file)
        assertEquals(400 to 560, decoded.width to decoded.height)
        val exif = ExifInterface(staged.file)
        assertEquals(ExifInterface.ORIENTATION_NORMAL, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        assertFalse(exif.hasThumbnail())
        assertEquals("2026:11:03 10:11:12", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
        assertEquals("+03:00", exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
        assertEquals("MJ Camera", exif.getAttribute(ExifInterface.TAG_MAKE))
        assertEquals("Model 7", exif.getAttribute(ExifInterface.TAG_MODEL))
        assertEquals(1.8, exif.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0), 1e-6)
        assertEquals(400, exif.getAttributeInt(ExifInterface.TAG_PIXEL_X_DIMENSION, 0))
        assertEquals(560, exif.getAttributeInt(ExifInterface.TAG_PIXEL_Y_DIMENSION, 0))
        val location = checkNotNull(exif.latLong)
        assertEquals(37.4219, location[0], 1e-4)
        assertEquals(-122.084, location[1], 1e-4)
        assertNull(exif.getAttribute(ExifInterface.TAG_XMP))

        val unlocated = export(file, EditRecipe(EditCrop(0, 0, 640, 480)), located = false)
        val stripped = ExifInterface(unlocated.file)
        assertNull(stripped.latLong)
        assertEquals("MJ Camera", stripped.getAttribute(ExifInterface.TAG_MAKE))
    }

    @Test fun exportCopiesOnlyTagsTheSourceReallyHas() = runBlocking {
        val file = fixtures.minimalExifJpeg("minimal.jpg", 320, 240, "MJ Camera", "Model 7", ExifInterface.ORIENTATION_ROTATE_180,
            "2026:11:03 10:11:12")
        val audited = (EditMetadata.copiedTags + listOf(ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_PIXEL_X_DIMENSION,
            ExifInterface.TAG_PIXEL_Y_DIMENSION, ExifInterface.TAG_IMAGE_WIDTH, ExifInterface.TAG_IMAGE_LENGTH)).distinct()
        fun present(file: File) = ExifInterface(file).let { exif -> audited.filter { EditMetadata.present(exif, it) }.toSet() }
        val base = setOf(ExifInterface.TAG_MAKE, ExifInterface.TAG_MODEL, ExifInterface.TAG_DATETIME_ORIGINAL)
        assertEquals(base + ExifInterface.TAG_ORIENTATION, present(file))
        val written = base + setOf(ExifInterface.TAG_ORIENTATION, ExifInterface.TAG_PIXEL_X_DIMENSION, ExifInterface.TAG_PIXEL_Y_DIMENSION)

        val plain = export(file, EditRecipe(EditCrop(0, 0, 320, 240), EditOrientation(1)))
        assertEquals(written, present(plain.file))
        val exif = ExifInterface(plain.file)
        assertEquals(ExifInterface.ORIENTATION_NORMAL, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        assertEquals("MJ Camera" to "Model 7", exif.getAttribute(ExifInterface.TAG_MAKE) to exif.getAttribute(ExifInterface.TAG_MODEL))
        assertEquals(240 to 320, exif.getAttributeInt(ExifInterface.TAG_PIXEL_X_DIMENSION, 0) to
            exif.getAttributeInt(ExifInterface.TAG_PIXEL_Y_DIMENSION, 0))

        val taken = java.time.OffsetDateTime.parse("2026-11-03T10:11:12+04:00").toInstant().toEpochMilli()
        val pinned = core.export(fixtures.uri(file), fixtures.uri(file), EditRecipe(EditCrop(0, 0, 320, 240)), taken).value()
        assertEquals(written + ExifInterface.TAG_OFFSET_TIME_ORIGINAL, present(pinned.file))
        assertEquals("+04:00", ExifInterface(pinned.file).getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL))
    }

    @Test fun rotatedJpegExportsUpright() = runBlocking {
        val values = IntArray(640 * 480) {
            val left = it % 640 < 320
            val top = it / 640 < 240
            when {
                left && top -> 0xffff0000.toInt()
                !left && top -> 0xff00ff00.toInt()
                left -> 0xff0000ff.toInt()
                else -> 0xffffffff.toInt()
            }
        }
        val file = fixtures.write("rotated.jpg", 640, 480, values, Bitmap.CompressFormat.JPEG, 95)
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val upright = fixtures.read(file)
        assertEquals(480 to 640, upright.width to upright.height)
        val session = core.open(fixtures.uri(file), fixtures.uri(file), 4096, 4096).value()
        assertEquals(480 to 640, session.source.width to session.source.height)
        session.close()
        val staged = export(file, EditRecipe(EditCrop(0, 0, 480, 640), tone = ToneColor(exposure = 1)))
        assertEquals(480 to 640, staged.width to staged.height)
        val out = fixtures.read(staged.file)
        assertEquals(480 to 640, out.width to out.height)
        assertEquals(ExifInterface.ORIENTATION_NORMAL, ExifInterface(staged.file).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        listOf(120 to 160, 360 to 160, 120 to 480, 360 to 480).forEach { (x, y) ->
            val expected = upright.values[y * 480 + x]
            val actual = out.values[y * 480 + x]
            listOf(16, 8, 0).forEach { shift ->
                assertTrue("($x,$y)", kotlin.math.abs((expected shr shift and 0xff) - (actual shr shift and 0xff)) <= 12)
            }
        }
    }

    @Test fun toneOnPngEqualsTheTablesExactly() = runBlocking {
        val values = fixtures.noise(301, 177, 3)
        val file = fixtures.write("tone.png", 301, 177, values, Bitmap.CompressFormat.PNG)
        val source = Pixels(301, 177, values, null)
        val tone = ToneColor(exposure = 30, brightness = -20, contrast = 45, highlights = -60, shadows = 40, blackPoint = 10,
            saturation = 25, vibrance = -30, warmth = 40, tint = -15)
        assertPixels(source.toned(tone), fixtures.read(export(file, EditRecipe(EditCrop(0, 0, 301, 177), tone = tone)).file), "in place")
        val crop = EditCrop(20, 10, 280, 170)
        val orientation = EditOrientation(3, true)
        assertPixels(source.crop(crop).toned(tone).oriented(orientation),
            fixtures.read(export(file, EditRecipe(crop, orientation, tone)).file), "banded")
    }

    @Test fun displayP3CropKeepsRawValuesAndProfile() = runBlocking {
        val p3 = ColorSpace.get(ColorSpace.Named.DISPLAY_P3)
        val random = kotlin.random.Random(4)
        val saturated = intArrayOf(0xffff0000.toInt(), 0xff00ff00.toInt(), 0xff0000ff.toInt(), 0xffff00ff.toInt(), 0xff00ffff.toInt())
        val values = IntArray(200 * 150) { if (random.nextInt(3) == 0) saturated.random(random) else random.nextInt() or -0x1000000 }
        val file = fixtures.write("p3.png", 200, 150, values, Bitmap.CompressFormat.PNG, space = p3)
        val crop = EditCrop(10, 20, 190, 140)
        val staged = export(file, EditRecipe(crop))
        val out = fixtures.read(staged.file)
        assertEquals(p3, out.colorSpace)
        assertPixels(Pixels(200, 150, values, p3).crop(crop), out, "p3")
    }

    @Test fun webpKeepsItsCompressionKindAndAlphaPngKeepsAlpha() = runBlocking {
        val values = fixtures.noise(160, 120, 6)
        val lossless = fixtures.write("lossless.webp", 160, 120, values, Bitmap.CompressFormat.WEBP_LOSSLESS)
        val crop = EditCrop(5, 5, 150, 110)
        val exact = export(lossless, EditRecipe(crop, EditOrientation(2)))
        assertEquals("image/webp", exact.mimeType)
        assertTrue(FileInputStream(exact.file).channel.use { checkNotNull(StillFormat.probe(it)) }.lossless)
        assertPixels(Pixels(160, 120, values, null).crop(crop).oriented(EditOrientation(2)), fixtures.read(exact.file), "lossless")

        val lossy = fixtures.write("lossy.webp", 160, 120, fixtures.photo(160, 120, 7), Bitmap.CompressFormat.WEBP_LOSSY, 80)
        val reencoded = export(lossy, EditRecipe(crop))
        assertEquals("image/webp", reencoded.mimeType)
        assertFalse(FileInputStream(reencoded.file).channel.use { checkNotNull(StillFormat.probe(it)) }.lossless)
        assertEquals(145 to 105, fixtures.read(reencoded.file).let { it.width to it.height })

        val translucent = fixtures.noise(90, 70, 8, alpha = true)
        val alpha = fixtures.write("alpha.png", 90, 70, translucent, Bitmap.CompressFormat.PNG, alpha = true)
        val alphaCrop = EditCrop(3, 4, 80, 66)
        val kept = fixtures.read(export(alpha, EditRecipe(alphaCrop, EditOrientation(1, true))).file)
        val expected = Pixels(90, 70, translucent, null).crop(alphaCrop).oriented(EditOrientation(1, true))
        assertArrayEquals(expected.values.map { it ushr 24 }.toIntArray(), kept.values.map { it ushr 24 }.toIntArray())
        assertPixels(expected, kept, "alpha")
    }

    @Test fun avifStaysAvifWhereTheDeviceWritesItAndIsOtherwiseNamedAsJpeg() = runBlocking {
        val avif = fixtures.file("still.avif")
        InstrumentationRegistry.getInstrumentation().context.assets.open("privacy-still.avif").use { input ->
            avif.outputStream().use { input.copyTo(it) }
        }
        val opened = core.open(fixtures.uri(avif), fixtures.uri(avif), 4096, 4096)
        val decodable = runCatching { ImageDecoder.decodeBitmap(ImageDecoder.createSource(avif)).recycle() }.isSuccess
        if (!decodable) {
            assertEquals(EditFailure.UNREADABLE, opened.failure())
            return@runBlocking
        }
        val source = opened.value().use { it.source }
        val writes = StillWriters.support(StillOutput.AVIF, fixtures.file("probe").apply { mkdirs() }) != null
        val expected = if (writes) StillOutput.AVIF else StillOutput.JPEG
        assertEquals("image/avif", source.sourceMimeType)
        assertEquals(expected.mimeType to expected.extension, source.outputMimeType to source.outputExtension)
        assertEquals(writes, source.sameFormat)
        assertEquals(source.warnings.toString(), !writes, EditWarning.FORMAT_CONVERSION in source.warnings)
        val upright = ImageDecoder.decodeBitmap(ImageDecoder.createSource(avif)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }.let { bitmap -> (bitmap.width to bitmap.height).also { bitmap.recycle() } }
        assertEquals(upright, source.width to source.height)
        val staged = export(avif, EditRecipe(EditCrop(0, 0, source.width, source.height), tone = ToneColor(contrast = 10)))
        assertEquals(expected.mimeType to expected.extension, staged.mimeType to staged.extension)
        assertTrue(staged.file.name.endsWith(".${expected.extension}"))
        assertEquals(expected, FileInputStream(staged.file).channel.use { checkNotNull(StillFormat.probe(it)) }.output)
        assertEquals(upright, fixtures.read(staged.file).let { it.width to it.height })
        assertEquals(ExifInterface.ORIENTATION_NORMAL, ExifInterface(staged.file).getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
    }

    @Test fun failuresAreTypedAndLeaveNoStagedFile() = runBlocking {
        val missing = fixtures.file("missing.jpg")
        assertEquals(EditFailure.UNREADABLE, core.export(fixtures.uri(missing), null, EditRecipe(EditCrop(0, 0, 10, 10))).failure())
        assertEquals(EditFailure.UNREADABLE, core.open(fixtures.uri(missing), null, 100, 100).failure())

        val good = fixtures.write("good.jpg", 400, 300, fixtures.photo(400, 300, 9), Bitmap.CompressFormat.JPEG, 90)
        val truncated = fixtures.truncate(good, "truncated.jpg", 600)
        assertEquals(EditFailure.UNREADABLE, core.open(fixtures.uri(truncated), null, 100, 100).failure())
        assertEquals(EditFailure.UNREADABLE, core.export(fixtures.uri(truncated), null, EditRecipe(EditCrop(0, 0, 400, 300))).failure())

        val animated = fixtures.animatedWebp("animated.webp", 48, 32)
        assertTrue(ImageDecoder.decodeDrawable(ImageDecoder.createSource(animated)) is AnimatedImageDrawable)
        assertEquals(EditFailure.UNSUPPORTED, core.open(fixtures.uri(animated), null, 100, 100).failure())
        assertEquals(EditFailure.UNSUPPORTED, core.export(fixtures.uri(animated), null, EditRecipe(EditCrop(0, 0, 48, 32))).failure())

        val gif = fixtures.file("renamed.webp")
        gif.writeBytes(byteArrayOf(0x47, 0x49, 0x46, 0x38, 0x39, 0x61, 1, 0, 1, 0, 0, 0, 0, 0x2c, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x44, 1, 0, 0x3b))
        assertEquals(EditFailure.UNSUPPORTED, core.open(fixtures.uri(gif), null, 100, 100).failure())
        val random = fixtures.file("random.jpg").apply { writeBytes(ByteArray(4096) { it.toByte() }) }
        assertEquals(EditFailure.UNSUPPORTED, core.open(fixtures.uri(random), null, 100, 100).failure())

        assertEquals(EditFailure.SOURCE_CHANGED, core.export(fixtures.uri(good), null, EditRecipe(EditCrop(0, 0, 401, 300))).failure())
        var checks = 0
        val late = core.export(fixtures.uri(good), null, EditRecipe(EditCrop(0, 0, 400, 300), EditOrientation(1))) {
            if (++checks == 2) EditError(EditFailure.SOURCE_CHANGED) else null
        }
        assertEquals(2, checks)
        assertEquals(EditFailure.SOURCE_CHANGED, late.failure())
        assertEquals(emptyList<File>(), fixtures.stagedFiles())

        val kept = export(good, EditRecipe(EditCrop(0, 0, 400, 300)))
        assertEquals(listOf(kept.file), fixtures.stagedFiles())
        core.discard(kept.file)
        assertEquals(emptyList<File>(), fixtures.stagedFiles())
    }

    @Test fun removeMetadataWritesNoTagAndNoDateAndPassesThePrivacyAllowlist() = runBlocking {
        val sources = listOf(
            fixtures.write("private.jpg", 640, 480, fixtures.photo(640, 480, 4), Bitmap.CompressFormat.JPEG, 92),
            fixtures.write("private.png", 160, 120, fixtures.noise(160, 120, 5), Bitmap.CompressFormat.PNG),
            fixtures.write("private.webp", 160, 120, fixtures.noise(160, 120, 6), Bitmap.CompressFormat.WEBP_LOSSY, 90),
        )
        for (file in sources) {
            if (file.extension == "jpg") ExifInterface(file).apply {
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:11:03 10:11:12")
                setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+03:00")
                setAttribute(ExifInterface.TAG_MAKE, "MJ Camera")
                setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
                setLatLong(37.4219, -122.084)
                saveAttributes()
            }
            val size = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)).let { (it.width to it.height).also { _ -> it.recycle() } }
            val staged = core.export(fixtures.uri(file), fixtures.uri(file), EditRecipe(EditCrop(0, 0, size.first, size.second),
                EditOrientation(1)), dateTaken = 1_762_153_872_000L, policy = EditMetadataPolicy.REMOVE).value()
            assertEquals(EditMetadataPolicy.REMOVE, staged.metadata)
            val exif = ExifInterface(staged.file)
            for (tag in listOf(ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_ORIGINAL, ExifInterface.TAG_DATETIME,
                ExifInterface.TAG_MAKE)) assertNull("${file.name} $tag", exif.getAttribute(tag))
            assertNull(exif.latLong)
            assertFalse(exif.hasThumbnail())
            assertTrue(exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_UNDEFINED) in
                setOf(ExifInterface.ORIENTATION_UNDEFINED, ExifInterface.ORIENTATION_NORMAL))
            verifyCleanImage(staged.file, ImageContainer.entries.first { it.mimeType == staged.mimeType })
            assertEquals(size.second to size.first, staged.width to staged.height)
            core.discard(staged.file)
        }
    }
}
