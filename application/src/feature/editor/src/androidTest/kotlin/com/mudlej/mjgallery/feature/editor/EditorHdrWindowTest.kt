package com.mudlej.mjgallery.feature.editor

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test

class EditorHdrWindowTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun theWindowAsksForHdrOnlyWhileThePhotoCarriesAGainMap() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val sdr = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        val hdr = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888).apply {
            gainmap = Gainmap(Bitmap.createBitmap(2, 2, Bitmap.Config.ALPHA_8)).apply { setRatioMax(4f, 4f, 4f) }
        }
        var shown by mutableStateOf<Bitmap?>(sdr)
        compose.setContent { HdrWindowFor(shown) }
        compose.waitForIdle()
        val window = compose.activity.window
        assertEquals(ActivityInfo.COLOR_MODE_DEFAULT, window.colorMode)
        shown = hdr
        compose.waitForIdle()
        assertEquals(ActivityInfo.COLOR_MODE_HDR, window.colorMode)
        shown = null
        compose.waitForIdle()
        assertEquals(ActivityInfo.COLOR_MODE_DEFAULT, window.colorMode)
    }
}
