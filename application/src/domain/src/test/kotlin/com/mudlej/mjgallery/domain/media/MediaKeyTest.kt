package com.mudlej.mjgallery.domain.media

import arrow.core.Either
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

class MediaKeyTest {
    private val codec = MediaKeyCodec()

    @Test
    fun `validation rejects blank malformed and negative external identity values`() {
        assertEquals(
            MediaKeyValidationFailure.BLANK_VOLUME_NAME,
            (MediaKey.create("\u2003", MediaKind.IMAGE, 0) as Either.Left).value,
        )
        assertEquals(
            MediaKeyValidationFailure.MALFORMED_VOLUME_NAME,
            (MediaKey.create("bad\uD800", MediaKind.IMAGE, 0) as Either.Left).value,
        )
        assertEquals(
            MediaKeyValidationFailure.NEGATIVE_MEDIA_STORE_ID,
            (MediaKey.create("external", MediaKind.VIDEO, -1) as Either.Left).value,
        )
    }

    @Test
    fun `zero and maximum signed IDs are valid boundaries`() {
        assertEquals(0L, key("external", MediaKind.IMAGE, 0).mediaStoreId)
        assertEquals(Long.MAX_VALUE, key("external", MediaKind.VIDEO, Long.MAX_VALUE).mediaStoreId)
    }

    @Test
    fun `version one bytes have fixed big endian unambiguous layout`() {
        val encoded = codec.encode(key("a", MediaKind.IMAGE, 0))

        assertArrayEquals(
            byteArrayOf(
                1,
                0, 0, 0, 1,
                'a'.code.toByte(),
                1,
                0, 0, 0, 0, 0, 0, 0, 0,
            ),
            encoded,
        )
    }

    @Test
    fun `canonical encoding is injective across field boundaries and round trips Unicode`() {
        val values = listOf(
            key("a", MediaKind.IMAGE, 1),
            key("a", MediaKind.IMAGE, 256),
            key("a", MediaKind.VIDEO, 1),
            key("a1", MediaKind.IMAGE, 0),
            key("a", MediaKind.IMAGE, 0),
            key("خارجي", MediaKind.VIDEO, Long.MAX_VALUE),
            key("a\u0000b", MediaKind.IMAGE, 7),
        )

        val encodings = values.map { codec.encode(it).toList() }
        assertEquals(encodings.size, encodings.toSet().size)
        values.forEach { expected ->
            assertEquals(expected, (codec.decode(codec.encode(expected)) as Either.Right).value)
        }
        assertNotEquals(codec.encode(values[0]).toList(), codec.encode(values[1]).toList())
    }

    @Test
    fun `decoder rejects discriminating corruptions instead of aliasing a valid key`() {
        val canonical = codec.encode(key("external", MediaKind.IMAGE, 4))

        assertFailure(canonical.copyOf().also { it[0] = 2 }, MediaKeyCodecFailure.UNSUPPORTED_VERSION)
        assertFailure(canonical.copyOf().also { it[4] = 0 }, MediaKeyCodecFailure.INVALID_VOLUME_LENGTH)
        assertFailure(canonical.copyOf().also { it[5] = 0xC0.toByte() }, MediaKeyCodecFailure.INVALID_UTF8)
        assertFailure(canonical.copyOf().also { it[5 + "external".length] = 99 }, MediaKeyCodecFailure.UNKNOWN_KIND)
        assertFailure(canonical.copyOf().also { it[it.lastIndex - 7] = 0x80.toByte() }, MediaKeyCodecFailure.NEGATIVE_MEDIA_STORE_ID)
        assertFailure(canonical + 0, MediaKeyCodecFailure.TRAILING_BYTES)
        assertInstanceOf(Either.Left::class.java, codec.decode(byteArrayOf()))
    }

    private fun assertFailure(bytes: ByteArray, expected: MediaKeyCodecFailure) {
        assertEquals(expected, (codec.decode(bytes) as Either.Left).value)
    }

    private fun key(volume: String, kind: MediaKind, id: Long): MediaKey =
        (MediaKey.create(volume, kind, id) as Either.Right).value
}
