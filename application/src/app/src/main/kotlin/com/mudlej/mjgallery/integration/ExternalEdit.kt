package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlin.coroutines.cancellation.CancellationException

data class EditUri(val scheme: String?, val authority: String?, val segments: List<String>)

enum class MediaPath { IMAGES, FILES }

sealed interface EditUriTarget {
    data class Media(val volume: String, val path: MediaPath, val id: Long) : EditUriTarget
    data object Document : EditUriTarget
    data class Refused(val reason: ExternalEditRefusal) : EditUriTarget
}

enum class ExternalEditRefusal(val offersApp: Boolean = false) {
    UNSUPPORTED,
    NOT_IN_LIBRARY,
    VIDEO,
    UNREADABLE,
    FORMAT,
    NEEDS_ACCESS(offersApp = true),
    NOT_ALLOWED(offersApp = true),
}

sealed interface ExternalEditOutcome {
    data class Open(val item: MediaTile) : ExternalEditOutcome
    data class Refused(val reason: ExternalEditRefusal) : ExternalEditOutcome
}

data class EditAccess(val managementMissing: Boolean, val images: MediaGrant)

data class LocatedMedia(val volume: String, val kind: MediaKind?)

sealed interface EditRow {
    data class Found(val tile: MediaTile, val active: Boolean) : EditRow
    data object Missing : EditRow
    data object Denied : EditRow
}

interface ExternalEditSource {
    suspend fun access(): EditAccess
    suspend fun documentMediaUri(): EditUri?
    suspend fun volumes(): Set<String>
    suspend fun locate(volume: String, path: MediaPath, id: Long): LocatedMedia?
    suspend fun row(key: MediaKey): EditRow
}

private const val MEDIA_AUTHORITY = "media"
private const val ANY_EXTERNAL = "external"
private val DOCUMENT_AUTHORITIES = setOf("com.android.providers.media.documents", "com.android.externalstorage.documents")
private val VOLUME = Regex("[a-z0-9_-]+")
private val DIGITS = Regex("[0-9]{1,18}")

fun ownEditAuthorities(applicationId: String) = setOf("$applicationId.diagnostics", "$applicationId.privateshare")

fun classifyEditUri(uri: EditUri, ownAuthorities: Set<String>): EditUriTarget {
    if (uri.scheme != "content") return EditUriTarget.Refused(ExternalEditRefusal.UNSUPPORTED)
    val authority = uri.authority?.takeIf { it.isNotBlank() } ?: return EditUriTarget.Refused(ExternalEditRefusal.UNSUPPORTED)
    if ('@' in authority || ownAuthorities.any { it.equals(authority, ignoreCase = true) }) {
        return EditUriTarget.Refused(ExternalEditRefusal.UNSUPPORTED)
    }
    return when (authority) {
        MEDIA_AUTHORITY -> mediaTarget(uri.segments)
        in DOCUMENT_AUTHORITIES -> EditUriTarget.Document
        else -> EditUriTarget.Refused(ExternalEditRefusal.NOT_IN_LIBRARY)
    }
}

private fun mediaTarget(segments: List<String>): EditUriTarget {
    val unsupported = EditUriTarget.Refused(ExternalEditRefusal.UNSUPPORTED)
    val volume = segments.firstOrNull()?.takeIf { it.matches(VOLUME) && it != "internal" } ?: return unsupported
    val tail = segments.drop(1)
    val (path, raw) = when {
        tail.size == 3 && tail[0] == "images" && tail[1] == "media" -> MediaPath.IMAGES to tail[2]
        tail.size == 3 && tail[0] == "video" && tail[1] == "media" -> return EditUriTarget.Refused(ExternalEditRefusal.VIDEO)
        tail.size == 2 && (tail[0] == "file" || tail[0] == "downloads") -> MediaPath.FILES to tail[1]
        else -> return unsupported
    }
    val id = raw.takeIf { it.matches(DIGITS) }?.toLongOrNull() ?: return unsupported
    return EditUriTarget.Media(volume, path, id)
}

class ExternalEditResolver(
    private val ownAuthorities: Set<String>,
    private val source: ExternalEditSource,
    private val editable: (MediaTile) -> Boolean,
) {
    suspend fun resolve(uri: EditUri?): ExternalEditOutcome = try {
        resolveChecked(uri)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: RuntimeException) {
        refused(ExternalEditRefusal.UNREADABLE)
    }

    private suspend fun resolveChecked(uri: EditUri?): ExternalEditOutcome {
        uri ?: return refused(ExternalEditRefusal.UNSUPPORTED)
        var target = classifyEditUri(uri, ownAuthorities)
        if (target is EditUriTarget.Refused) return refused(target.reason)
        val access = source.access()
        if (access.managementMissing || access.images == MediaGrant.DENIED) return refused(ExternalEditRefusal.NEEDS_ACCESS)
        if (target == EditUriTarget.Document) {
            target = source.documentMediaUri()?.let { classifyEditUri(it, ownAuthorities) } ?: EditUriTarget.Document
            if (target is EditUriTarget.Refused) return refused(target.reason)
        }
        val media = target as? EditUriTarget.Media ?: return refused(ExternalEditRefusal.NOT_IN_LIBRARY)
        val unseen = refused(if (access.images == MediaGrant.SELECTED) ExternalEditRefusal.NOT_ALLOWED else ExternalEditRefusal.UNREADABLE)
        val located = if (media.path == MediaPath.IMAGES && media.volume != ANY_EXTERNAL) LocatedMedia(media.volume, MediaKind.IMAGE)
            else source.locate(media.volume, media.path, media.id) ?: return unseen
        when (located.kind) {
            MediaKind.IMAGE -> Unit
            MediaKind.VIDEO -> return refused(ExternalEditRefusal.VIDEO)
            null -> return refused(ExternalEditRefusal.UNSUPPORTED)
        }
        if (located.volume !in source.volumes()) return refused(ExternalEditRefusal.UNREADABLE)
        val key = MediaKey.create(located.volume, MediaKind.IMAGE, media.id).getOrNull() ?: return refused(ExternalEditRefusal.UNSUPPORTED)
        return when (val row = source.row(key)) {
            EditRow.Missing -> unseen
            EditRow.Denied -> refused(ExternalEditRefusal.NEEDS_ACCESS)
            is EditRow.Found -> when {
                !row.active || row.tile.key != key -> refused(ExternalEditRefusal.UNREADABLE)
                !editable(row.tile) -> refused(ExternalEditRefusal.FORMAT)
                else -> ExternalEditOutcome.Open(row.tile)
            }
        }
    }

    private fun refused(reason: ExternalEditRefusal) = ExternalEditOutcome.Refused(reason)
}
