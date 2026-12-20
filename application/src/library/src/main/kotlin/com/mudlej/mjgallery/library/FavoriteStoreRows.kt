package com.mudlej.mjgallery.library

import android.content.ContentResolver
import android.provider.MediaStore
import androidx.room.withTransaction
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.LibraryDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal fun interface FavoriteStore {
    fun stored(keys: Collection<MediaKey>, favorite: Boolean): List<StoredFavorite>
}

internal fun mediaStoreFavorites(resolver: ContentResolver) = FavoriteStore { keys, favorite -> storedFavorites(resolver, keys, favorite) }

internal suspend fun LibraryDatabase.applyFavorites(store: FavoriteStore, keys: Collection<MediaKey>, favorite: Boolean) {
    val stored = try {
        withContext(Dispatchers.IO) { store.stored(keys, favorite) }
    } catch (_: SecurityException) {
        return
    } catch (_: IllegalArgumentException) {
        return
    }
    if (stored.isEmpty()) return
    withTransaction {
        stored.groupBy({ it.volumeName to it.kind }, { it.mediaStoreId }).forEach { (group, ids) ->
            ids.chunked(ID_CHUNK).forEach { favoritesDao().setFavorite(group.first, group.second, it, favorite) }
        }
        stored.forEach { favoritesDao().storeFavorite(it.volumeName, it.kind, it.mediaStoreId, favorite, it.generation, it.size) }
    }
}

internal data class StoredFavorite(val volumeName: String, val kind: MediaKind, val mediaStoreId: Long, val generation: Long, val size: Long)

private fun storedFavorites(resolver: ContentResolver, keys: Collection<MediaKey>, favorite: Boolean): List<StoredFavorite> {
    val rows = ArrayList<StoredFavorite>()
    keys.forEachIdChunk { volume, kind, ids ->
        val uri = if (kind == MediaKind.IMAGE) MediaStore.Images.Media.getContentUri(volume) else MediaStore.Video.Media.getContentUri(volume)
        resolver.query(uri, STORED_COLUMNS, "${MediaStore.MediaColumns._ID} IN (${ids.joinToString(",")})", null, null)?.use {
            while (it.moveToNext()) {
                if ((it.getInt(3) != 0) == favorite) rows += StoredFavorite(volume, kind, it.getLong(0), it.getLong(1), it.getLong(2))
            }
        }
    }
    return rows
}

private val STORED_COLUMNS = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.GENERATION_MODIFIED,
    MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.IS_FAVORITE)
