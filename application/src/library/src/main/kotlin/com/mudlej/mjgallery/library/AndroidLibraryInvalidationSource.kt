package com.mudlej.mjgallery.library

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.MediaStore
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class AndroidLibraryInvalidationSource @Inject constructor(
    @ApplicationContext private val context: Context,
) : LibraryInvalidationSource {
    private val lock = Any()
    private val resolver get() = context.contentResolver
    private val handler = Handler(Looper.getMainLooper())
    private val observers = LinkedHashMap<Registration, ContentObserver>()
    private var listener: ((LibraryInvalidation) -> Unit)? = null
    private var storageCallbackRegistered = false

    private val storageCallback = object : StorageManager.StorageVolumeCallback() {
        override fun onStateChanged(volume: StorageVolume) {
            listener?.invoke(LibraryInvalidation.VolumesChanged)
        }
    }

    override fun start(listener: (LibraryInvalidation) -> Unit) {
        synchronized(lock) {
            check(this.listener == null) { "Library invalidation source already started" }
            this.listener = listener
            if (!storageCallbackRegistered) {
                context.getSystemService(StorageManager::class.java)
                    .registerStorageVolumeCallback(context.mainExecutor, storageCallback)
                storageCallbackRegistered = true
            }
        }
    }

    override fun updateRegistrations(scope: MediaAccessScope, volumes: Set<String>) {
        val desired = buildSet {
            for (volume in volumes) {
                if (scope.images != MediaGrant.DENIED) add(Registration(volume, MediaKind.IMAGE))
                if (scope.videos != MediaGrant.DENIED) add(Registration(volume, MediaKind.VIDEO))
            }
        }
        synchronized(lock) {
            check(listener != null) { "Library invalidation source must be started first" }
            val removed = observers.keys - desired
            removed.forEach { registration ->
                observers.remove(registration)?.let(resolver::unregisterContentObserver)
            }
            (desired - observers.keys).sortedWith(
                compareBy<Registration>({ it.volumeName }, { it.kind.name }),
            ).forEach { registration ->
                val observer = object : ContentObserver(handler) {
                    override fun onChange(selfChange: Boolean, uri: Uri?) {
                        dispatch(registration, uri)
                    }

                    override fun onChange(selfChange: Boolean, uri: Uri?, flags: Int) {
                        dispatch(registration, uri)
                    }
                }
                resolver.registerContentObserver(
                    collectionUri(registration.volumeName, registration.kind),
                    true,
                    observer,
                )
                observers[registration] = observer
            }
        }
    }

    private fun dispatch(registration: Registration, uri: Uri?) {
        val invalidation = uri?.toExactKey(registration)?.let(LibraryInvalidation::Exact)
            ?: LibraryInvalidation.Collection(registration.volumeName, registration.kind)
        listener?.invoke(invalidation)
    }

    private fun Uri.toExactKey(registration: Registration): MediaKey? {
        if (scheme != "content" || authority != MediaStore.AUTHORITY) return null
        val segments = pathSegments
        if (segments.size != 4 || segments[0] != registration.volumeName || segments[2] != "media") {
            return null
        }
        val uriKind = when (segments[1]) {
            "images" -> MediaKind.IMAGE
            "video" -> MediaKind.VIDEO
            else -> return null
        }
        if (uriKind != registration.kind) return null
        val id = segments[3].toLongOrNull() ?: return null
        return MediaKey.create(registration.volumeName, uriKind, id).getOrNull()
    }

    private fun collectionUri(volumeName: String, kind: MediaKind): Uri = when (kind) {
        MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(volumeName)
        MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(volumeName)
    }

    private data class Registration(val volumeName: String, val kind: MediaKind)
}
