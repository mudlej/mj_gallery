package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import androidx.exifinterface.media.ExifInterface
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.Either
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PictureImportTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = StillFixtures(context)
    private val import = AndroidPictureImport(context)

    @After fun cleanUp() = fixtures.cleanUp()

    private fun <T> Either<PictureFailure, T>.stored(): T = fold({ throw AssertionError("Expected a picture, got $it") }, { it })

    private fun read(file: java.io.File, room: Long = PicturePolicy.TOTAL_PIXELS) = runBlocking { import.read(fixtures.uri(file), room) }

    private fun decoded(picture: StoredPicture) = checkNotNull(AndroidPictureDecoder.decode(picture.bytes, picture.size))

    @Test fun aLargePhotoIsKeptUprightAtTheCappedSizeAsJpeg() {
        val file = fixtures.write("large.jpg", 3000, 2000, fixtures.photo(3000, 2000, 3), Bitmap.CompressFormat.JPEG, 95)
        val plain = read(file).stored()
        assertEquals(PixelSize(2048, 1365), plain.size)
        assertTrue("${plain.bytes.size} bytes", plain.bytes.size in 1..PicturePolicy.MAX_BYTES)
        assertEquals(0xff.toByte(), plain.bytes[0])
        assertEquals(0xd8.toByte(), plain.bytes[1])
        val pixels = decoded(plain)
        assertTrue("red grows to the right", (pixels[700 * 2048 + 1900] shr 16 and 0xff) > (pixels[700 * 2048 + 100] shr 16 and 0xff) + 150)
        ExifInterface(file).apply { setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString()) }.saveAttributes()
        val turned = read(file).stored()
        assertEquals(PixelSize(1365, 2048), turned.size)
        val upright = decoded(turned)
        assertTrue("red grows downwards once turned", (upright[1900 * 1365 + 700] shr 16 and 0xff) > (upright[100 * 1365 + 700] shr 16 and 0xff) + 150)
        assertArrayEquals(upright, decoded(turned))
    }

    @Test fun transparencyIsKeptExactlyAsPngAndAnOversizedEncodingIsMadeSmaller() {
        val small = fixtures.noise(64, 48, 9, alpha = true)
        val kept = read(fixtures.write("alpha.png", 64, 48, small, Bitmap.CompressFormat.PNG, alpha = true)).stored()
        assertEquals(PixelSize(64, 48), kept.size)
        assertEquals(0x89.toByte(), kept.bytes[0])
        val pixels = decoded(kept)
        for (i in small.indices) {
            assertEquals("alpha of $i", small[i] ushr 24, pixels[i] ushr 24)
            if (small[i] ushr 24 == 0xff) assertEquals("pixel $i", small[i], pixels[i])
        }
        val noisy = read(fixtures.write("noise.png", 1600, 1200, fixtures.noise(1600, 1200, 4, alpha = true), Bitmap.CompressFormat.PNG, alpha = true))
            .stored()
        assertTrue("${noisy.bytes.size} bytes at ${noisy.size}", noisy.bytes.size <= PicturePolicy.MAX_BYTES)
        assertTrue(noisy.size.width < 1600 && noisy.size.width * 3 == noisy.size.height * 4)
        assertEquals(noisy.size.width * noisy.size.height, decoded(noisy).size)
    }

    @Test fun anAnimatedImageGivesItsFirstFrame() {
        val picture = read(fixtures.animatedWebp("moving.webp", 40, 30)).stored()
        assertEquals(PixelSize(40, 30), picture.size)
        assertEquals(40 * 30, decoded(picture).size)
    }

    @Test fun whatCannotBeAPictureIsRefusedWithItsReason() {
        val text = fixtures.file("not-an-image.jpg").also { it.writeText("this is not an image") }
        assertEquals(Either.Left(PictureFailure.UNREADABLE), read(text))
        assertEquals(Either.Left(PictureFailure.UNREADABLE), read(fixtures.file("missing.jpg")))
        val cut = fixtures.truncate(fixtures.write("whole.png", 300, 200, fixtures.photo(300, 200, 2), Bitmap.CompressFormat.PNG), "cut.png", 400)
        assertEquals(Either.Left(PictureFailure.UNREADABLE), read(cut))
        val video = fixtures.file("clip.mp4").also { it.writeBytes(ByteArray(64)) }
        assertEquals(Either.Left(PictureFailure.UNREADABLE), read(video))
        val fits = fixtures.write("fits.png", 300, 200, fixtures.photo(300, 200, 2), Bitmap.CompressFormat.PNG)
        assertEquals(Either.Left(PictureFailure.NO_ROOM), read(fits, room = 300L * 200 - 1))
        assertEquals(PixelSize(300, 200), read(fits, room = 300L * 200).stored().size)
    }
}
