package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlin.coroutines.cancellation.CancellationException

data class EditUri(val scheme: String?, val authority: String?, val segments: List<String>)

enum class MediaPath(val kind: MediaKind?) { IMAGES(MediaKind.IMAGE), VIDEO(MediaKind.VIDEO), FILES(null) }

sealed interface EditUriTarget {
    data class Media(val volume: String, val path: MediaPath, val id: Long) : EditUriTarget
    data class File(val path: String) : EditUriTarget
    data object Document : EditUriTarget
    data object Foreign : EditUriTarget
    data class Refused(val reason: ExternalEditRefusal) : EditUriTarget
}

enum class ExternalEditRefusal(val offersApp: Boolean = false) {
    UNSUPPORTED,
    UNREADABLE,
    TOO_LARGE,
    NO_SPACE,
    PROVIDER_FAILED,
    PROVIDER_STALLED,
    FORMAT,
    CANNOT_PLAY,
    NEEDS_ACCESS(offersApp = true),
    NOT_ALLOWED(offersApp = true),
}

sealed interface ExternalEditOutcome {
    data class Open(val item: EditSubject) : ExternalEditOutcome
    data class Refused(val reason: ExternalEditRefusal, val capBytes: Long = 0) : ExternalEditOutcome
    data object Foreign : ExternalEditOutcome
}

data class EditAccess(val managementMissing: Boolean, val images: MediaGrant, val videos: MediaGrant) {
    fun of(kind: MediaKind) = when (kind) {
        MediaKind.IMAGE -> images
        MediaKind.VIDEO -> videos
    }
}

data class LocatedMedia(val volume: String, val kind: MediaKind?)

sealed interface FileLookup {
    data class Indexed(val uri: EditUri) : FileLookup
    data object Unindexed : FileLookup
    data object Outside : FileLookup
}

sealed interface EditRow {
    data class Found(val tile: MediaTile, val active: Boolean) : EditRow
    data object Missing : EditRow
    data object Denied : EditRow
}

interface ExternalEditSource {
    suspend fun access(): EditAccess
    suspend fun documentMediaUri(): EditUri?
    suspend fun fileMediaUri(path: String): FileLookup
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
    if (uri.scheme == "file") {
        val authority = uri.authority
        if (authority != null && authority.isNotBlank()) return EditUriTarget.Refused(ExternalEditRefusal.UNSUPPORTED)
        val segments = uri.segments
        if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return EditUriTarget.Refused(ExternalEditRefusal.UNSUPPORTED)
        val first = segments.first()
        if (first != "storage" && first != "sdcard") return EditUriTarget.Refused(ExternalEditRefusal.UNSUPPORTED)
        return EditUriTarget.File("/" + segments.joinToString("/"))
    }
    if (uri.scheme != "content") return EditUriTarget.Refused(ExternalEditRefusal.UNSUPPORTED)
    val authority = uri.authority?.takeIf { it.isNotBlank() } ?: return EditUriTarget.Refused(ExternalEditRefusal.UNSUPPORTED)
    if ('@' in authority || ownAuthorities.any { it.equals(authority, ignoreCase = true) }) {
        return EditUriTarget.Refused(ExternalEditRefusal.UNSUPPORTED)
    }
    return when (authority) {
        MEDIA_AUTHORITY -> mediaTarget(uri.segments)
        in DOCUMENT_AUTHORITIES -> EditUriTarget.Document
        else -> EditUriTarget.Foreign
    }
}

private fun mediaTarget(segments: List<String>): EditUriTarget {
    val unsupported = EditUriTarget.Refused(ExternalEditRefusal.UNSUPPORTED)
    val volume = segments.firstOrNull()?.takeIf { it.matches(VOLUME) && it != "internal" } ?: return unsupported
    val tail = segments.drop(1)
    val (path, raw) = when {
        tail.size == 3 && tail[0] == "images" && tail[1] == "media" -> MediaPath.IMAGES to tail[2]
        tail.size == 3 && tail[0] == "video" && tail[1] == "media" -> MediaPath.VIDEO to tail[2]
        tail.size == 2 && (tail[0] == "file" || tail[0] == "downloads") -> MediaPath.FILES to tail[1]
        else -> return unsupported
    }
    val id = raw.takeIf { it.matches(DIGITS) }?.toLongOrNull() ?: return unsupported
    return EditUriTarget.Media(volume, path, id)
}

class ExternalEditResolver(
    private val ownAuthorities: Set<String>,
    private val source: ExternalEditSource,
    private val editable: suspend (EditSubject) -> Boolean,
    private val probe: suspend (EditSubject) -> ExternalEditRefusal? = { null },
) {
    suspend fun resolve(uri: EditUri?): ExternalEditOutcome = guarded { resolveChecked(uri) }

    suspend fun check(subject: EditSubject.Imported): ExternalEditOutcome = guarded {
        val access = source.access()
        when {
            access.managementMissing || access.of(subject.kind) == MediaGrant.DENIED -> refused(ExternalEditRefusal.NEEDS_ACCESS)
            !editable(subject) -> refused(ExternalEditRefusal.FORMAT)
            else -> probe(subject)?.let(::refused) ?: ExternalEditOutcome.Open(subject)
        }
    }

    private suspend fun guarded(block: suspend () -> ExternalEditOutcome): ExternalEditOutcome = try {
        block()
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
        if (access.managementMissing || (access.images == MediaGrant.DENIED && access.videos == MediaGrant.DENIED)) {
            return refused(ExternalEditRefusal.NEEDS_ACCESS)
        }
        if (target == EditUriTarget.Foreign) return ExternalEditOutcome.Foreign
        if (target is EditUriTarget.File) {
            target = when (val file = source.fileMediaUri(target.path)) {
                is FileLookup.Indexed -> classifyEditUri(file.uri, ownAuthorities)
                FileLookup.Unindexed -> return ExternalEditOutcome.Foreign
                FileLookup.Outside -> return refused(ExternalEditRefusal.UNSUPPORTED)
            }
            if (target is EditUriTarget.Refused) return refused(target.reason)
        }
        if (target == EditUriTarget.Document) {
            target = source.documentMediaUri()?.let { classifyEditUri(it, ownAuthorities) } ?: EditUriTarget.Document
            if (target is EditUriTarget.Refused) return refused(target.reason)
        }
        val media = target as? EditUriTarget.Media ?: return ExternalEditOutcome.Foreign
        media.path.kind?.let { if (access.of(it) == MediaGrant.DENIED) return refused(ExternalEditRefusal.NEEDS_ACCESS) }
        val located = media.path.kind?.takeIf { media.volume != ANY_EXTERNAL }?.let { LocatedMedia(media.volume, it) }
            ?: source.locate(media.volume, media.path, media.id) ?: return refused(unseen(access, media.path.kind))
        val kind = located.kind ?: return refused(ExternalEditRefusal.UNSUPPORTED)
        if (access.of(kind) == MediaGrant.DENIED) return refused(ExternalEditRefusal.NEEDS_ACCESS)
        if (located.volume !in source.volumes()) return refused(ExternalEditRefusal.UNREADABLE)
        val key = MediaKey.create(located.volume, kind, media.id).getOrNull() ?: return refused(ExternalEditRefusal.UNSUPPORTED)
        return when (val row = source.row(key)) {
            EditRow.Missing -> refused(unseen(access, kind))
            EditRow.Denied -> refused(ExternalEditRefusal.NEEDS_ACCESS)
            is EditRow.Found -> when {
                !row.active || row.tile.key != key -> refused(ExternalEditRefusal.UNREADABLE)
                !editable(EditSubject.Library(row.tile)) -> refused(ExternalEditRefusal.FORMAT)
                else -> probe(EditSubject.Library(row.tile))?.let(::refused) ?: ExternalEditOutcome.Open(EditSubject.Library(row.tile))
            }
        }
    }

    private fun refused(reason: ExternalEditRefusal) = ExternalEditOutcome.Refused(reason)

    private fun unseen(access: EditAccess, kind: MediaKind?): ExternalEditRefusal {
        val grants = kind?.let { listOf(access.of(it)) } ?: listOf(access.images, access.videos)
        return when {
            MediaGrant.SELECTED in grants -> ExternalEditRefusal.NOT_ALLOWED
            MediaGrant.DENIED in grants -> ExternalEditRefusal.NEEDS_ACCESS
            else -> ExternalEditRefusal.UNREADABLE
        }
    }
}
