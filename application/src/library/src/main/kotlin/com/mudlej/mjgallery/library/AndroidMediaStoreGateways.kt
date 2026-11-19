package com.mudlej.mjgallery.library

import android.content.ContentUris
import android.content.ContentResolver
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDateSources
import com.mudlej.mjgallery.domain.media.timelineInstant
import com.mudlej.mjgallery.library.db.CaptureDateDao
import java.time.ZoneId
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

@Singleton
class AndroidMountedVolumeGateway @Inject constructor(
    @ApplicationContext private val context: Context,
    @LibraryIo private val ioDispatcher: CoroutineDispatcher,
) : MountedVolumeGateway {
    override suspend fun currentSpecificVolumes(): Set<String> = withContext(ioDispatcher) {
        MediaStore.getExternalVolumeNames(context).toSet()
    }
}

@Singleton
class AndroidMediaStoreGateway @Inject constructor(
    @ApplicationContext private val context: Context,
    @LibraryIo private val ioDispatcher: CoroutineDispatcher,
    private val captureDates: CaptureDateDao,
) : MediaStoreGateway {
    private val resolver: ContentResolver get() = context.contentResolver

    override suspend fun stageFullReplacement(
        volumeNames: Set<String>,
        scope: MediaAccessScope,
        runSink: SnapshotRunSink,
    ): Either<MediaStoreFailure, SnapshotFence> = withContext(ioDispatcher) {
        var activeVolume = volumeNames.firstOrNull().orEmpty()
        var activeKind: MediaKind? = null
        try {
            val initial = captureFence(volumeNames)
            if (initial is Either.Left) return@withContext initial
            val initialFence = (initial as Either.Right).value
            val kinds = scope.inScopeKinds()
            for (volume in volumeNames.sorted()) {
                activeVolume = volume
                for (kind in kinds) {
                    activeKind = kind
                    scanRows(volume, kind, null, null, runSink).leftOrNull()?.let {
                        return@withContext it.left()
                    }
                }
            }
            val catchUp = captureFence(volumeNames)
            if (catchUp is Either.Left) return@withContext catchUp
            val catchUpFence = (catchUp as Either.Right).value
            for (volume in volumeNames) {
                val before = initialFence.volumes.getValue(volume)
                val after = catchUpFence.volumes.getValue(volume)
                if (before.opaqueVersion != after.opaqueVersion || after.generation < before.generation) {
                    return@withContext MediaStoreFailure.StaleSnapshot(volume).left()
                }
            }
            for (volume in volumeNames.sorted()) {
                activeVolume = volume
                for (kind in kinds) {
                    activeKind = kind
                    scanRows(
                        volume = volume,
                        kind = kind,
                        generationAfter = initialFence.volumes.getValue(volume).generation,
                        generationAtMost = catchUpFence.volumes.getValue(volume).generation,
                        runSink = runSink,
                    ).leftOrNull()?.let { return@withContext it.left() }
                }
            }
            for (volume in volumeNames.sorted()) {
                activeVolume = volume
                for (kind in kinds) {
                    activeKind = kind
                    scanAccessibleIds(volume, kind, runSink).leftOrNull()?.let {
                        return@withContext it.left()
                    }
                    runSink.discardInaccessible(volume, kind)
                }
            }
            catchUpFence.right()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cancelled: OperationCanceledException) {
            currentCoroutineContext().ensureActive()
            MediaStoreFailure.QueryUnavailable(activeVolume, activeKind).left()
        } catch (_: SecurityException) {
            MediaStoreFailure.PermissionDenied(activeVolume, activeKind).left()
        } catch (_: IllegalArgumentException) {
            MediaStoreFailure.QueryUnavailable(activeVolume, activeKind).left()
        } catch (_: SQLiteException) {
            MediaStoreFailure.ProviderUnavailable(activeVolume).left()
        }
    }

    override suspend fun queryExact(
        key: MediaKey,
    ): Either<MediaStoreFailure, StagedMedia?> = withContext(ioDispatcher) {
        try {
            withCursor(
                volume = key.volumeName,
                kind = key.kind,
                projection = ROW_PROJECTION,
                selection = null,
                selectionArgs = null,
                queryUri = ContentUris.withAppendedId(
                    collectionUri(key.volumeName, key.kind),
                    key.mediaStoreId,
                ),
                includeInactive = true,
            ) { cursor ->
                if (!cursor.moveToFirst()) {
                    null.right()
                } else {
                    val nowMillis = System.currentTimeMillis()
                    val zone = ZoneId.systemDefault()
                    val images = ArrayList<StagedImage>(1)
                    val row = cursor.toStagedMedia(key.volumeName, key.kind, nowMillis, zone, 0, images)
                        ?: return@withCursor MediaStoreFailure.MalformedRow(
                            key.volumeName,
                            key.kind,
                        ).left()
                    val embedded = images.firstOrNull()?.let { image ->
                        captureDates.find(key.volumeName, MediaKind.IMAGE, row.mediaStoreId)
                            ?.embeddedFor(image.sources.dateModifiedSeconds, row.size)
                            ?.takeIf { captureDates.pendingIn(key.volumeName, MediaKind.IMAGE, listOf(row.mediaStoreId)).isEmpty() }
                            ?.let { image.sources.copy(embedded = it) }
                    }
                    (embedded?.let { row.datedBy(it, nowMillis, zone) } ?: row).right()
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cancelled: OperationCanceledException) {
            currentCoroutineContext().ensureActive()
            MediaStoreFailure.QueryUnavailable(key.volumeName, key.kind).left()
        } catch (_: SecurityException) {
            MediaStoreFailure.PermissionDenied(key.volumeName, key.kind).left()
        } catch (_: IllegalArgumentException) {
            MediaStoreFailure.QueryUnavailable(key.volumeName, key.kind).left()
        } catch (_: SQLiteException) {
            MediaStoreFailure.ProviderUnavailable(key.volumeName).left()
        }
    }

    override suspend fun stageCanonicalDelta(
        volumeName: String,
        scope: MediaAccessScope,
        opaqueVersion: String,
        durableGeneration: Long,
        runSink: SnapshotRunSink,
    ): Either<MediaStoreFailure, VolumeFence> = withContext(ioDispatcher) {
        var activeKind: MediaKind? = null
        try {
            val initial = captureFence(setOf(volumeName))
            if (initial is Either.Left) return@withContext initial.value.left()
            val fence = (initial as Either.Right).value.volumes.getValue(volumeName)
            if (
                fence.opaqueVersion != opaqueVersion ||
                fence.generation < durableGeneration
            ) {
                return@withContext MediaStoreFailure.StaleSnapshot(volumeName).left()
            }
            for (kind in scope.inScopeKinds()) {
                activeKind = kind
                scanRows(
                    volume = volumeName,
                    kind = kind,
                    generationAfter = durableGeneration,
                    generationAtMost = fence.generation,
                    runSink = runSink,
                ).leftOrNull()?.let { return@withContext it.left() }
                scanAccessibleIds(volumeName, kind, runSink).leftOrNull()?.let {
                    return@withContext it.left()
                }
                runSink.discardInaccessible(volumeName, kind)
            }
            val after = captureFence(setOf(volumeName))
            if (after is Either.Left) return@withContext after.value.left()
            val afterFence = (after as Either.Right).value.volumes.getValue(volumeName)
            if (
                afterFence.opaqueVersion != opaqueVersion ||
                afterFence.generation < fence.generation
            ) {
                return@withContext MediaStoreFailure.StaleSnapshot(volumeName).left()
            }
            fence.right()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (cancelled: OperationCanceledException) {
            currentCoroutineContext().ensureActive()
            MediaStoreFailure.QueryUnavailable(volumeName, activeKind).left()
        } catch (_: SecurityException) {
            MediaStoreFailure.PermissionDenied(volumeName, activeKind).left()
        } catch (_: IllegalArgumentException) {
            MediaStoreFailure.QueryUnavailable(volumeName, activeKind).left()
        } catch (_: SQLiteException) {
            MediaStoreFailure.ProviderUnavailable(volumeName).left()
        }
    }

    override suspend fun currentFence(
        volumeNames: Set<String>,
    ): Either<MediaStoreFailure, SnapshotFence> = withContext(ioDispatcher) {
        captureFence(volumeNames)
    }

    private fun captureFence(volumeNames: Set<String>): Either<MediaStoreFailure, SnapshotFence> {
        val facts = LinkedHashMap<String, VolumeFence>(volumeNames.size)
        for (volume in volumeNames.sorted()) {
            try {
                facts[volume] = VolumeFence(
                    opaqueVersion = MediaStore.getVersion(context, volume),
                    generation = MediaStore.getGeneration(context, volume),
                )
            } catch (_: SecurityException) {
                return MediaStoreFailure.PermissionDenied(volume, null).left()
            } catch (_: IllegalArgumentException) {
                return MediaStoreFailure.ProviderUnavailable(volume).left()
            } catch (_: SQLiteException) {
                return MediaStoreFailure.ProviderUnavailable(volume).left()
            }
        }
        return SnapshotFence(facts).right()
    }

    private suspend fun scanRows(
        volume: String,
        kind: MediaKind,
        generationAfter: Long?,
        generationAtMost: Long?,
        runSink: SnapshotRunSink,
    ): Either<MediaStoreFailure, Unit> {
        val selectionArguments = ArrayList<String>(2)
        val selectionClauses = ArrayList<String>(2)
        if (generationAfter != null) {
            selectionClauses += "${MediaStore.MediaColumns.GENERATION_MODIFIED} > ?"
            selectionArguments += generationAfter.toString()
        }
        if (generationAtMost != null) {
            selectionClauses += "${MediaStore.MediaColumns.GENERATION_MODIFIED} <= ?"
            selectionArguments += generationAtMost.toString()
        }
        val selection = selectionClauses.takeIf { it.isNotEmpty() }?.joinToString(" AND ")
        val selectionArgs = selectionArguments.takeIf { it.isNotEmpty() }?.toTypedArray()
        return withCursor(
            volume,
            kind,
            ROW_PROJECTION,
            selection,
            selectionArgs,
            includeInactive = true,
        ) { cursor ->
            val rows = ArrayList<StagedMedia>(BATCH_SIZE)
            val images = ArrayList<StagedImage>()
            val held = ArrayList<StagedMedia>()
            val nowMillis = System.currentTimeMillis()
            val zone = ZoneId.systemDefault()
            suspend fun stage() {
                if (images.isNotEmpty()) {
                    val ids = images.map { rows[it.index].mediaStoreId }
                    val cached = captureDates.findIn(volume, MediaKind.IMAGE, ids).associateBy { it.mediaStoreId }
                    val waiting = if (cached.isEmpty()) emptySet() else captureDates.pendingIn(volume, MediaKind.IMAGE, ids).toSet()
                    for (image in images) {
                        val row = rows[image.index]
                        val embedded = cached[row.mediaStoreId]
                            ?.embeddedFor(image.sources.dateModifiedSeconds, row.size) ?: continue
                        val dated = row.datedBy(image.sources.copy(embedded = embedded), nowMillis, zone)
                        if (row.mediaStoreId in waiting) held += dated else rows[image.index] = dated
                    }
                    images.clear()
                }
                runSink.stage(rows)
                rows.clear()
                if (held.isNotEmpty()) {
                    val still = captureDates.pendingIn(volume, MediaKind.IMAGE, held.map(StagedMedia::mediaStoreId)).toSet()
                    runSink.stage(held.filter { it.mediaStoreId !in still })
                    held.clear()
                }
            }
            while (cursor.moveToNext()) {
                currentCoroutineContext().ensureActive()
                val row = cursor.toStagedMedia(volume, kind, nowMillis, zone, rows.size, images)
                    ?: return@withCursor MediaStoreFailure.MalformedRow(volume, kind).left()
                rows += row
                if (rows.size == BATCH_SIZE) stage()
            }
            if (rows.isNotEmpty()) stage()
            Unit.right()
        }
    }

    private suspend fun scanAccessibleIds(
        volume: String,
        kind: MediaKind,
        runSink: SnapshotRunSink,
    ): Either<MediaStoreFailure, Unit> = withCursor(
        volume = volume,
        kind = kind,
        projection = ID_PROJECTION,
        selection = "${MediaStore.MediaColumns.IS_PENDING} = 0" +
            (runSink.idSweepAfterGeneration?.let { " AND ${MediaStore.MediaColumns.GENERATION_MODIFIED} > ?" } ?: ""),
        includeInactive = true,
        selectionArgs = runSink.idSweepAfterGeneration?.let { arrayOf(it.toString()) },
    ) { cursor ->
        val ids = ArrayList<Long>(BATCH_SIZE)
        val idColumn = cursor.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
        while (cursor.moveToNext()) {
            currentCoroutineContext().ensureActive()
            val id = cursor.getLong(idColumn)
            if (id < 0L) return@withCursor MediaStoreFailure.MalformedRow(volume, kind).left()
            ids += id
            if (ids.size == BATCH_SIZE) {
                runSink.markAccessible(volume, kind, ids)
                ids.clear()
            }
        }
        if (ids.isNotEmpty()) runSink.markAccessible(volume, kind, ids)
        Unit.right()
    }

    private suspend fun <T> withCursor(
        volume: String,
        kind: MediaKind,
        projection: Array<String>,
        selection: String?,
        selectionArgs: Array<String>?,
        queryUri: Uri = collectionUri(volume, kind),
        includeInactive: Boolean = false,
        block: suspend (Cursor) -> Either<MediaStoreFailure, T>,
    ): Either<MediaStoreFailure, T> {
        val cancellationSignal = CancellationSignal()
        val cancellationRegistration = currentCoroutineContext().job.invokeOnCompletion { cause ->
            if (cause is CancellationException) cancellationSignal.cancel()
        }
        return try {
            val cursor = resolver.query(
                queryUri,
                projection,
                Bundle().apply {
                    selection?.let {
                        putString(ContentResolver.QUERY_ARG_SQL_SELECTION, it)
                    }
                    selectionArgs?.let {
                        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, it)
                    }
                    putString(
                        ContentResolver.QUERY_ARG_SQL_SORT_ORDER,
                        "${MediaStore.MediaColumns._ID} ASC",
                    )
                    if (includeInactive) {
                        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                    }
                },
                cancellationSignal,
            ) ?: return MediaStoreFailure.QueryUnavailable(volume, kind).left()
            cursor.use { block(it) }
        } finally {
            cancellationRegistration.dispose()
        }
    }

    private class StagedImage(val index: Int, val sources: TimelineDateSources)

    private fun StagedMedia.datedBy(sources: TimelineDateSources, nowMillis: Long, zone: ZoneId): StagedMedia {
        val instant = timelineInstant(sources, nowMillis, zone)
        return copy(timelineInstant = instant, fileDated = instant == sources.embedded?.localMillis)
    }

    private fun Cursor.toStagedMedia(
        volume: String,
        kind: MediaKind,
        nowMillis: Long,
        zone: ZoneId,
        index: Int,
        images: MutableList<StagedImage>,
    ): StagedMedia? {
        val id = getLong(getColumnIndexOrThrow(MediaStore.MediaColumns._ID))
        val dateTaken = getLong(getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_TAKEN))
        val dateAdded = getLong(getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_ADDED)).coerceAtLeast(0L)
        if (id < 0L) return null
        val displayName = getString(getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)).orEmpty()
        val sources = TimelineDateSources(
            dateTakenMillis = dateTaken,
            dateModifiedSeconds = getLong(getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)),
            dateAddedSeconds = dateAdded,
            displayName = displayName,
        )
        if (kind == MediaKind.IMAGE) images += StagedImage(index, sources)
        val instant = timelineInstant(sources, nowMillis, zone)
        return StagedMedia(
            volumeName = volume,
            kind = kind,
            mediaStoreId = id,
            relativePath = getString(getColumnIndexOrThrow(MediaStore.MediaColumns.RELATIVE_PATH)),
            displayName = displayName,
            mimeType = getString(getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)).orEmpty(),
            width = getInt(getColumnIndexOrThrow(MediaStore.MediaColumns.WIDTH)).coerceAtLeast(0),
            height = getInt(getColumnIndexOrThrow(MediaStore.MediaColumns.HEIGHT)).coerceAtLeast(0),
            durationMillis = getLong(getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION)).coerceAtLeast(0L),
            timelineInstant = instant,
            dateAdded = dateAdded,
            generationModified = getLong(getColumnIndexOrThrow(MediaStore.MediaColumns.GENERATION_MODIFIED)).coerceAtLeast(0L),
            size = getLong(getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)).coerceAtLeast(0L),
            expiresAtSeconds = nullableLong(MediaStore.MediaColumns.DATE_EXPIRES),
            generationAdded = nullableLong(MediaStore.MediaColumns.GENERATION_ADDED),
            dateTakenMillis = dateTaken.takeIf { it > 0L },
            isPending =
                getInt(getColumnIndexOrThrow(MediaStore.MediaColumns.IS_PENDING)) != 0,
            isTrashed =
                getInt(getColumnIndexOrThrow(MediaStore.MediaColumns.IS_TRASHED)) != 0,
        )
    }

    private fun Cursor.nullableLong(column: String): Long? = getColumnIndexOrThrow(column).let { if (isNull(it)) null else getLong(it).takeIf { value -> value >= 0 } }

    private fun collectionUri(volume: String, kind: MediaKind): Uri = when (kind) {
        MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(volume)
        MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(volume)
    }

    private fun MediaAccessScope.inScopeKinds(): List<MediaKind> = buildList(2) {
        if (images != MediaGrant.DENIED) add(MediaKind.IMAGE)
        if (videos != MediaGrant.DENIED) add(MediaKind.VIDEO)
    }

    private companion object {
        const val BATCH_SIZE = 400
        val ID_PROJECTION = arrayOf(MediaStore.MediaColumns._ID)
        val ROW_PROJECTION = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
            MediaStore.MediaColumns.DURATION,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.GENERATION_MODIFIED,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.IS_PENDING,
            MediaStore.MediaColumns.IS_TRASHED,
            MediaStore.MediaColumns.DATE_EXPIRES,
            MediaStore.MediaColumns.GENERATION_ADDED,
        )
    }
}
