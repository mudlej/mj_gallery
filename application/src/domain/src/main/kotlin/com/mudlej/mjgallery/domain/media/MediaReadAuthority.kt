package com.mudlej.mjgallery.domain.media

import arrow.core.Either
import kotlinx.coroutines.flow.Flow

data class MediaReadIdentity(val key: MediaKey, val generationModified: Long, val size: Long)

data class MediaReadPermit(val volumeVersion: String, val accessEpoch: Long)

enum class MediaReadFailure { UNAVAILABLE, CHANGED }

interface MediaReadAuthority {
    fun volumeVersion(volumeName: String): String?
    suspend fun authorize(source: MediaReadIdentity): Either<MediaReadFailure, MediaReadPermit>
    fun observe(source: MediaReadIdentity): Flow<MediaReadPermit?>
}
