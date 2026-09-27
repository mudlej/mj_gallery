package com.mudlej.mjgallery.media

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import coil3.ImageLoader
import coil3.asImage
import coil3.memory.MemoryCache
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaReadAuthority
import com.mudlej.mjgallery.domain.media.MediaReadIdentity
import com.mudlej.mjgallery.domain.media.MediaReadPermit
import arrow.core.right
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PreviewMemoryLookupBenchmarkTest {
    @Test fun lookupCostWithOneThousandWarmSources() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cache = PrioritizedPreviewMemoryCache(MemoryCache.Builder().maxSizeBytes(96L * 1024 * 1024).build(), PreviewCoverKeys())
        val loader = ImageLoader.Builder(context).memoryCache { cache }.build()
        val permit = MediaReadPermit("benchmark-volume", 1)
        val authority = object : MediaReadAuthority {
            override fun currentPermit(source: MediaReadIdentity) = permit
            override fun volumeVersion(volumeName: String) = permit.volumeVersion
            override fun observe(source: MediaReadIdentity) = flowOf(permit)
            override suspend fun authorize(source: MediaReadIdentity) = permit.right()
        }
        try {
            val pixel = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888).asImage()
            val warm = (1L..1_000L).map { id ->
                PreviewSource(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!, 1, 1_000, 128)
            }
            warm.forEach { source ->
                cache[MemoryCache.Key(source.identity.canonicalKey + previewVersionSuffix(permit.volumeVersion))] =
                    MemoryCache.Value(pixel)
            }
            assertEquals(1_000, cache.keys.size)
            val engine = CoilPreviewWorkEngine(context, loader, authority)
            val exact = warm[500]
            val fallback = exact.copy(actualEdgePx = 256)
            assertNotNull(engine.cached(exact, permit))
            assertNotNull(engine.cached(fallback, permit))
            repeat(3) {
                repeat(100) { engine.cached(exact, permit); engine.cached(fallback, permit) }
            }
            val firstLookupStarted = System.nanoTime()
            warm.take(400).forEach { assertNotNull(engine.cached(it.copy(actualEdgePx = 256), permit)) }
            val firstFallbackNanos = (System.nanoTime() - firstLookupStarted) / 400
            fun nanosPerLookup(source: PreviewSource): Long {
                val started = System.nanoTime()
                repeat(400) { assertNotNull(engine.cached(source, permit)) }
                return (System.nanoTime() - started) / 400
            }
            val exactNanos = nanosPerLookup(exact)
            val fallbackNanos = nanosPerLookup(fallback)
            assertTrue(fallbackNanos > 0)
            println("preview-cache-lookup: keys=${cache.keys.size}, exact=${exactNanos}ns, " +
                "first-fallback=${firstFallbackNanos}ns, indexed-fallback=${fallbackNanos}ns")
        } finally {
            loader.shutdown()
        }
    }
}
