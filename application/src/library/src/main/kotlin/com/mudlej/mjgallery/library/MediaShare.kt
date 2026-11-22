package com.mudlej.mjgallery.library

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Parcel
import android.provider.MediaStore
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaReadAuthority
import com.mudlej.mjgallery.domain.media.MediaReadIdentity
import com.mudlej.mjgallery.domain.media.MediaTile
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

enum class MediaShareFailure { UNAVAILABLE, CHANGED, UNREADABLE, METADATA_NOT_REMOVED }
data class MediaShareRejected(val item: MediaTile, val reason: MediaShareFailure)
data class MediaShareValidation(val readable: List<MediaTile>, val rejected: List<MediaShareRejected>)

interface MediaShareValidator {
    suspend fun validate(items: List<MediaTile>): MediaShareValidation
}

class AndroidMediaShareValidator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val authority: MediaReadAuthority,
    @LibraryIo private val io: CoroutineDispatcher,
) : MediaShareValidator {
    override suspend fun validate(items: List<MediaTile>): MediaShareValidation = withContext(io) {
        val readable = mutableListOf<MediaTile>()
        val rejected = mutableListOf<MediaShareRejected>()
        for (item in items.distinctBy { it.key }) {
            currentCoroutineContext().ensureActive()
            if (item.readContext != com.mudlej.mjgallery.domain.media.MediaReadContext.ACTIVE) {
                rejected += MediaShareRejected(item, MediaShareFailure.UNAVAILABLE)
                continue
            }
            val source = MediaReadIdentity(item.key, item.generationModified, item.size)
            val permit = authority.authorize(source)
            if (permit is Either.Left) {
                rejected += MediaShareRejected(item, if (permit.value == com.mudlej.mjgallery.domain.media.MediaReadFailure.CHANGED)
                    MediaShareFailure.CHANGED else MediaShareFailure.UNAVAILABLE)
                continue
            }
            val opened = try {
                context.contentResolver.openInputStream(item.key.shareUri())?.use { it.read() >= 0 } == true
            } catch (_: SecurityException) {
                false
            } catch (_: IOException) {
                false
            }
            if (!opened) rejected += MediaShareRejected(item, MediaShareFailure.UNREADABLE)
            else if (authority.authorize(source).getOrNull() != permit.getOrNull()) {
                rejected += MediaShareRejected(item, MediaShareFailure.CHANGED)
            } else readable += item
        }
        MediaShareValidation(readable, rejected)
    }
}

internal fun MediaKey.shareUri(): Uri = ContentUris.withAppendedId(when (kind) {
    MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(volumeName)
    MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(volumeName)
}, mediaStoreId)

fun mediaShareMimeType(items: List<MediaTile>): String = familyMimeType(items.map {
    (if (it.key.kind == MediaKind.IMAGE) "image" else "video") to it.mimeType
})

private fun familyMimeType(items: List<Pair<String, String>>): String {
    require(items.isNotEmpty())
    val types = items.map { (family, mimeType) ->
        mimeType.takeIf { it.startsWith("$family/") && it.matches(Regex("[a-zA-Z0-9.+-]+/[a-zA-Z0-9.+*-]+")) } ?: "$family/*"
    }.distinct()
    return when {
        types.size == 1 -> types.single()
        items.all { it.first == "image" } -> "image/*"
        items.all { it.first == "video" } -> "video/*"
        else -> "*/*"
    }
}

data class MediaSharePayload(val uris: List<Uri>, val mimeTypes: List<String>) {
    init { require(uris.isNotEmpty() && uris.size == mimeTypes.size) }

    companion object {
        fun original(items: List<MediaTile>) = MediaSharePayload(items.map { it.key.shareUri() }, items.map { it.mimeType })

        fun mixed(items: List<MediaTile>, copies: Map<MediaKey, Pair<Uri, String>>, originals: Set<MediaKey>): MediaSharePayload {
            val entries = items.map { item ->
                copies[item.key] ?: (item.key.shareUri() to item.mimeType).takeIf { item.key in originals }
                    ?: throw IllegalArgumentException("No share source for ${item.key}")
            }
            return MediaSharePayload(entries.map { it.first }, entries.map { it.second })
        }
    }
}

internal fun mediaShareIntent(payload: MediaSharePayload): Intent {
    val uris = ArrayList(payload.uris)
    return Intent(if (uris.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE).apply {
        type = familyMimeType(payload.mimeTypes.map { it.substringBefore('/') to it })
        if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris.single()) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        clipData = ClipData("Media", arrayOf(type), ClipData.Item(uris.first())).apply {
            uris.drop(1).forEach { addItem(ClipData.Item(it)) }
        }
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

internal fun mediaShareIntent(items: List<MediaTile>): Intent = mediaShareIntent(MediaSharePayload.original(items))

enum class MediaShareLaunchFailure { NO_HANDLER, ACCESS_DENIED, TOO_LARGE }

fun launchMediaShare(context: Context, payload: MediaSharePayload, chooserTitle: String): MediaShareLaunchFailure? {
    val chooser = Intent.createChooser(mediaShareIntent(payload), chooserTitle)
    val parcel = Parcel.obtain()
    val size = try { chooser.writeToParcel(parcel, 0); parcel.dataSize() } finally { parcel.recycle() }
    if (size > 256 * 1024) return MediaShareLaunchFailure.TOO_LARGE
    return try {
        context.startActivity(chooser)
        null
    } catch (_: ActivityNotFoundException) {
        MediaShareLaunchFailure.NO_HANDLER
    } catch (_: SecurityException) {
        MediaShareLaunchFailure.ACCESS_DENIED
    }
}
