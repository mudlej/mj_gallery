package com.mudlej.mjgallery.media.edit

import android.graphics.Bitmap
import android.graphics.ColorSpace
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.media.privacy.ImageContainer
import com.mudlej.mjgallery.media.privacy.Mp4Inspect
import com.mudlej.mjgallery.media.privacy.PrivacyRejected
import com.mudlej.mjgallery.media.privacy.verifyCleanImage
import java.io.FileOutputStream
import java.io.RandomAccessFile
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class EditMetadataProofTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val stills = StillFixtures(context)
    private val videos = VideoFixtures(context)
    private val core = VideoEditCore(context)

    @After fun cleanUp() {
        stills.cleanUp()
        videos.cleanUp()
        videos.staging.deleteRecursively()
    }

    @Test fun bitmapCompressWithoutAnExifPassWritesOnlyAllowlistedStructures() {
        val spaces = listOf(ColorSpace.Named.SRGB, ColorSpace.Named.DISPLAY_P3)
        for (space in spaces) for (output in StillOutput.entries.filter { it.format != null }) for (alpha in listOf(false, true)) {
            val bitmap = Bitmap.createBitmap(96, 64, Bitmap.Config.ARGB_8888, alpha, ColorSpace.get(space))
            bitmap.setPixels(stills.noise(96, 64, 3, alpha), 0, 96, 0, 0, 96, 64)
            val file = stills.file("proof-${output.name}-${space.name}-$alpha.${output.extension}")
            FileOutputStream(file).use { assertTrue(bitmap.compress(checkNotNull(output.format), output.quality, it)) }
            bitmap.recycle()
            val container = ImageContainer.entries.first { it.mimeType == output.mimeType }
            try {
                verifyCleanImage(file, container)
            } catch (rejected: PrivacyRejected) {
                fail("$output $space alpha=$alpha: ${rejected.message}")
            }
        }
    }

    @Test fun anInAppMuxerExportWithoutMetadataEntriesPassesTheMp4AllowlistWithZeroCreationTimes() = runBlocking {
        val source = videos.clip("proof.mp4", location = 48.85f to 2.35f, createdUtcSeconds = 1_700_000_000L)
        val recipes = mapOf(
            "transmuxed" to EditRecipe(EditCrop(0, 0, 640, 360), video = VideoEdit(0, 2500)),
            "transcoded" to EditRecipe(EditCrop(0, 0, 320, 360), video = VideoEdit(0, 4000)),
            "muted" to EditRecipe(EditCrop(0, 0, 640, 360), EditOrientation(1), video = VideoEdit(0, 4000, muted = true)),
        )
        for ((name, recipe) in recipes) {
            val staged = core.export(videos.uri(source), videos.uri(source), recipe, policy = EditMetadataPolicy.REMOVE).value()
            assertEquals(name, EditMetadataPolicy.REMOVE, staged.metadata)
            val times = RandomAccessFile(staged.file, "r").use {
                Mp4Inspect.inspect(it.channel)
                Mp4Inspect.creationTimes(it.channel)
            }
            assertTrue("$name $times", times.isNotEmpty() && times.all { it == 0L })
            core.discard(staged.file)
        }
    }
}
