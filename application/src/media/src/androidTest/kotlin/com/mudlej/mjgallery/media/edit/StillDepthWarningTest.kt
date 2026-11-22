package com.mudlej.mjgallery.media.edit

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StillDepthWarningTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val fixtures = StillFixtures(context)
    private val core = StillEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    private fun png(name: String, type: Int, bitDepth: Int): File {
        val samples = IntArray(64 * 48 * channels(type)) { (it * 977 + 13) and if (bitDepth == 16) 0xffff else 0xff }
        return DeepPngFixture.write(fixtures.file(name), 64, 48, type, samples, bitDepth)
    }

    private suspend fun warnings(file: File) = core.open(fixtures.uri(file), fixtures.uri(file), 200, 200).value().use { it.source.warnings }

    @Test fun everySixteenBitPngNamesTheReductionAndIsSavedWithEightBits() = runBlocking {
        for (type in listOf(DeepPngFixture.GREY, DeepPngFixture.GREY_ALPHA, DeepPngFixture.RGB, DeepPngFixture.RGBA)) {
            val file = png("deep-$type.png", type, 16)
            assertTrue("type $type", EditWarning.DEPTH_REDUCED in warnings(file))
            val staged = core.export(fixtures.uri(file), null, EditRecipe(EditCrop(2, 2, 60, 40), tone = ToneColor(exposure = 10))).value()
            val saved = DeepPngFixture.read(staged.file)
            assertEquals("type $type", 8, saved.bitDepth)
            assertEquals(58 to 38, saved.width to saved.height)
            assertFalse("type $type", EditWarning.DEPTH_REDUCED in warnings(staged.file))
            core.discard(staged.file)
        }
    }

    @Test fun anEightBitPngNamesNothingAboutDepth() = runBlocking {
        for (type in listOf(DeepPngFixture.GREY, DeepPngFixture.RGB, DeepPngFixture.RGBA)) {
            assertFalse("type $type", EditWarning.DEPTH_REDUCED in warnings(png("plain-$type.png", type, 8)))
        }
    }

    @Test fun aTenBitAvifNamesTheReduction() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 31)
        val file = fixtures.file("ramp10.avif").also { target ->
            instrumentation.context.assets.open("deep/ramp10.avif").use { input -> target.outputStream().use { input.copyTo(it) } }
        }
        assertTrue(EditWarning.DEPTH_REDUCED in warnings(file))
    }
}
