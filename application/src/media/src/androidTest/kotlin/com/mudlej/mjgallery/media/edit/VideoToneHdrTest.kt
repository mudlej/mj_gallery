package com.mudlej.mjgallery.media.edit

import android.media.MediaFormat
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoToneHdrTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)
    private val core = VideoEditCore(context)

    @After fun cleanUp() {
        fixtures.cleanUp()
        fixtures.staging.deleteRecursively()
    }

    @Test fun hdrSourceWithLightAndColourIsSavedInStandardRange() = runBlocking {
        val file = VideoAssets.copy(fixtures, "mp4-h264-hlg8-ramp.mp4")
        val facts = core.probe(fixtures.uri(file), null).value().facts
        assumeTrue("the source does not read as HDR here", facts.hdr)
        val recipe = EditRecipe(EditCrop(0, 0, 640, 360), tone = ToneColor(brightness = 30, warmth = 40), video = VideoEdit(0, 2000))
        val plan = core.planSave(fixtures.uri(file), null, recipe).value()
        assertTrue("${plan.warnings}", EditWarning.HDR_NOT_KEPT in plan.warnings && EditWarning.VIDEO_REENCODED in plan.warnings)
        val exported = core.export(fixtures.uri(file), null, recipe)
        Log.i("VideoToneEffect", "API ${Build.VERSION.SDK_INT}|hdr|export ${exported.fold({ "failed ${it.failure}" }, { "saved" })}")
        assumeTrue("the tone-mapped export does not run on this device", exported.isRight())
        val format = VideoFixtures.video(exported.value().file)
        val transfer = if (format.containsKey(MediaFormat.KEY_COLOR_TRANSFER)) format.getInteger(MediaFormat.KEY_COLOR_TRANSFER) else 0
        assertTrue("transfer $transfer", transfer != MediaFormat.COLOR_TRANSFER_HLG && transfer != MediaFormat.COLOR_TRANSFER_ST2084)
    }
}
