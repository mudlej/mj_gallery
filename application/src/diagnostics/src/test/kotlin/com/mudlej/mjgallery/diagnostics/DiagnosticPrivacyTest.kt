package com.mudlej.mjgallery.diagnostics

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.domain.media.MediaKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DiagnosticPrivacyTest {
    @Test
    fun `media token is stable 128 bit and rotates with key and epoch`() {
        val key = MediaKey.create("external_primary", MediaKind.IMAGE, 42)
            .fold({ error("fixture invalid: $it") }, { it })
        val firstMetadata = metadata(epochByte = 1, keyByte = 2)
        val sameMetadata = metadata(epochByte = 1, keyByte = 2)
        val keyRotatedMetadata = metadata(epochByte = 1, keyByte = 3)
        val epochRotatedMetadata = metadata(epochByte = 2, keyByte = 2)

        val first = DiagnosticMediaTokenizer(firstMetadata, MediaKeyCodec()).tokenize(key)
        val same = DiagnosticMediaTokenizer(sameMetadata, MediaKeyCodec()).tokenize(key)
        val keyRotated = DiagnosticMediaTokenizer(keyRotatedMetadata, MediaKeyCodec()).tokenize(key)
        val epochRotated = DiagnosticMediaTokenizer(epochRotatedMetadata, MediaKeyCodec()).tokenize(key)

        assertEquals(22, first.token.value.length)
        assertEquals(first, same)
        assertNotEquals(first, keyRotated)
        assertNotEquals(first.token, keyRotated.token)
        assertEquals(first.epoch, keyRotated.epoch)
        assertNotEquals(first, epochRotated)
        assertEquals(first.token, epochRotated.token)
        assertNotEquals(first.epoch, epochRotated.epoch)
        assertTrue("external_primary" !in first.token.value)
        assertTrue("42" !in first.token.value)
    }

    @Test
    fun `hostile values cannot enter identifier-backed sinks`() {
        val hostile = "/storage/emulated/0/DCIM/secret.jpg\nhttps://host/?caption=private"
        assertThrows(IllegalArgumentException::class.java) { SafeIdentifier.checked(hostile) }

        val sanitized = SafeIdentifier.sanitizedSystemFact(hostile)
        assertEquals("unknown", sanitized.value)
        assertTrue("secret" !in sanitized.value)
        assertTrue("https" !in sanitized.value)
    }

    private fun metadata(epochByte: Byte, keyByte: Byte) = DiagnosticMetadata(
        epochBytes = ByteArray(DiagnosticMetadata.EPOCH_BYTES) { epochByte },
        hmacKey = ByteArray(DiagnosticMetadata.HMAC_KEY_BYTES) { keyByte },
        wallHighWaterMillis = 1,
        exitFingerprints = emptyList(),
    )
}
