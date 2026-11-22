package com.mudlej.mjgallery.media.edit

import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.media.privacy.UltraHdrJpeg
import com.mudlej.mjgallery.media.privacy.verifyCleanImage
import com.mudlej.mjgallery.media.privacy.verifyCleanUltraHdr
import com.mudlej.mjgallery.media.privacy.ImageContainer
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class UltraHdrProofTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val resolver = context.contentResolver
    private val fixtures = StillFixtures(context)
    private val maps = UltraHdrFixtures(fixtures)
    private val core = StillEditCore(context)
    private val orientations = (0..3).flatMap { listOf(EditOrientation(it, false), EditOrientation(it, true)) }

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun log(text: String) = Log.i("UHDR", "API${Build.VERSION.SDK_INT} $text")

    private fun full(file: File) = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
        decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
    }

    private fun source(file: File, width: Int, height: Int): Pair<GainMapSource, GainPlane> {
        val uri = Uri.fromFile(file)
        val map = checkNotNull(UltraHdrMaps.prepare(resolver, uri, width, height)) { "no map in ${file.name}" }
        return map to checkNotNull(UltraHdrMaps.read(resolver, uri, map))
    }

    private fun tail(file: File): ByteArray {
        val map = RandomAccessFile(file, "r").use { checkNotNull(UltraHdrJpeg.locate(it.channel)) }
        return file.readBytes().copyOfRange(map.start.toInt(), map.end.toInt())
    }

    @Test fun p1EncoderWritesTheMapAndItSurvivesTheExifWrite() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        assertTrue(UltraHdrMaps.encoderWritesMap)
        for (channels in listOf(1, 3)) {
            val file = maps.write("p1-$channels.jpg", 640, 480, maps.map(160, 120, channels))
            val before = full(file)
            assertTrue(before.hasGainmap())
            val expected = UltraHdrMaps.describe(checkNotNull(before.gainmap))
            val mapBytes = tail(file)
            val metadata = run {
                val probe = fixtures.file("p1-source-$channels.jpg").also { file.copyTo(it, true) }
                ExifInterface(probe).apply {
                    setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:11:03 10:11:12")
                    setAttribute(ExifInterface.TAG_MAKE, "MJ Camera")
                    setLatLong(37.4219, -122.084)
                    saveAttributes()
                }
                EditMetadata.read(resolver, Uri.fromFile(probe), Uri.fromFile(probe))
            }
            val androidx = fixtures.file("p1-androidx-$channels.jpg").also { file.copyTo(it, true) }
            EditMetadata.write(androidx, metadata, 640, 480, null)
            val androidxMap = RandomAccessFile(androidx, "r").use { UltraHdrJpeg.locate(it.channel) }
            val androidxDecoded = full(androidx)
            log("P1 androidx saveAttributes channels=$channels mapLocated=${androidxMap != null} decodedMap=${androidxDecoded.hasGainmap()} " +
                "metadataExact=${androidxDecoded.gainmap?.let { UltraHdrMaps.describe(it) == expected }}")
            EditMetadata.writeKeepingGainMap(file, metadata, 640, 480, null)
            assertArrayEquals(mapBytes, tail(file))
            val after = full(file)
            assertTrue(after.hasGainmap())
            assertEquals(expected, UltraHdrMaps.describe(checkNotNull(after.gainmap)))
            assertArrayEquals(checkNotNull(before.mapPlane()).pixels, checkNotNull(after.mapPlane()).pixels)
            val exif = ExifInterface(file)
            assertEquals("2026:11:03 10:11:12", exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL))
            assertEquals("MJ Camera", exif.getAttribute(ExifInterface.TAG_MAKE))
            assertNotNull(exif.latLong)
            assertEquals(ExifInterface.ORIENTATION_NORMAL, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
            log("P1 own splice channels=$channels map bytes unchanged, metadata exact, pixels exact")
        }
    }

    @Test fun p2MapReadAtItsOwnSizeEqualsTheFullDecode() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        for (channels in listOf(1, 3)) {
            val base = maps.write("p2-$channels.jpg", 400, 300, maps.map(100, 75, channels))
            for (tag in 1..8) {
                val file = fixtures.file("p2-$channels-$tag.jpg").also { base.copyTo(it, true) }
                ExifInterface(file).apply { setAttribute(ExifInterface.TAG_ORIENTATION, tag.toString()); saveAttributes() }
                val decoded = full(file)
                val platform = checkNotNull(decoded.mapPlane())
                val (map, plane) = source(file, decoded.width, decoded.height)
                assertEquals("tag $tag", platform.width to platform.height, plane.width to plane.height)
                assertArrayEquals("tag $tag channels $channels", platform.pixels, plane.pixels)
                assertEquals(UltraHdrMaps.describe(checkNotNull(decoded.gainmap)), UltraHdrMaps.describe(map.metadata))
                decoded.recycle()
            }
            log("P2 channels=$channels: own-size map equals the full decode's for EXIF orientations 1 to 8")
        }
    }

    @Test fun p3ExportCarriesTheMapThroughCropsAndEveryOrientation() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val worst = mutableMapOf<String, Pair<Double, Double>>()
        val failures = mutableListOf<String>()
        for ((label, map) in listOf("gray" to maps.map(160, 120, 1), "rgb" to maps.map(160, 120, 3),
            "gray-edge" to maps.map(160, 120, 1, edge = true), "rgb-edge" to maps.map(160, 120, 3, edge = true))) {
            val file = maps.write("p3-$label.jpg", 640, 480, map)
            val (source, plane) = source(file, 640, 480)
            val metadata = UltraHdrMaps.describe(source.metadata)
            val recipes = listOf(EditRecipe(EditCrop(0, 0, 640, 480))) +
                orientations.map { EditRecipe(EditCrop(0, 0, 640, 480), it) } +
                orientations.map { EditRecipe(EditCrop(37, 21, 601, 459), it, ToneColor(exposure = 20, saturation = -30)) } +
                listOf(EditRecipe(EditCrop(5, 3, 9, 8)))
            for (recipe in recipes) for (policy in EditMetadataPolicy.entries) {
                val result = core.export(fixtures.uri(file), fixtures.uri(file), recipe, policy = policy)
                if (result.isLeft()) {
                    failures += "$label $policy $recipe $result"
                    log("P3 FAILED $label $policy $recipe $result")
                    continue
                }
                val staged = result.value()
                val expected = GainMapResampler.carry(plane, 640, 480, recipe.crop, recipe.orientation)
                val (saved, actual) = source(staged.file, staged.width, staged.height)
                assertEquals("$label $recipe", expected.width to expected.height, actual.width to actual.height)
                assertTrue("$label metadata", UltraHdrMaps.sameMetadata(metadata, UltraHdrMaps.describe(saved.metadata)))
                val difference = UltraHdrMaps.difference(expected, actual)
                val key = "$label ${if (recipe.crop.isFull(640, 480)) "uncropped" else "cropped"}"
                val previous = worst[key]
                worst[key] = (maxOf(previous?.first ?: 0.0, difference.first)) to maxOf(previous?.second ?: 0.0, difference.second)
                if (expected.width > 2) {
                    val turned = GainPlane(expected.width, expected.height, expected.channels,
                        EditGeometry.orient(expected.pixels, expected.width, expected.height, EditOrientation(2)))
                    assertFalse("$label a half-turned map must fail the check", UltraHdrMaps.matches(turned, actual))
                }
                if (policy == EditMetadataPolicy.REMOVE) verifyCleanUltraHdr(staged.file)
                core.discard(staged.file)
            }
        }
        worst.forEach { (key, value) -> log("P3 $key largest=${"%.2f".format(value.first)} mean=${"%.3f".format(value.second)}") }
        assertEquals(emptyList<String>(), failures)
    }

    @Test fun lightAndColourLeaveTheMapAsCarried() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val file = maps.write("tone.jpg", 320, 240, maps.map(80, 60, 1))
        val crop = EditCrop(10, 10, 300, 230)
        val plain = core.export(fixtures.uri(file), null, EditRecipe(crop, EditOrientation(1))).value()
        val toned = core.export(fixtures.uri(file), null, EditRecipe(crop, EditOrientation(1), ToneColor(exposure = 40, warmth = 30))).value()
        assertArrayEquals(source(plain.file, plain.width, plain.height).second.pixels, source(toned.file, toned.width, toned.height).second.pixels)
    }

    @Test fun openNamesNoHdrLossAndThePreviewCarriesTheMap() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val file = maps.write("open.jpg", 800, 600, maps.map(200, 150, 1))
        val session = core.open(fixtures.uri(file), fixtures.uri(file), 400, 400).value()
        try {
            assertFalse(EditWarning.HDR_NOT_KEPT in session.source.warnings)
            assertFalse(EditWarning.EXTRA_METADATA_NOT_KEPT in session.source.warnings)
            val original = checkNotNull(session.original.mapPlane())
            assertEquals(100 to 75, original.width to original.height)
            val rendered = session.render(ToneColor(exposure = 30))
            assertArrayEquals(original.pixels, checkNotNull(rendered.mapPlane()).pixels)
        } finally {
            session.close()
        }
        val plain = fixtures.write("plain.jpg", 64, 48, fixtures.photo(64, 48, 1), android.graphics.Bitmap.CompressFormat.JPEG)
        val sdr = core.open(fixtures.uri(plain), fixtures.uri(plain), 400, 400).value()
        try {
            assertEquals(null, sdr.original.mapPlane())
        } finally {
            sdr.close()
        }
    }

    @Test fun otherXmpIsStillNamedWithHdrKept() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val file = maps.write("xmp.jpg", 320, 240, maps.map(80, 60, 1))
        ExifInterface(file).apply { setAttribute(ExifInterface.TAG_XMP, "<x:xmpmeta><dc:creator>Someone</dc:creator></x:xmpmeta>"); saveAttributes() }
        val warnings = core.open(fixtures.uri(file), fixtures.uri(file), 200, 200).value().use { it.source.warnings }
        assertTrue(EditWarning.EXTRA_METADATA_NOT_KEPT in warnings)
    }

    @Test fun lossIsStillNamedBelowAndroid14() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT < 34)
        val file = maps.assembled("old.jpg", 320, 240)
        assertNotNull(RandomAccessFile(file, "r").use { UltraHdrJpeg.locate(it.channel) })
        val warnings = core.open(fixtures.uri(file), fixtures.uri(file), 200, 200).value().use { it.source.warnings }
        assertTrue(EditWarning.HDR_NOT_KEPT in warnings)
        assertTrue(EditWarning.EXTRA_METADATA_NOT_KEPT in warnings)
        val staged = core.export(fixtures.uri(file), fixtures.uri(file), EditRecipe(EditCrop(0, 0, 320, 240), EditOrientation(1))).value()
        assertEquals(null, RandomAccessFile(staged.file, "r").use { UltraHdrJpeg.locate(it.channel) })
    }

    @Test fun removedMetadataKeepsHdrAndPassesTheEditorCheckOnly() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val file = maps.write("remove.jpg", 320, 240, maps.map(80, 60, 3))
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_MAKE, "MJ Camera")
            setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, "2026:11:03 10:11:12")
            setLatLong(37.4219, -122.084)
            saveAttributes()
        }
        val staged = core.export(fixtures.uri(file), fixtures.uri(file), EditRecipe(EditCrop(0, 0, 320, 240), EditOrientation(2)),
            policy = EditMetadataPolicy.REMOVE).value()
        assertTrue(full(staged.file).hasGainmap())
        verifyCleanUltraHdr(staged.file)
        val rejected = runCatching { verifyCleanImage(staged.file, ImageContainer.JPEG) }
        assertTrue("Share's check must still reject a gain map", rejected.isFailure)
    }
}
