package com.mudlej.mjgallery.library

import android.content.ContentResolver
import android.os.Bundle
import android.provider.MediaStore
import com.mudlej.mjgallery.domain.media.FolderId
import java.io.File
import java.io.IOException

internal fun uniqueTransferName(resolver: ContentResolver, folder: FolderId, original: String,
    excludeId: Long?, directory: File): String {
    val args = Bundle().apply {
        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
        putString(ContentResolver.QUERY_ARG_SQL_SELECTION,
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? ESCAPE '\\' COLLATE NOCASE AND ${MediaStore.MediaColumns._ID} != ?")
        putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS,
            arrayOf(folder.relativePath, transferNamePrefix(original), (excludeId ?: -1).toString()))
    }
    val taken = resolver.query(MediaStore.Files.getContentUri(folder.volumeName),
        arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), args, null)?.use { cursor ->
        buildSet<String> { while (cursor.moveToNext()) add(cursor.getString(0)) }
    } ?: throw IOException("Destination query unavailable")
    return availableTransferName(original, taken) { File(directory, it).exists() }
}
