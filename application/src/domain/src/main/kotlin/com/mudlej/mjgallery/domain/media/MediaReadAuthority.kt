package com.mudlej.mjgallery.domain.media

import arrow.core.Either
import kotlinx.coroutines.flow.Flow

enum class MediaReadContext { ACTIVE, TRASH }

data class MediaReadIdentity(
    val key: MediaKey,
    val generationModified: Long,
    val size: Long,
    val context: MediaReadContext = MediaReadContext.ACTIVE,
)

data class MediaReadPermit(val volumeVersion: String, val accessEpoch: Long)

enum class MediaReadFailure { UNAVAILABLE, CHANGED, TEMPORARY }

interface MediaReadAuthority {
    fun volumeVersion(volumeName: String): String?
    fun currentPermit(source: MediaReadIdentity): MediaReadPermit? = null
    suspend fun authorize(source: MediaReadIdentity): Either<MediaReadFailure, MediaReadPermit>
    fun observe(source: MediaReadIdentity): Flow<MediaReadPermit?>
}
