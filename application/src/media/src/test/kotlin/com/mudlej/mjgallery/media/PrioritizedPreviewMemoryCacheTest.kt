package com.mudlej.mjgallery.media

import coil3.Canvas
import coil3.Image
import coil3.memory.MemoryCache
import com.mudlej.mjgallery.domain.media.MediaReadContext
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PrioritizedPreviewMemoryCacheTest {
    private val coverKeys = PreviewCoverKeys()
    private val cache = PrioritizedPreviewMemoryCache(
        MemoryCache.Builder().maxSizeBytes(1_000).weakReferencesEnabled(false).build(), coverKeys)

    @Test fun storedPreviewSizesAreFoundWithoutScanningAndEvictedSizesAreForgotten() {
        val media = com.mudlej.mjgallery.domain.media.MediaKey.create("external_primary",
            com.mudlej.mjgallery.domain.media.MediaKind.IMAGE, 7).getOrNull()!!
        fun rendition(size: Int) = PreviewSource(media, 1, 100, size).identity.canonicalKey + previewVersionSuffix("v|1")
        cache[key(rendition(112))] = value(100)
        cache[key(rendition(224))] = value(100)
        cache[key("mj-viewer-fit-v1|other")] = value(100)
        val prefix = PreviewSource(media, 1, 100, 1).identity.canonicalKey.substringBeforeLast('|') + "|"
        assertEquals(listOf(112, 224), cache.renditions(prefix, previewVersionSuffix("v|1")).map { it.first })
        assertEquals(emptyList<Int>(), cache.renditions(prefix, previewVersionSuffix("v|2")).map { it.first })
        cache.remove(key(rendition(112)))
        assertEquals(listOf(224), cache.renditions(prefix, previewVersionSuffix("v|1")).map { it.first })
        assertEquals(listOf(224), cache.renditions.sizes(prefix + previewVersionSuffix("v|1")))
    }

    @Test fun trashAndActiveRenditionsAreIndexedAndFoundByCanonicalKey() {
        val media = com.mudlej.mjgallery.domain.media.MediaKey.create("external_primary",
            com.mudlej.mjgallery.domain.media.MediaKind.IMAGE, 7).getOrNull()!!
        fun source(context: MediaReadContext, size: Int) = PreviewSource(media, 1, 100, size, readContext = context)
        fun stored(context: MediaReadContext, size: Int) =
            source(context, size).identity.canonicalKey + previewVersionSuffix("v|1")
        cache[key(stored(MediaReadContext.ACTIVE, 112))] = value(100)
        cache[key(stored(MediaReadContext.TRASH, 224))] = value(100)
        val active = previewRenditionLookup(source(MediaReadContext.ACTIVE, 1).identity.canonicalKey)!!
        val trash = previewRenditionLookup(source(MediaReadContext.TRASH, 1).identity.canonicalKey)!!
        val version = previewVersionSuffix("v|1")
        assertEquals(listOf(112), cache.renditions(active.prefix, active.tail + version).map { it.first })
        assertEquals(listOf(224), cache.renditions(trash.prefix, trash.tail + version).map { it.first })
        assertEquals(emptyList<Int>(),
            cache.renditions(active.prefix, active.tail + previewVersionSuffix("v|2")).map { it.first })
        assertEquals(emptyList<Int>(),
            cache.renditions(trash.prefix, trash.tail + previewVersionSuffix("v|2")).map { it.first })
        assertEquals(listOf(224), cache.renditions.sizes(trash.prefix + trash.tail + version))
    }

    @Test fun ordinaryImagesEvictBeforeCoversWithinTheSharedBudget() {
        coverKeys.add("cover-a")
        coverKeys.add("cover-b")
        cache[key("cover-a")] = value(200)
        cache[key("cover-b")] = value(200)
        repeat(20) { cache[key("tile-$it")] = value(100) }
        assertNotNull(cache[key("cover-a")])
        assertNotNull(cache[key("cover-b")])
        assertTrue(cache.size <= 1_000)
        assertNotNull(cache[key("tile-19")])
        assertNull(cache[key("tile-0")])
    }

    @Test fun coversAreBoundedToTheirShareAndUnusedShareServesOtherImages() {
        repeat(10) { cache[key("tile-$it")] = value(100) }
        assertEquals(1_000, cache.size)
        repeat(6) {
            coverKeys.add("cover-$it")
            cache[key("cover-$it")] = value(100)
        }
        assertEquals(1_000, cache.size)
        assertNotNull(cache[key("cover-5")])
        assertEquals(6, (0 until 10).count { cache[key("tile-$it")] != null })
        assertNull(cache[key("tile-3")])
        assertNotNull(cache[key("tile-4")])
    }

    @Test fun backgroundShrinkAndTrimsReleaseOrdinaryImagesFirst() {
        coverKeys.add("cover")
        cache[key("cover")] = value(300)
        repeat(7) { cache[key("tile-$it")] = value(100) }
        cache.trimToSize(500)
        assertNotNull(cache[key("cover")])
        assertTrue(cache.size <= 500)
        cache.maxSize = 400
        assertNotNull(cache[key("cover")])
        assertTrue(cache.size <= 400)
        cache.trimToSize(0)
        assertEquals(0, cache.size)
    }

    private fun key(name: String) = MemoryCache.Key(name)

    private fun value(bytes: Long) = MemoryCache.Value(object : Image {
        override val size = bytes
        override val width = 1
        override val height = 1
        override val shareable = true
        override fun draw(canvas: Canvas) = Unit
    })
}
