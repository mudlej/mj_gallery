package com.mudlej.mjgallery.media

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Intent
import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil3.asImage
import coil3.memory.MemoryCache
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

class PreviewTrimActivity : Activity()

@Suppress("DEPRECATION")
@RunWith(AndroidJUnit4::class)
class PreviewMemoryLifecycleTest {
    @Test fun backgroundCapIsStableAndActivityStartRestoresTheBudget() = withCache(weakReferences = false) { app, cache ->
        val budget = cache.maxSize
        assertNotNull(cache[MemoryCache.Key("0")])
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(budget / 2, cache.maxSize)
        assertEquals(budget / 2, cache.size)
        assertEquals("Keep the two most recently used entries", setOf(MemoryCache.Key("0"), MemoryCache.Key("3")), cache.keys)
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals("Repeated hiding must not halve the budget again", budget / 2, cache.maxSize)
        assertEquals(budget / 2, cache.size)

        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val activity = instrumentation.startActivitySync(Intent(instrumentation.targetContext, PreviewTrimActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        try {
            assertEquals(budget, cache.maxSize)
            assertEquals("Foreground restores capacity, not evicted pixels", budget / 2, cache.size)
        } finally { instrumentation.runOnMainSync { activity.finish() } }
    }

    @Test fun runningPressureHalvesOnceAndFullPressureClearsWeakEntriesToo() = withCache { app, cache ->
        val budget = cache.maxSize
        val retained = checkNotNull(cache[MemoryCache.Key("0")]).image
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)
        assertEquals(budget, cache.size)
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertEquals(budget / 2, cache.size)
        assertEquals(budget, cache.maxSize)
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)
        assertEquals(budget / 4, cache.size)
        assertSame("The most recently used image survives", retained, cache[MemoryCache.Key("0")]?.image)
        app.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(0L, cache.size)
        assertTrue("Full clearing also removes weak references", cache.keys.isEmpty())
        assertFalse("A retained display image must not be recycled", (retained as coil3.BitmapImage).bitmap.isRecycled)
        cache[MemoryCache.Key("retained")] = MemoryCache.Value(retained)
        app.onLowMemory()
        assertTrue(cache.keys.isEmpty())
    }

    private fun withCache(weakReferences: Boolean = true, assertions: (Application, MemoryCache) -> Unit) = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val app = context.applicationContext as Application
        val pixels = List(4) { Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888) }
        val cache = MemoryCache.Builder().maxSizeBytes(4L * pixels.first().allocationByteCount)
            .weakReferencesEnabled(weakReferences).build()
        val configured = createPreviewImageLoader(context, isLowRamDevice = false)
        val loader = configured.newBuilder().memoryCache(cache).diskCache(null).build()
        configured.shutdown()
        try {
            assertTrue(loader.execute(ImageRequest.Builder(context).data(pixels.first()).build()) is SuccessResult)
            cache.clear()
            pixels.forEachIndexed { index, bitmap -> cache[MemoryCache.Key(index.toString())] = MemoryCache.Value(bitmap.asImage()) }
            assertions(app, cache)
        } finally {
            loader.shutdown()
            pixels.forEach(Bitmap::recycle)
        }
    }
}
