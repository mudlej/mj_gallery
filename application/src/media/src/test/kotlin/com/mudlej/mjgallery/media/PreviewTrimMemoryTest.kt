package com.mudlej.mjgallery.media

import android.content.ComponentCallbacks2
import coil3.memory.MemoryCache
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PreviewTrimMemoryTest {
    @Suppress("DEPRECATION")
    @Test
    fun `process trim clears recreatable preview entries at running low and above`() {
        val cache = RecordingMemoryCache()
        var prefetchCancellations = 0
        val cancelPrefetch = { prefetchCancellations += 1 }
        trimPreviewMemoryCache(
            cache,
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE,
            cancelPrefetch,
        )
        assertEquals(0, cache.clearCount)
        assertEquals(0, prefetchCancellations)

        trimPreviewMemoryCache(cache, ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, cancelPrefetch)
        trimPreviewMemoryCache(cache, ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN, cancelPrefetch)
        assertEquals(2, cache.clearCount)
        assertEquals(2, prefetchCancellations)
    }

    private class RecordingMemoryCache : MemoryCache {
        var clearCount = 0
        override val size = 0L
        override var maxSize = 1L
        @OptIn(coil3.annotation.ExperimentalCoilApi::class)
        override val initialMaxSize = 1L
        override val keys = emptySet<MemoryCache.Key>()
        override fun get(key: MemoryCache.Key): MemoryCache.Value? = null
        override fun set(key: MemoryCache.Key, value: MemoryCache.Value) = Unit
        override fun remove(key: MemoryCache.Key) = false
        override fun trimToSize(size: Long) = Unit
        override fun clear() {
            clearCount += 1
        }
    }
}
