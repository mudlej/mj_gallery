package com.mudlej.mjgallery.domain.media

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable(with = AlbumIdSerializer::class)
data class AlbumId(
    val volumeName: String,
    val relativePath: String,
) {
    init {
        require(volumeName.isNotBlank())
    }
}

object AlbumIdSerializer : KSerializer<AlbumId> {
    override val descriptor: SerialDescriptor = DirectoryIdSurrogate.serializer().descriptor

    override fun serialize(encoder: Encoder, value: AlbumId) {
        encoder.encodeSerializableValue(
            DirectoryIdSurrogate.serializer(),
            DirectoryIdSurrogate(value.volumeName, value.relativePath),
        )
    }

    override fun deserialize(decoder: Decoder): AlbumId {
        val value = decoder.decodeSerializableValue(DirectoryIdSurrogate.serializer())
        if (value.volumeName.isBlank()) throw SerializationException("Album volume is blank")
        return AlbumId(value.volumeName, value.relativePath)
    }
}
