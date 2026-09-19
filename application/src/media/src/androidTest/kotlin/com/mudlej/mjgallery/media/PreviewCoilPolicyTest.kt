package com.mudlej.mjgallery.media

import android.app.ActivityManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.request.CachePolicy
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PreviewCoilPolicyTest {
    @Test
    fun imagesAndVideoPostersUseTheSingletonCacheWithoutCachingVideoBytes() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val image = source(MediaKind.IMAGE).imageRequest(context) {}
        val video = source(MediaKind.VIDEO).imageRequest(context) {}

        assertEquals(CachePolicy.ENABLED, image.diskCachePolicy)
        assertEquals(CachePolicy.ENABLED, video.diskCachePolicy)
        assertTrue(video.data is PreviewSource)
        assertEquals(source(MediaKind.IMAGE).identity.canonicalKey, image.memoryCacheKey)
        assertEquals(image.memoryCacheKey, image.diskCacheKey)
        assertEquals(source(MediaKind.VIDEO).identity.canonicalKey, video.memoryCacheKey)
        assertEquals(video.memoryCacheKey, video.diskCacheKey)
    }

    @Test
    fun configuredCachesStayInsideHeapAndDiskBudgets() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val activityManager = context.getSystemService(ActivityManager::class.java)
        for (lowRam in listOf(false, true)) {
            val loader = createPreviewImageLoader(context, lowRam)
            try {
                val percent = previewMemoryCachePercent(lowRam)
                val heapClassBytes = activityManager.memoryClass.toLong() * 1024L * 1024L
                assertTrue(requireNotNull(loader.memoryCache).maxSize <= (heapClassBytes * percent).toLong())
                assertEquals(PREVIEW_DISK_CACHE_MAX_BYTES, requireNotNull(loader.diskCache).maxSize)
            } finally {
                loader.diskCache?.shutdown()
                loader.shutdown()
            }
        }
    }

    private fun source(kind: MediaKind) = PreviewSource(
        key = requireNotNull(MediaKey.create("external_primary", kind, 42).getOrNull()),
        generationModified = 7,
        sourceSize = 1_024,
        actualEdgePx = 101,
    )
}
