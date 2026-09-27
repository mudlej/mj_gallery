package com.mudlej.mjgallery.media

import android.graphics.Bitmap
import android.graphics.Gainmap
import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.asImage
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.memory.MemoryCache
import coil3.toBitmap
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.runBlocking

@RunWith(AndroidJUnit4::class)
class ViewerFrameHandoffTest {
    @Test fun actualCenterCropRequestCachesCompletePixelsButDoesNotProveViewerFidelity() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val loader = createPreviewImageLoader(context, isLowRamDevice = false)
        val pixels = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(pixels)
        canvas.drawColor(android.graphics.Color.GREEN)
        val paint = android.graphics.Paint()
        paint.color = android.graphics.Color.RED
        canvas.drawRect(0f, 0f, 100f, 200f, paint)
        paint.color = android.graphics.Color.BLUE
        canvas.drawRect(300f, 0f, 400f, 200f, paint)
        val bytes = java.io.ByteArrayOutputStream().also { pixels.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val source = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!,
            "wide.png", "image/png", 400, 200, 0, 1, 1, 1, bytes.size.toLong())
        val preview = PreviewSource(source.key, source.generationModified, source.size, 104)
        val authority = PreviewTestAuthority().apply { recorded = true }
        val cacheKey = preview.identity.canonicalKey + previewVersionSuffix(authority.permit.volumeVersion)
        try {
            val result = loader.execute(preview.imageRequest(context) {}.newBuilder()
                .data(bytes).memoryCacheKey(cacheKey).allowHardware(false).build()) as SuccessResult
            val cached = checkNotNull(loader.memoryCache?.get(MemoryCache.Key(cacheKey))).image
            assertSame(result.image, cached)
            assertEquals("FILL samples 208x104, not a cropped 104x104 square", 208, cached.width)
            assertEquals(104, cached.height)
            val decoded = cached.toBitmap()
            assertEquals(android.graphics.Color.RED, decoded.getPixel(4, 52))
            assertEquals(android.graphics.Color.BLUE, decoded.getPixel(204, 52))
            val images = ViewerImages(context, loader, authority, VideoPosterFrames(context))
            assertNull("Even complete grid pixels cannot prove source/HDR fidelity", images.cached(source, 200, 400))
            assertNull("Complete but undersampled pixels must not introduce a fit-quality ramp", images.cached(source, 1080, 2400))
            assertNull(images.cached(source.copy(generationModified = 2), 200, 400))
            assertNull(images.cached(source.copy(size = source.size + 1), 200, 400))
        } finally {
            pixels.recycle()
            loader.shutdown()
        }
    }

    @Test fun preparedGainmapSurvivesCacheLossAndViewportChangeWithoutAnotherDecode() {
        assumeTrue(Build.VERSION.SDK_INT >= 34)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val loader = createPreviewImageLoader(context, isLowRamDevice = false)
        val pixels = Bitmap.createBitmap(64, 48, Bitmap.Config.ARGB_8888)
        val gain = Bitmap.createBitmap(16, 12, Bitmap.Config.ARGB_8888)
        pixels.setGainmap(Gainmap(gain).apply { setRatioMax(4f, 4f, 4f) })
        val source = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()!!,
            "hdr.jpg", "image/jpeg", 64, 48, 0, 1, 1, 1, 100)
        try {
            val authority = PreviewTestAuthority().apply { recorded = true }
            val images = ViewerImages(context, loader, authority, VideoPosterFrames(context))
            val frame = CoilViewerFrame(source, pixels.asImage(), ImageRequest.Builder(context).data("unused").size(1080, 2400).build(),
                authority, authority.permit)
            instrumentation.runOnMainSync {
                val id = images.offerOpening(frame)
                loader.memoryCache?.clear()
                assertNull("The old cache-only opening loses its prepared frame", images.cached(source, 1080, 2399))
                assertSame("Opening must transfer the prepared image, not look it up or decode again", frame, images.takeOpening(id, source))
                assertTrue(pixels.hasGainmap())
                loader.memoryCache?.set(MemoryCache.Key(fitKey(source, 1080, 2400, authority.permit.volumeVersion)),
                    MemoryCache.Value(pixels.asImage()))
                val cached = images.cached(source, 1080, 2400) as CoilViewerFrame
                assertSame(pixels, cached.image.toBitmap())
                assertTrue(cached.image.toBitmap().hasGainmap())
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
