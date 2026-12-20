package com.mudlej.mjgallery.library

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Bundle
import android.os.storage.StorageManager
import android.provider.MediaStore
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.library.db.CaptureDateDao
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import com.mudlej.mjgallery.library.db.EditCommitEntity
import com.mudlej.mjgallery.library.db.HiddenItemEntity
import com.mudlej.mjgallery.library.db.LibraryDatabase
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class AndroidEditStorage @Inject constructor(
    @ApplicationContext private val context: Context,
    authority: MutationAuthority,
    media: MediaStoreGateway,
    mounts: MountedVolumeGateway,
    private val permissions: MediaPermissionGateway,
    private val gates: VolumeGateRegistry,
    private val database: LibraryDatabase,
    @LibraryIo private val io: CoroutineDispatcher,
    private val diagnostics: DiagnosticSink = IGNORED_DIAGNOSTICS,
) : EditStorage {
    private val resolver get() = context.contentResolver
    private val exact = ExactMediaAccess(authority, media, mounts, permissions, gates, database)
    private val placement = PendingPlacement(context)
    private val root get() = File(context.noBackupFilesDir, "edit-commit")
    internal var onChunk: (suspend () -> Unit)? = null

    override suspend fun source(key: MediaKey) = call {
        exact.source(key).map {
            EditSource(it.version, it.row.generationModified, it.row.size, it.row.dateTakenMillis, it.row.mimeType, it.row.relativePath)
        }
            .mapLeft { if (it == ExactFailure.CHANGED) EditCommitFailure.SOURCE_CHANGED else EditCommitFailure.SOURCE_UNAVAILABLE }
    }

    override suspend fun freeBytes(volume: String?): Long = withContext(io) {
        try { (if (volume == null) context.noBackupFilesDir else volumeRoot(volume))?.usableSpace ?: 0L } catch (_: SecurityException) { 0L }
    }

    override suspend fun writable(folder: FolderId, kind: MediaKind): Boolean = withContext(io) {
        try { placement.writable(folder, setOf(kind), exact.volumes()) } catch (_: SecurityException) { false }
    }

    override suspend fun adopt(staged: File, id: String) = call {
        val directory = File(root, id)
        if (!directory.mkdirs() && !directory.isDirectory) return@call Either.Left(EditCommitFailure.PROVIDER_FAILED)
        val target = File(directory, "staged")
        Files.move(staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
        Either.Right(target.path)
    }

    override suspend fun digest(path: String) = call {
        val file = File(path)
        if (!file.isFile) return@call Either.Left(EditCommitFailure.VERIFY_FAILED)
        Either.Right(FileInputStream(file).use { digestOf(it) })
    }

    override suspend fun operations(): Set<String> = withContext(io) { root.list()?.toSet() ?: emptySet() }

    override suspend fun discard(id: String) {
        withContext(io) {
            File(root, id).takeIf { it.parentFile == root }?.deleteRecursively()
        }
    }

    override suspend fun createCopy(row: EditCommitEntity) = call {
        val folder = row.target
        gates.withVolume(folder.volumeName) {
            val volumes = exact.volumes()
            if (folder.volumeName !in volumes) return@withVolume Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE)
            if (!placement.writable(folder, setOf(row.outputMediaKind), volumes)) return@withVolume Either.Left(EditCommitFailure.FOLDER_LOCKED)
            val uri = placement.allocate(folder.volumeName, row.outputMediaKind, row.stagingPrefix() + row.extension, row.mimeType,
                row.sourceDateTaken.takeIf { row.policy == EditMetadataPolicy.KEEP })
                ?: return@withVolume Either.Left(EditCommitFailure.PROVIDER_FAILED)
            placement.place(uri, folder, row.stagingPrefix())
            Either.Right(EditOutput(uri.toString(), ContentUris.parseId(uri)))
        }
    }

    override suspend fun findCopy(row: EditCommitEntity) = call {
        when (val found = placement.find(row.target, row.outputMediaKind, row.stagingPrefix())) {
            null -> Either.Left(EditCommitFailure.PROVIDER_FAILED)
            is Either.Left -> Either.Left(EditCommitFailure.VERIFY_FAILED)
            is Either.Right -> Either.Right(found.value?.let { EditOutput(it.toString(), ContentUris.parseId(it)) })
        }
    }

    override suspend fun writeCopy(row: EditCommitEntity) = call {
        val uri = Uri.parse(row.outputUri ?: return@call Either.Left(EditCommitFailure.VERIFY_FAILED))
        if (!owned(uri, row, pending = true)) return@call Either.Left(EditCommitFailure.VERIFY_FAILED)
        val written = write(uri, row.stagedPath) ?: return@call Either.Left(EditCommitFailure.PROVIDER_FAILED)
        if (written != row.staged) return@call Either.Left(EditCommitFailure.VERIFY_FAILED)
        if (providerBytes(uri) != row.staged) return@call Either.Left(EditCommitFailure.VERIFY_FAILED)
        Either.Right(Unit)
    }

    override suspend fun publishCopy(row: EditCommitEntity) = call {
        val uri = Uri.parse(row.outputUri ?: return@call Either.Left(EditCommitFailure.VERIFY_FAILED))
        val key = outputKey(row)
        val folder = row.target
        val version = exact.fence(folder.volumeName)?.opaqueVersion ?: return@call Either.Left(EditCommitFailure.PROVIDER_FAILED)
        val published = gates.withVolume(folder.volumeName) {
            val before = exact.stable(key, version).getOrNull() ?: return@withVolume Either.Left(EditCommitFailure.VERIFY_FAILED)
            if (before.isPending) {
                if (!owned(uri, row, pending = true)) return@withVolume Either.Left(EditCommitFailure.VERIFY_FAILED)
                val favorite = when (val read = convertedFavorite(row)) {
                    is Either.Left -> return@withVolume read
                    is Either.Right -> read.value
                }
                carryHidden(row, before.dateAdded)
                resolver.update(uri, ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, uniqueTransferName(resolver, folder, row.copyName(), row.outputId,
                        placement.directory(folder)))
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                    if (row.policy == EditMetadataPolicy.KEEP) row.sourceDateTaken?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
                    if (favorite) put(MediaStore.MediaColumns.IS_FAVORITE, 1)
                }, null, null)
            }
            val after = exact.stable(key, version).getOrNull() ?: return@withVolume Either.Left(EditCommitFailure.VERIFY_FAILED)
            if (!publishedAsExpected(after, row)) return@withVolume Either.Left(EditCommitFailure.VERIFY_FAILED)
            if (after.dateAdded != before.dateAdded) carryHidden(row, after.dateAdded)
            carryPins(row, after)
            carryCopyDate(row, uri)
            Either.Right(key)
        }
        if (published is Either.Right) exact.projectEventually(key, version) { it != null && publishedAsExpected(it, row) }
        published
    }

    override suspend fun publishedCopy(row: EditCommitEntity) = call {
        val uri = Uri.parse(row.outputUri ?: return@call Either.Right(null))
        val key = outputKey(row)
        val volume = row.target.volumeName
        val version = exact.fence(volume)?.opaqueVersion ?: return@call Either.Left(EditCommitFailure.PROVIDER_FAILED)
        val stable = exact.stable(key, version)
        if (stable is Either.Left) return@call Either.Left(stable.value.edit())
        val before = (stable as Either.Right).value ?: return@call Either.Right(null)
        if (!publishedAsExpected(before, row) || providerBytes(uri) != row.staged) return@call Either.Right(null)
        gates.withVolume(volume) {
            carryHidden(row, before.dateAdded)
            carryPins(row, before)
            carryCopyDate(row, uri)
        }
        exact.projectEventually(key, version) { it != null && publishedAsExpected(it, row) }
        Either.Right(key)
    }

    override suspend fun discardCopy(row: EditCommitEntity) = call {
        val uri = Uri.parse(row.outputUri ?: return@call Either.Right(Unit))
        val volume = row.target.volumeName
        gates.withVolume(volume) {
            val current = exact.stable(outputKey(row), exact.fence(volume)?.opaqueVersion ?: "")
            if (current is Either.Left) return@withVolume Either.Left(EditCommitFailure.PROVIDER_FAILED)
            val media = (current as Either.Right).value ?: return@withVolume Either.Right(Unit)
            val verified = when {
                media.isPending -> owned(uri, row, pending = true)
                publishedAsExpected(media, row) -> owned(uri, row, pending = false) && providerBytes(uri) == row.staged
                else -> false
            }
            if (!verified) return@withVolume Either.Left(EditCommitFailure.VERIFY_FAILED)
            carryPins(row, media, back = true)
            resolver.delete(uri, Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            })
            val gone = exact.stable(outputKey(row), exact.fence(volume)?.opaqueVersion ?: "")
            if (gone is Either.Right && gone.value == null) Either.Right(Unit) else Either.Left(EditCommitFailure.PROVIDER_FAILED)
        }
    }

    override suspend fun backup(row: EditCommitEntity) = call {
        val target = File(File(root, row.operationId).also { it.mkdirs() }, "backup")
        val hash = MessageDigest.getInstance("SHA-256")
        var count = 0L
        resolver.readOriginal(row.key.shareUri()) { input ->
            FileOutputStream(target).use { output ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    hash.update(buffer, 0, read)
                    count += read
                }
                output.flush()
                output.fd.sync()
            }
        }
        val written = EditDigest(count, hash.digest().hex())
        if (count != row.originalSize) return@call Either.Left(EditCommitFailure.SOURCE_CHANGED)
        if (FileInputStream(target).use { digestOf(it) } != written) return@call Either.Left(EditCommitFailure.VERIFY_FAILED)
        Either.Right(target.path to written)
    }

    override suspend fun peek(key: MediaKey, version: String) = call {
        val current = exact.stable(key, version)
        if (current is Either.Left) return@call Either.Left(current.value.edit())
        Either.Right((current as Either.Right).value?.let { EditRow(it.generationModified, it.size) })
    }

    override suspend fun prepareWrite(row: EditCommitEntity, guard: EditGuard?) = call {
        gates.withVolume(row.key.volumeName) {
            val current = exact.stable(row.key, row.originalVersion)
            if (current is Either.Left) return@withVolume Either.Left(current.value.edit())
            val before = (current as Either.Right).value ?: return@withVolume Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE)
            if (before.isPending || before.isTrashed) return@withVolume Either.Left(EditCommitFailure.SOURCE_CHANGED)
            if (guard != null && (before.generationModified != guard.generation || guard.size != null && before.size != guard.size)) {
                return@withVolume Either.Left(EditCommitFailure.SOURCE_CHANGED)
            }
            Either.Right(before.generationModified)
        }
    }

    override suspend fun write(row: EditCommitEntity, path: String, since: Long): Either<EditWriteFailure, EditDigest> = withContext(io) {
        var opened = false
        try {
            val current = exact.stable(row.key, row.originalVersion).getOrNull()
            if (current == null || current.generationModified != since || current.isPending || current.isTrashed) {
                return@withContext Either.Left(EditWriteFailure(EditCommitFailure.SOURCE_CHANGED, false))
            }
            val descriptor = try { resolver.openFileDescriptor(row.key.shareUri(), "wt") } catch (_: SecurityException) {
                return@withContext Either.Left(EditWriteFailure(EditCommitFailure.WRITE_DENIED, false))
            } ?: return@withContext Either.Left(EditWriteFailure(EditCommitFailure.PROVIDER_FAILED, false))
            opened = true
            Either.Right(descriptor.use { copyInto(FileOutputStream(it.fileDescriptor), path) })
        } catch (_: SecurityException) { Either.Left(EditWriteFailure(EditCommitFailure.WRITE_DENIED, opened)) }
        catch (_: IOException) { Either.Left(EditWriteFailure(EditCommitFailure.PROVIDER_FAILED, opened)) }
        catch (_: IllegalArgumentException) { Either.Left(EditWriteFailure(EditCommitFailure.PROVIDER_FAILED, opened)) }
        catch (_: IllegalStateException) { Either.Left(EditWriteFailure(EditCommitFailure.PROVIDER_FAILED, opened)) }
        catch (_: SQLiteException) { Either.Left(EditWriteFailure(EditCommitFailure.PROVIDER_FAILED, opened)) }
    }

    override suspend fun generation(row: EditCommitEntity, after: Long?) = call {
        val current = scanned(row, after)
        if (current is Either.Left) return@call current
        val value = (current as Either.Right).value
        if (value == null && !fullAccess(row)) Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE) else Either.Right(value?.generationModified)
    }

    override suspend fun providerState(row: EditCommitEntity, after: Long?) = call {
        val current = scanned(row, after)
        if (current is Either.Left) return@call current
        val value = (current as Either.Right).value
            ?: return@call if (fullAccess(row)) Either.Right(null) else Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE)
        Either.Right(EditProviderState(providerBytes(row.key.shareUri()), value.generationModified))
    }

    private suspend fun scanned(row: EditCommitEntity, after: Long?): Either<EditCommitFailure, StagedMedia?> {
        var attempt = 0
        while (true) {
            val current = exact.stable(row.key, row.originalVersion)
            if (current is Either.Left) return Either.Left(current.value.edit())
            val value = (current as Either.Right).value
            if (after == null || value == null || value.generationModified > after || ++attempt >= SCAN_ATTEMPTS) return Either.Right(value)
            delay(VERIFY_POLL_MILLIS)
        }
    }

    override suspend fun verify(row: EditCommitEntity, expected: EditDigest, after: Long?) = call {
        val uri = row.key.shareUri()
        repeat(VERIFY_ATTEMPTS) { attempt ->
            val read = exact.stable(row.key, row.originalVersion)
            if (read is Either.Left && read.value == ExactFailure.CHANGED) return@call Either.Left(EditCommitFailure.SOURCE_CHANGED)
            val before = if (read is Either.Right) read.value ?: return@call Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE) else null
            if (before != null && (before.isPending || before.isTrashed)) return@call Either.Left(EditCommitFailure.VERIFY_FAILED)
            val scanned = after == null || before != null && before.generationModified > after || attempt >= SCAN_ATTEMPTS
            if (before != null && scanned && before.size == expected.bytes) {
                carryCaptureDate(row, uri, before)
                if (providerBytes(uri) != expected) return@call Either.Left(EditCommitFailure.VERIFY_FAILED)
                if (stableSource(row) == before) {
                    exact.projectEventually(row.key, row.originalVersion) {
                        it != null && !it.isPending && !it.isTrashed && it.size == expected.bytes
                    }
                    return@call Either.Right(Unit)
                }
            }
            delay(VERIFY_POLL_MILLIS)
        }
        Either.Left(EditCommitFailure.PROVIDER_FAILED)
    }

    override suspend fun writeConsent(key: MediaKey): Either<EditCommitFailure, IntentSender> = withContext(io) {
        try {
            Either.Right(MediaStore.createWriteRequest(resolver, listOf(key.shareUri())).intentSender)
        } catch (_: SecurityException) {
            Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE)
        } catch (_: IllegalArgumentException) {
            Either.Left(EditCommitFailure.SOURCE_CHANGED)
        }
    }

    private suspend fun stableSource(row: EditCommitEntity) = exact.stable(row.key, row.originalVersion).getOrNull()

    private suspend fun carryCaptureDate(row: EditCommitEntity, uri: Uri, current: StagedMedia) {
        if (row.kind != MediaKind.IMAGE.name) return
        if (row.policy == EditMetadataPolicy.REMOVE) {
            dates { delete(row.key.volumeName, MediaKind.IMAGE, listOf(row.key.mediaStoreId)) }
            return
        }
        val cached = dates { find(row.key.volumeName, MediaKind.IMAGE, row.key.mediaStoreId) } ?: return
        val modified = modifiedSeconds(uri) ?: return
        if (!cached.matches(modified, current.size)) dates { upsert(listOf(cached.copy(dateModifiedSeconds = modified, size = current.size))) }
    }

    private suspend fun carryCopyDate(row: EditCommitEntity, output: Uri) {
        if (row.outputMediaKind != MediaKind.IMAGE) return
        val volume = row.target.volumeName
        if (row.policy == EditMetadataPolicy.REMOVE) {
            dates { delete(volume, MediaKind.IMAGE, listOf(ContentUris.parseId(output))) }
            return
        }
        if (row.frame) {
            val id = ContentUris.parseId(output)
            val modified = modifiedSeconds(output) ?: return
            val read = AndroidCaptureDateSource(context).probe(volume, id) as? CaptureProbe.Read ?: return
            dates { upsert(listOf(CaptureDateEntity(volume, MediaKind.IMAGE, id, modified, row.stagedBytes, read.date?.localMillis,
                read.date?.weak == true, read.date?.offsetSeconds))) }
            return
        }
        val original = row.sourceKey ?: return
        val source = dates { find(original.volumeName, MediaKind.IMAGE, original.mediaStoreId) } ?: return
        if (!source.matches(modifiedSeconds(original.shareUri()) ?: return, row.originalSize)) return
        val modified = modifiedSeconds(output) ?: return
        dates { upsert(listOf(source.copy(volumeName = volume, mediaStoreId = ContentUris.parseId(output),
            dateModifiedSeconds = modified, size = row.stagedBytes))) }
    }

    private suspend fun convertedFavorite(row: EditCommitEntity): Either<EditCommitFailure, Boolean> {
        if (row.mode != EditCommitMode.CONVERT.name) return Either.Right(false)
        return exact.stable(row.key, row.originalVersion)
            .fold({ Either.Left(EditCommitFailure.PROVIDER_FAILED) }, { Either.Right(it?.isFavorite == true) })
    }

    private suspend fun carryHidden(row: EditCommitEntity, dateAdded: Long) {
        if (row.mode == EditCommitMode.SAVE_COPY.name) return
        val hidden = database.hiddenDao()
        if (hidden.hiddenIds(row.key.volumeName, row.mediaKind, listOf(row.key.mediaStoreId)).isEmpty()) return
        hidden.upsert(HiddenItemEntity(row.target.volumeName, row.outputMediaKind, row.outputId!!, dateAdded, System.currentTimeMillis()))
    }

    private suspend fun carryPins(row: EditCommitEntity, output: StagedMedia, back: Boolean = false) {
        if (row.mode != EditCommitMode.CONVERT.name) return
        try {
            val read = exact.stable(row.key, row.originalVersion)
            if (read is Either.Left) {
                diagnostics.recordStorageFailure()
                return
            }
            val source = (read as Either.Right).value ?: return
            if (source.generationModified != row.sourceGeneration || source.relativePath != row.target.relativePath) return
            val original = PinMediaIdentity(row.key, source.dateAdded, checkNotNull(source.relativePath))
            val converted = PinMediaIdentity(outputKey(row), output.dateAdded, row.target.relativePath)
            if (back) RoomPins(database).carryConvertPins(converted, original) else RoomPins(database).carryConvertPins(original, converted)
        } catch (_: SecurityException) {
            diagnostics.recordStorageFailure()
        } catch (_: IllegalArgumentException) {
            diagnostics.recordStorageFailure()
        } catch (_: SQLiteException) {
            diagnostics.recordStorageFailure()
        }
    }

    private suspend fun <T> dates(block: suspend CaptureDateDao.() -> T): T? = try {
        database.captureDateDao().block()
    } catch (_: SecurityException) { null } catch (_: IllegalArgumentException) { null } catch (_: SQLiteException) { null }

    private fun publishedAsExpected(row: StagedMedia, entity: EditCommitEntity) = !row.isPending && !row.isTrashed &&
        row.relativePath == entity.target.relativePath && row.size == entity.stagedBytes

    private fun owned(uri: Uri, row: EditCommitEntity, pending: Boolean): Boolean = resolver.query(uri,
        arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.DISPLAY_NAME),
        Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        }, null)?.use {
        it.moveToFirst() && it.getString(0) == context.packageName &&
            (!pending || it.getInt(1) == 1 && it.getString(2).startsWith(row.stagingPrefix()))
    } == true

    private suspend fun write(uri: Uri, path: String): EditDigest? =
        resolver.openFileDescriptor(uri, "wt")?.use { copyInto(FileOutputStream(it.fileDescriptor), path) }

    private suspend fun copyInto(target: FileOutputStream, path: String): EditDigest = target.use { output ->
        val hash = MessageDigest.getInstance("SHA-256")
        var count = 0L
        FileInputStream(path).use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                currentCoroutineContext().ensureActive()
                onChunk?.invoke()
                val read = input.read(buffer)
                if (read < 0) break
                output.write(buffer, 0, read)
                hash.update(buffer, 0, read)
                count += read
            }
        }
        output.flush()
        output.fd.sync()
        EditDigest(count, hash.digest().hex())
    }

    private suspend fun providerBytes(uri: Uri): EditDigest = resolver.readOriginal(uri) { digestOf(it) }
    private suspend fun digestOf(input: InputStream): EditDigest = digestStream(input).let { (bytes, hash) -> EditDigest(bytes, hash) }

    private fun modifiedSeconds(uri: Uri): Long? = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_MODIFIED), null, null, null)
        ?.use { if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else null }

    private fun volumeRoot(volume: String): File? = context.getSystemService(StorageManager::class.java).storageVolumes
        .firstOrNull { it.mediaStoreVolumeName == volume }?.directory

    private fun fullAccess(row: EditCommitEntity) = permissions.currentScope().let {
        (if (row.kind == MediaKind.IMAGE.name) it.images else it.videos) == MediaGrant.FULL
    }
    private val EditCommitEntity.mediaKind get() = MediaKind.valueOf(kind)
    private fun outputKey(row: EditCommitEntity) = MediaKey.create(row.target.volumeName, row.outputMediaKind, row.outputId!!).getOrNull()!!
    private fun ExactFailure.edit() = if (this == ExactFailure.CHANGED) EditCommitFailure.SOURCE_CHANGED else EditCommitFailure.PROVIDER_FAILED

    private suspend inline fun <T> call(denied: EditCommitFailure = EditCommitFailure.SOURCE_UNAVAILABLE,
        crossinline block: suspend () -> Either<EditCommitFailure, T>): Either<EditCommitFailure, T> =
        withContext(io) {
            try { block() }
            catch (_: SecurityException) { Either.Left(denied) }
            catch (_: UnsupportedOperationException) { Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE) }
            catch (_: IOException) { Either.Left(EditCommitFailure.PROVIDER_FAILED) }
            catch (_: IllegalArgumentException) { Either.Left(EditCommitFailure.PROVIDER_FAILED) }
            catch (_: IllegalStateException) { Either.Left(EditCommitFailure.PROVIDER_FAILED) }
            catch (_: SQLiteException) { Either.Left(EditCommitFailure.PROVIDER_FAILED) }
        }

    private companion object {
        const val BUFFER = 256 * 1024
        const val SCAN_ATTEMPTS = 50
        const val VERIFY_ATTEMPTS = 80
        const val VERIFY_POLL_MILLIS = 100L
    }
}
