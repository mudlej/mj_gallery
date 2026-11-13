package com.mudlej.mjgallery.library

import android.content.Context
import android.database.Cursor
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.os.storage.StorageManager
import android.provider.MediaStore
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaStoreDetails
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext

enum class MediaDetailsFailure { NOT_FOUND, PERMISSION_DENIED, UNAVAILABLE }

interface MediaDetailsGateway {
    suspend fun details(key: MediaKey): Either<MediaDetailsFailure, MediaStoreDetails>
}

class AndroidMediaDetailsGateway @Inject constructor(
    @ApplicationContext private val context: Context,
    @LibraryIo private val io: CoroutineDispatcher,
) : MediaDetailsGateway {
    override suspend fun details(key: MediaKey): Either<MediaDetailsFailure, MediaStoreDetails> = withContext(io) {
        val uri = key.shareUri()
        val signal = CancellationSignal()
        val registration = currentCoroutineContext().job.invokeOnCompletion { signal.cancel() }
        try {
            val args = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
            }
            val row = context.contentResolver.query(uri, DETAILS_PROJECTION, args, signal)?.use { cursor ->
                if (!cursor.moveToFirst()) null else MediaStoreDetails(
                    relativePath = cursor.string(MediaStore.MediaColumns.RELATIVE_PATH),
                    dateTakenMillis = cursor.long(MediaStore.MediaColumns.DATE_TAKEN)?.takeIf { it > 0L },
                    dateModifiedSeconds = cursor.long(MediaStore.MediaColumns.DATE_MODIFIED)?.takeIf { it > 0L },
                    orientationDegrees = cursor.long(MediaStore.MediaColumns.ORIENTATION)?.toInt(),
                )
            } ?: return@withContext MediaDetailsFailure.NOT_FOUND.left()
            row.copy(volume = if (key.volumeName == MediaStore.VOLUME_EXTERNAL_PRIMARY) null else volumeDescription(uri)).right()
        } catch (_: OperationCanceledException) {
            currentCoroutineContext().ensureActive()
            MediaDetailsFailure.UNAVAILABLE.left()
        } catch (_: SecurityException) {
            MediaDetailsFailure.PERMISSION_DENIED.left()
        } catch (_: IllegalArgumentException) {
            MediaDetailsFailure.UNAVAILABLE.left()
        } catch (_: android.database.sqlite.SQLiteException) {
            MediaDetailsFailure.UNAVAILABLE.left()
        } finally {
            registration.dispose()
        }
    }

    private fun volumeDescription(uri: android.net.Uri): String? = try {
        context.getSystemService(StorageManager::class.java)?.getStorageVolume(uri)?.getDescription(context)
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: IllegalStateException) {
        null
    }

    private fun Cursor.string(column: String): String? =
        getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getString)

    private fun Cursor.long(column: String): Long? =
        getColumnIndex(column).takeIf { it >= 0 && !isNull(it) }?.let(::getLong)

    private companion object {
        val DETAILS_PROJECTION = arrayOf(
            MediaStore.MediaColumns.RELATIVE_PATH,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.ORIENTATION,
        )
    }
}
