package com.mudlej.mjgallery.library

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

enum class MediaAccessKind { IMAGE, VIDEO }

fun classifyMediaAccess(
    sdk: Int,
    imageGranted: Boolean,
    videoGranted: Boolean,
    selectedGranted: Boolean,
): MediaAccessScope {
    if (sdk <= Build.VERSION_CODES.S_V2) {
        val grant = if (imageGranted || videoGranted) MediaGrant.FULL else MediaGrant.DENIED
        return MediaAccessScope(grant, grant)
    }
    if (sdk == Build.VERSION_CODES.TIRAMISU) {
        return MediaAccessScope(
            images = if (imageGranted) MediaGrant.FULL else MediaGrant.DENIED,
            videos = if (videoGranted) MediaGrant.FULL else MediaGrant.DENIED,
        )
    }
    return MediaAccessScope(
        images = when {
            imageGranted -> MediaGrant.FULL
            selectedGranted -> MediaGrant.SELECTED
            else -> MediaGrant.DENIED
        },
        videos = when {
            videoGranted -> MediaGrant.FULL
            selectedGranted -> MediaGrant.SELECTED
            else -> MediaGrant.DENIED
        },
    )
}

fun permissionsForMediaAccessRequest(sdk: Int, kinds: Set<MediaAccessKind>): Array<String> {
    if (kinds.isEmpty()) return emptyArray()
    if (sdk <= Build.VERSION_CODES.S_V2) return arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    return buildList {
        if (MediaAccessKind.IMAGE in kinds) add(Manifest.permission.READ_MEDIA_IMAGES)
        if (MediaAccessKind.VIDEO in kinds) add(Manifest.permission.READ_MEDIA_VIDEO)
        if (sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            add(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        }
    }.toTypedArray()
}

interface MediaPermissionGateway {
    fun currentScope(): MediaAccessScope
}

@Singleton
class AndroidMediaPermissionGateway @Inject constructor(
    @ApplicationContext private val context: Context,
) : MediaPermissionGateway {
    override fun currentScope(): MediaAccessScope {
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.S_V2) {
            val shared = granted(Manifest.permission.READ_EXTERNAL_STORAGE)
            return classifyMediaAccess(Build.VERSION.SDK_INT, shared, shared, false)
        }
        return classifyMediaAccess(
            sdk = Build.VERSION.SDK_INT,
            imageGranted = granted(Manifest.permission.READ_MEDIA_IMAGES),
            videoGranted = granted(Manifest.permission.READ_MEDIA_VIDEO),
            selectedGranted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED),
        )
    }

    private fun granted(permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

interface MountedVolumeGateway {
    suspend fun currentSpecificVolumes(): Set<String>
}

sealed interface MediaStoreFailure {
    data class PermissionDenied(val volumeName: String, val kind: MediaKind?) : MediaStoreFailure
    data class QueryUnavailable(val volumeName: String, val kind: MediaKind?) : MediaStoreFailure
    data class ProviderUnavailable(val volumeName: String) : MediaStoreFailure
    data class MalformedRow(val volumeName: String, val kind: MediaKind) : MediaStoreFailure
    data class StaleSnapshot(val volumeName: String) : MediaStoreFailure
}

data class VolumeFence(
    val opaqueVersion: String,
    val generation: Long,
)

data class SnapshotFence(val volumes: Map<String, VolumeFence>)

data class StagedMedia(
    val volumeName: String,
    val kind: MediaKind,
    val mediaStoreId: Long,
    val relativePath: String? = null,
    val displayName: String,
    val mimeType: String,
    val width: Int,
    val height: Int,
    val durationMillis: Long,
    val timelineInstant: Long,
    val dateAdded: Long,
    val generationModified: Long,
    val size: Long,
    val isPending: Boolean = false,
    val isTrashed: Boolean = false,
    val expiresAtSeconds: Long? = null,
    val generationAdded: Long? = null,
    val dateTakenMillis: Long? = null,
    val fileDated: Boolean = false,
)

interface SnapshotRunSink {
    val idSweepAfterGeneration: Long? get() = null
    suspend fun stage(rows: List<StagedMedia>)
    suspend fun markAccessible(volumeName: String, kind: MediaKind, mediaStoreIds: List<Long>)
    suspend fun discardInaccessible(volumeName: String, kind: MediaKind)
}

sealed interface LibraryInvalidation {
    data class Exact(val key: MediaKey) : LibraryInvalidation
    data class Collection(val volumeName: String, val kind: MediaKind) : LibraryInvalidation
    data object VolumesChanged : LibraryInvalidation
}

interface LibraryInvalidationSource {
    fun start(listener: (LibraryInvalidation) -> Unit)
    fun updateRegistrations(scope: MediaAccessScope, volumes: Set<String>)
}

interface MediaStoreGateway {
    suspend fun queryExact(key: MediaKey): Either<MediaStoreFailure, StagedMedia?>

    suspend fun stageFullReplacement(
        volumeNames: Set<String>,
        scope: MediaAccessScope,
        runSink: SnapshotRunSink,
    ): Either<MediaStoreFailure, SnapshotFence>

    suspend fun stageCanonicalDelta(
        volumeName: String,
        scope: MediaAccessScope,
        opaqueVersion: String,
        durableGeneration: Long,
        runSink: SnapshotRunSink,
    ): Either<MediaStoreFailure, VolumeFence>

    suspend fun currentFence(volumeNames: Set<String>): Either<MediaStoreFailure, SnapshotFence>
}

internal fun MediaAccessScope.allows(kind: MediaKind): Boolean = when (kind) {
    MediaKind.IMAGE -> !imagesDenied
    MediaKind.VIDEO -> !videosDenied
}
