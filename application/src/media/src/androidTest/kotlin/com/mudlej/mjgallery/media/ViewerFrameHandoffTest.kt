package com.mudlej.mjgallery.media

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.asImage
import coil3.request.ImageRequest
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerFrameHandoffTest {
    @Test fun preparedGainmapSurvivesCacheLossAndViewportChangeWithoutAnotherDecode() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val loader = ImageLoader.Builder(context).build()
        val pixels = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        val gain = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888)
        pixels.setGainmap(Gainmap(gain).apply { setRatioMax(4f, 4f, 4f) })
        val source = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!,
            "hdr.jpg", "image/jpeg", 64, 48, 0, 1, 1, 1, 100)
        try {
            val images = ViewerImages(context, loader)
            val frame = ViewerFrame(source, pixels.asImage(), ImageRequest.Builder(context).data("unused").size(1080, 2400).build())
            instrumentation.runOnMainSync {
                val id = images.offerOpening(frame)
                loader.memoryCache?.clear()
                assertNull("The old cache-only opening loses its prepared frame", images.cached(source, 1080, 2399))
                assertSame("Opening must transfer the prepared image, not look it up or decode again", frame, images.takeOpening(id, source))
                assertTrue(pixels.hasGainmap())
                assertNull("A handoff is consumed exactly once", images.takeOpening(id, source))
                val obsolete = images.offerOpening(frame)
                assertNull(images.takeOpening(obsolete, source.copy(generationModified = 2)))
                val cancelled = images.offerOpening(frame)
                images.discardOpening(cancelled)
                assertNull(images.takeOpening(cancelled, source))
            }
        } finally {
            loader.shutdown()
            pixels.recycle()
            gain.recycle()
        }
    }
}
