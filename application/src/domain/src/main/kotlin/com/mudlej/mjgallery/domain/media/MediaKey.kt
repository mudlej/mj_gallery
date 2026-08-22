package com.mudlej.mjgallery.domain.media

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

enum class MediaKind(val canonicalDiscriminator: Byte) {
    IMAGE(1),
    VIDEO(2),
    ;

    companion object {
        fun fromCanonicalDiscriminator(value: Byte): Either<MediaKeyCodecFailure, MediaKind> =
            entries.firstOrNull { it.canonicalDiscriminator == value }?.right()
                ?: MediaKeyCodecFailure.UNKNOWN_KIND.left()
    }
}

enum class MediaKeyValidationFailure {
    BLANK_VOLUME_NAME,
    MALFORMED_VOLUME_NAME,
    NEGATIVE_MEDIA_STORE_ID,
}

@ConsistentCopyVisibility
data class MediaKey private constructor(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
) {
    companion object {
        fun create(
            volumeName: String,
            kind: MediaKind,
            mediaStoreId: Long,
        ): Either<MediaKeyValidationFailure, MediaKey> = when {
            volumeName.isBlank() -> MediaKeyValidationFailure.BLANK_VOLUME_NAME.left()
            !volumeName.isWellFormedUtf16() -> MediaKeyValidationFailure.MALFORMED_VOLUME_NAME.left()
            mediaStoreId < 0L -> MediaKeyValidationFailure.NEGATIVE_MEDIA_STORE_ID.left()
            else -> MediaKey(volumeName, kind, mediaStoreId).right()
        }
    }
}

enum class MediaKeyCodecFailure {
    EMPTY_INPUT,
    UNSUPPORTED_VERSION,
    INVALID_VOLUME_LENGTH,
    INVALID_UTF8,
    BLANK_VOLUME_NAME,
    UNKNOWN_KIND,
    NEGATIVE_MEDIA_STORE_ID,
    TRAILING_BYTES,
}

class MediaKeyCodec {
    fun encode(key: MediaKey): ByteArray {
        val volumeBytes = key.volumeName.toByteArray(StandardCharsets.UTF_8)
        val result = ByteBuffer.allocate(HEADER_SIZE + volumeBytes.size + TRAILER_SIZE)
            .order(ByteOrder.BIG_ENDIAN)
        result.put(VERSION)
        result.putInt(volumeBytes.size)
        result.put(volumeBytes)
        result.put(key.kind.canonicalDiscriminator)
        result.putLong(key.mediaStoreId)
        return result.array()
    }

    fun decode(canonicalBytes: ByteArray): Either<MediaKeyCodecFailure, MediaKey> {
        if (canonicalBytes.isEmpty()) return MediaKeyCodecFailure.EMPTY_INPUT.left()
        if (canonicalBytes.size < MINIMUM_SIZE) return MediaKeyCodecFailure.INVALID_VOLUME_LENGTH.left()

        val buffer = ByteBuffer.wrap(canonicalBytes).order(ByteOrder.BIG_ENDIAN)
        if (buffer.get() != VERSION) return MediaKeyCodecFailure.UNSUPPORTED_VERSION.left()

        val volumeLength = buffer.getInt()
        if (volumeLength <= 0 || volumeLength > buffer.remaining() - TRAILER_SIZE) {
            return MediaKeyCodecFailure.INVALID_VOLUME_LENGTH.left()
        }
        if (buffer.remaining() != volumeLength + TRAILER_SIZE) {
            return MediaKeyCodecFailure.TRAILING_BYTES.left()
        }

        val volumeBytes = ByteArray(volumeLength)
        buffer.get(volumeBytes)
        val volumeName = try {
            StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(volumeBytes))
                .toString()
        } catch (_: java.nio.charset.CharacterCodingException) {
            return MediaKeyCodecFailure.INVALID_UTF8.left()
        }
        if (volumeName.isBlank()) return MediaKeyCodecFailure.BLANK_VOLUME_NAME.left()

        val kind = when (val decoded = MediaKind.fromCanonicalDiscriminator(buffer.get())) {
            is Either.Left -> return decoded
            is Either.Right -> decoded.value
        }
        val id = buffer.long
        if (id < 0L) return MediaKeyCodecFailure.NEGATIVE_MEDIA_STORE_ID.left()

        return MediaKey.create(volumeName, kind, id).mapLeft {
            when (it) {
                MediaKeyValidationFailure.BLANK_VOLUME_NAME -> MediaKeyCodecFailure.BLANK_VOLUME_NAME
                MediaKeyValidationFailure.MALFORMED_VOLUME_NAME -> MediaKeyCodecFailure.INVALID_UTF8
                MediaKeyValidationFailure.NEGATIVE_MEDIA_STORE_ID -> MediaKeyCodecFailure.NEGATIVE_MEDIA_STORE_ID
            }
        }
    }

    private companion object {
        const val VERSION: Byte = 1
        const val HEADER_SIZE = 1 + Int.SIZE_BYTES
        const val TRAILER_SIZE = 1 + Long.SIZE_BYTES
        const val MINIMUM_SIZE = HEADER_SIZE + 1 + TRAILER_SIZE
    }
}

private fun String.isWellFormedUtf16(): Boolean {
    var index = 0
    while (index < length) {
        val current = this[index]
        when {
            current.isHighSurrogate() -> {
                if (index + 1 >= length || !this[index + 1].isLowSurrogate()) return false
                index += 2
            }
            current.isLowSurrogate() -> return false
            else -> index++
        }
    }
    return true
}
