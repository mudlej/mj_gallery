package com.mudlej.mjgallery.media.edit

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VideoHiddenSamplesTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixtures = VideoFixtures(context)

    @After fun cleanUp() = fixtures.cleanUp()

    @Test fun picturesBehindAnEditListAreRefused() {
        val file = VideoAssets.copy(fixtures, "mp4-h264-hidden.mp4")
        val track = checkNotNull(VideoSampleCheck.mp4(file))
        val times = VideoSampleCheck.walk(file).map { it.timeUs }
        Log.i(TAG, "hidden control: ${track.samples} samples, hidden before ${track.hiddenBefore}, platform times ${times.sorted().take(3)}")
        assertTrue(track.hiddenBefore || times.min() < 0)
        try {
            VideoSampleCheck.structure(file, VideoOutputFormat.MP4)
            fail("pictures behind an edit list passed")
        } catch (refusal: Refusal) {
            assertEquals(EditFailure.VERIFY_FAILED, refusal.error.failure)
        }
    }

    @Test fun anEditListThatOnlyShiftsTheFirstPicturePasses() {
        val file = VideoAssets.copy(fixtures, "mp4-h264-bframes.mp4")
        val track = checkNotNull(VideoSampleCheck.mp4(file))
        assertFalse(track.hiddenBefore || track.hiddenAfter)
        assertEquals(120, VideoSampleCheck.structure(file, VideoOutputFormat.MP4).size)
    }

    private companion object {
        const val TAG = "VideoHiddenSamples"
    }
}
