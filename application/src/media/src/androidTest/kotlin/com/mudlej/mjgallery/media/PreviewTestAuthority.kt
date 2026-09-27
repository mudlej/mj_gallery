package com.mudlej.mjgallery.media

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaReadAuthority
import com.mudlej.mjgallery.domain.media.MediaReadFailure
import com.mudlej.mjgallery.domain.media.MediaReadIdentity
import com.mudlej.mjgallery.domain.media.MediaReadPermit

internal class PreviewTestAuthority : MediaReadAuthority {
    var permit = MediaReadPermit("test-volume", 1)
    var allowed = true
    var beforeRead: suspend () -> Unit = {}
    var recorded = false
    val authorizations = java.util.concurrent.atomic.AtomicInteger()
    override fun volumeVersion(volumeName: String): String? = permit.volumeVersion.takeIf { allowed }
    override fun currentPermit(source: MediaReadIdentity) = permit.takeIf { recorded && allowed }
    override suspend fun authorize(source: MediaReadIdentity): Either<MediaReadFailure, MediaReadPermit> {
        authorizations.incrementAndGet()
        beforeRead()
        return if (allowed) permit.right().also { recorded = true } else MediaReadFailure.UNAVAILABLE.left().also { recorded = false }
    }
    override fun observe(source: MediaReadIdentity) = kotlinx.coroutines.flow.flow {
        emit(authorize(source).getOrNull())
        kotlinx.coroutines.awaitCancellation()
    }
}
