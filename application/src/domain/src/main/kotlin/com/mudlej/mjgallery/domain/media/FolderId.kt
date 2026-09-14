package com.mudlej.mjgallery.domain.media

import kotlinx.serialization.Serializable

@Serializable
data class FolderId(val volumeName: String, val relativePath: String) {
    init {
        require(volumeName.isNotBlank())
        require(relativePath.isNotEmpty())
    }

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
