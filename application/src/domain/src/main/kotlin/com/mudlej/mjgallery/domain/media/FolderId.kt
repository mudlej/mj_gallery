package com.mudlej.mjgallery.domain.media

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

@Serializable(with = FolderIdSerializer::class)
data class FolderId(val volumeName: String, val relativePath: String) {
    init {
        require(volumeName.isNotBlank())
    }

    val isRoot: Boolean
        get() = relativePath.isEmpty()

    val parent: FolderId?
        get() {
            val last = relativePath.lastIndex - if (relativePath.endsWith('/')) 1 else 0
            val separator = relativePath.lastIndexOf('/', last)
            return if (separator < 0) null else copy(relativePath = relativePath.substring(0, separator + 1))
        }

    val name: String
        get() {
            val start = parent?.relativePath?.length ?: 0
            val end = relativePath.length - if (relativePath.endsWith('/')) 1 else 0
            return relativePath.substring(start, end).ifEmpty { "/" }
        }

    val stableKey: String
        get() = "folder:${volumeName.length}:$volumeName:${relativePath.length}:$relativePath"
}

object FolderIdSerializer : KSerializer<FolderId> {
    override val descriptor: SerialDescriptor = DirectoryIdSurrogate.serializer().descriptor

    override fun serialize(encoder: Encoder, value: FolderId) {
        encoder.encodeSerializableValue(
            DirectoryIdSurrogate.serializer(),
            DirectoryIdSurrogate(value.volumeName, value.relativePath),
        )
    }

    override fun deserialize(decoder: Decoder): FolderId {
        val value = decoder.decodeSerializableValue(DirectoryIdSurrogate.serializer())
        if (value.volumeName.isBlank()) throw SerializationException("Folder volume is blank")
        return FolderId(value.volumeName, value.relativePath)
    }
}

@Serializable
internal data class DirectoryIdSurrogate(
    val volumeName: String,
    val relativePath: String,
)
