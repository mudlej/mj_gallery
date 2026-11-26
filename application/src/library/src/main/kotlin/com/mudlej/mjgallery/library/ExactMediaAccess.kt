package com.mudlej.mjgallery.library

import android.content.ContentResolver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.library.db.LibraryDatabase
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withTimeoutOrNull

internal enum class ExactFailure { UNAVAILABLE, CHANGED, MISMATCH }

internal class ExactMediaAccess(
    private val authority: MutationAuthority,
    private val media: MediaStoreGateway,
    private val mounts: MountedVolumeGateway,
    private val permissions: MediaPermissionGateway,
    private val gates: VolumeGateRegistry,
    private val database: LibraryDatabase,
) {
    suspend fun source(key: MediaKey): Either<ExactFailure, MutationSource> {
        repeat(3) {
            if (key.volumeName !in volumes() || !permissions.currentScope().allows(key.kind)) return Either.Left(ExactFailure.UNAVAILABLE)
            if (!waitForAuthority(key)) return Either.Left(ExactFailure.UNAVAILABLE)
            val result = authority.source(MutationAction.TRASH, key)
            if (result is Either.Right) return result
            val failure = (result as Either.Left).value
            if (failure.reason !in setOf(MutationReason.SOURCE_CHANGED, MutationReason.PROVIDER_UNAVAILABLE)) {
                return Either.Left(if (failure.failure == MutationFailure.SOURCE_CHANGED) ExactFailure.CHANGED else ExactFailure.UNAVAILABLE)
            }
        }
        return Either.Left(ExactFailure.CHANGED)
    }

    suspend fun volumes() = mounts.currentSpecificVolumes()

    suspend fun fence(volume: String) = media.currentFence(setOf(volume)).getOrNull()?.volumes?.get(volume)

    suspend fun stable(key: MediaKey, version: String): Either<ExactFailure, StagedMedia?> {
        if (key.volumeName !in volumes()) return Either.Left(ExactFailure.UNAVAILABLE)
        val before = fence(key.volumeName) ?: return Either.Left(ExactFailure.UNAVAILABLE)
        if (before.opaqueVersion != version) return Either.Left(ExactFailure.CHANGED)
        val exact = media.queryExact(key)
        if (exact is Either.Left) return Either.Left(ExactFailure.UNAVAILABLE)
        val after = fence(key.volumeName) ?: return Either.Left(ExactFailure.UNAVAILABLE)
        if (after.opaqueVersion != version || after.generation < before.generation) return Either.Left(ExactFailure.CHANGED)
        return Either.Right((exact as Either.Right).value)
    }

    suspend fun waitForAuthority(key: MediaKey): Boolean {
        if (!permissions.currentScope().allows(key.kind) || key.volumeName !in volumes()) return false
        return withTimeoutOrNull(2000) {
            database.invalidationTracker.createFlow("access_state", "volume_checkpoint").map {
                val snapshot = database.libraryDao().readPublishedProjection()
                snapshot != null && snapshot.scope == permissions.currentScope() &&
                    snapshot.checkpoints.any { it.volumeName == key.volumeName && it.isTimelineReady(snapshot.accessEpoch) }
            }.first { it }
        } == true
    }

    suspend fun projectEventually(key: MediaKey, version: String, matches: (StagedMedia?) -> Boolean): Either<ExactFailure, StagedMedia?> {
        repeat(3) {
            if (!waitForAuthority(key)) return Either.Left(ExactFailure.UNAVAILABLE)
            val result = gates.withVolume(key.volumeName) {
                val read = stable(key, version)
                if (read is Either.Left) return@withVolume read
                val row = (read as Either.Right).value
                if (!matches(row)) return@withVolume Either.Left(ExactFailure.MISMATCH)
                Either.Right(project(row, key) to row)
            }
            if (result is Either.Left) return result
            val (published, row) = (result as Either.Right).value
            if (published) return Either.Right(row)
        }
        return Either.Left(ExactFailure.UNAVAILABLE)
    }

    private suspend fun project(row: StagedMedia?, key: MediaKey): Boolean {
        val scope = permissions.currentScope()
        val projection = database.libraryDao().readPublishedProjection() ?: return false
        val fence = fence(key.volumeName) ?: return false
        val checkpoint = projection.checkpoints.firstOrNull { it.volumeName == key.volumeName } ?: return false
        if (projection.scope != scope || checkpoint.opaqueVersion != fence.opaqueVersion) return false
        return database.libraryDao().commitExact(projection.accessEpoch, scope, checkpoint.copy(durableGeneration = fence.generation),
            row?.toMediaItem(projection.accessEpoch), key.kind, key.mediaStoreId, fileDated = row?.fileDated == true)
    }
}

internal inline fun <T> ContentResolver.readOriginal(uri: Uri, block: (InputStream) -> T): T {
    val options = Bundle().apply {
        if (Build.VERSION.SDK_INT >= 31) putBoolean(MediaStore.EXTRA_ACCEPT_ORIGINAL_MEDIA_FORMAT, true)
    }
    val asset = openTypedAssetFileDescriptor(MediaStore.setRequireOriginal(uri), "*/*", options)
        ?: throw IOException("Source unavailable")
    return asset.use { it.createInputStream().use(block) }
}

internal suspend fun digestStream(input: InputStream, stop: suspend () -> Boolean = { false }): Pair<Long, String> {
    val hash = MessageDigest.getInstance("SHA-256")
    val bytes = ByteArray(256 * 1024)
    var count = 0L
    while (true) {
        currentCoroutineContext().ensureActive()
        if (stop()) throw kotlinx.coroutines.CancellationException("Transfer cancelled")
        val n = input.read(bytes)
        if (n < 0) break
        hash.update(bytes, 0, n)
        count += n
    }
    return count to hash.digest().hex()
}

internal fun ByteArray.hex() = joinToString("") { "%02x".format(it.toInt() and 255) }
