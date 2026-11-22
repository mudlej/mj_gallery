package com.mudlej.mjgallery.library

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaKind
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files

internal data object PendingMismatch

internal class PendingPlacement(private val context: Context) {
    private val resolver: ContentResolver get() = context.contentResolver

    fun allocate(volume: String, kind: MediaKind, name: String, mimeType: String, dateTaken: Long?): Uri? =
        resolver.insert(collection(volume, kind), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, PENDING_STAGING_PATH)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
            dateTaken?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
        })

    fun find(folder: FolderId, kind: MediaKind, prefix: String): Either<PendingMismatch, Uri?>? {
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("$prefix%", context.packageName))
        }
        val collection = collection(folder.volumeName, kind)
        return resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.IS_PENDING,
            MediaStore.MediaColumns.RELATIVE_PATH), args, null)?.use {
            if (!it.moveToFirst()) return Either.Right(null)
            val id = it.getLong(0)
            if (it.getInt(1) != 1 || it.getString(2) !in setOf(folder.relativePath, PENDING_STAGING_PATH) || it.moveToNext()) {
                return Either.Left(PendingMismatch)
            }
            Either.Right(ContentUris.withAppendedId(collection, id))
        }
    }

    fun place(uri: Uri, folder: FolderId, prefix: String) {
        if (!ownedPending(uri, prefix)) throw IOException("Staging identity changed")
        val path = resolver.query(uri, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: throw IOException("Staging path unavailable")
        if (path == folder.relativePath) return
        if (path != PENDING_STAGING_PATH) throw IOException("Unexpected staging path")
        (resolver.openFileDescriptor(uri, "wa") ?: throw IOException("Staging unavailable")).close()
        relocate(uri, folder, originalName = null)
        if (!ownedPending(uri, prefix)) throw IOException("Staging publication changed")
    }

    fun relocate(uri: Uri, folder: FolderId, originalName: String?) {
        check(MediaStore.getVolumeName(uri) == folder.volumeName)
        val source = resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) File(it.getString(0)).canonicalFile else null
        } ?: throw IOException("Source path unavailable")
        val root = volumeRoot(folder.volumeName)?.canonicalFile ?: throw IOException("Storage unavailable")
        val destination = File(root, folder.relativePath).canonicalFile
        if (!source.toPath().startsWith(root.toPath()) || !destination.toPath().startsWith(root.toPath()) || destination == root) {
            throw IOException("Path outside selected storage")
        }
        Files.createDirectories(destination.toPath())
        repeat(100) {
            val name = originalName?.let { uniqueTransferName(resolver, folder, it, ContentUris.parseId(uri), destination) } ?: source.name
            try {
                val target = File(destination, name).canonicalFile
                if (target.parentFile != destination) throw IOException("Filename outside destination")
                Files.move(source.toPath(), target.toPath())
                return
            } catch (failure: FileAlreadyExistsException) {
                if (originalName == null) throw failure
            }
        }
        throw IOException("No unused destination")
    }

    fun ownedPending(uri: Uri, prefix: String): Boolean = resolver.query(uri,
        arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.IS_PENDING, MediaStore.MediaColumns.DISPLAY_NAME),
        Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE) }, null)?.use {
        it.moveToFirst() && it.getString(0) == context.packageName && it.getInt(1) == 1 && it.getString(2).startsWith(prefix)
    } == true

    fun writable(folder: FolderId, kinds: Set<MediaKind>, attached: Set<String>): Boolean =
        validTransferDestination(folder, kinds) && folder.volumeName in attached &&
            context.getSystemService(StorageManager::class.java).storageVolumes.any {
                it.mediaStoreVolumeName == folder.volumeName && it.state == Environment.MEDIA_MOUNTED
            }

    fun directory(folder: FolderId): File =
        File(volumeRoot(folder.volumeName) ?: throw IOException("Storage unavailable"), folder.relativePath)

    private fun volumeRoot(volume: String): File? = context.getSystemService(StorageManager::class.java).storageVolumes
        .firstOrNull { it.mediaStoreVolumeName == volume }?.directory

    companion object {
        const val PENDING_STAGING_PATH = "Pictures/"

        fun collection(volume: String, kind: MediaKind): Uri = if (kind == MediaKind.IMAGE)
            MediaStore.Images.Media.getContentUri(volume) else MediaStore.Video.Media.getContentUri(volume)
    }
}
