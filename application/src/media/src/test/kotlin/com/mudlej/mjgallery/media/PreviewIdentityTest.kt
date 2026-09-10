package com.mudlej.mjgallery.media

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PreviewIdentityTest {
    @Test
    fun `canonical identity distinguishes every source and decode term`() {
        val base = identity()
        val variants = listOf(
            base,
            identity(key = key("external|primary", MediaKind.IMAGE, 7)),
            identity(key = key("external", MediaKind.VIDEO, 7)),
            identity(key = key("external", MediaKind.IMAGE, 8)),
            identity(generation = 12),
            identity(sourceSize = 1_025),
            identity(transform = "fit"),
            identity(bucket = 120),
        )

        assertEquals(variants.size, variants.map { it.canonicalKey }.toSet().size)
        assertEquals(base.canonicalKey, identity().canonicalKey)
        assertNotEquals(
            identity(key = key("a|1:b", MediaKind.IMAGE, 7)).canonicalKey,
            identity(key = key("a", MediaKind.IMAGE, 7)).canonicalKey,
        )
    }

    @Test
    fun `size buckets never undershoot or exceed fifteen percent`() {
        (1..4_096).forEach { actual ->
            val bucket = previewDecodeSizeBucket(actual)
            assertTrue(bucket >= actual, "bucket=$bucket actual=$actual")
            assertTrue(
                bucket.toLong() * 100L <= actual.toLong() * 115L,
                "bucket=$bucket actual=$actual",
            )
        }
        assertEquals(104, previewDecodeSizeBucket(101))
        assertEquals(104, previewDecodeSizeBucket(104))
        assertEquals(112, previewDecodeSizeBucket(105))
    }

    @Test
    fun `low ram and ordinary cache percentages remain explicit hard ceilings`() {
        assertEquals(0.20, previewMemoryCachePercent(isLowRamDevice = false))
        assertEquals(0.10, previewMemoryCachePercent(isLowRamDevice = true))
        assertEquals(250L * 1024L * 1024L, PREVIEW_DISK_CACHE_MAX_BYTES)
        assertEquals(4, PREVIEW_FETCH_DECODE_PARALLELISM)
    }

    private fun identity(
        key: MediaKey = key("external", MediaKind.IMAGE, 7),
        generation: Long = 11,
        sourceSize: Long = 1_024,
        transform: String = PREVIEW_TRANSFORM_CENTER_CROP,
        bucket: Int = 112,
    ) = PreviewRequestIdentity(key, generation, sourceSize, transform, bucket)

    private fun key(volume: String, kind: MediaKind, id: Long): MediaKey =
        requireNotNull(MediaKey.create(volume, kind, id).getOrNull())
}
