package com.mudlej.mjgallery.domain.media

import kotlinx.serialization.Serializable

@Serializable
data class AlbumId(
    val volumeName: String,
    val relativePath: String,
) {
    init {
        require(volumeName.isNotBlank())
    }
}
