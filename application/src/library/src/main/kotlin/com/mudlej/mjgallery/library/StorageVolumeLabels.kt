package com.mudlej.mjgallery.library

import android.content.Context
import android.os.storage.StorageManager
import android.provider.MediaStore
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

interface StorageVolumeLabels {
    suspend fun describe(volumeName: String): String?
}

class AndroidStorageVolumeLabels @Inject constructor(
    @ApplicationContext private val context: Context,
    @LibraryIo private val io: CoroutineDispatcher,
) : StorageVolumeLabels {
    override suspend fun describe(volumeName: String): String? = if (volumeName == MediaStore.VOLUME_EXTERNAL_PRIMARY) null else withContext(io) {
        try {
            context.getSystemService(StorageManager::class.java)?.storageVolumes
                ?.firstOrNull { it.mediaStoreVolumeName == volumeName }
                ?.getDescription(context)
        } catch (_: IllegalStateException) {
            null
        } catch (_: SecurityException) {
            null
        }
    }
}
