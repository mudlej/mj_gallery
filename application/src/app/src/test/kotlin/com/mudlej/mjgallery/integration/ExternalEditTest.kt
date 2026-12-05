package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.feature.editor.editable
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ExternalEditTest {
    private val own = ownEditAuthorities("com.mudlej.mjgallery.debug")

    private fun uri(text: String): EditUri {
        val scheme = text.substringBefore(':', "").ifEmpty { null }
        val rest = text.substringAfter("://", "")
        val authority = rest.substringBefore('/').ifEmpty { null }
        return EditUri(scheme, authority, rest.substringAfter('/', "").split('/').filter { it.isNotEmpty() })
    }

    private fun tile(volume: String = "external_primary", id: Long = 42, mime: String = "image/jpeg", kind: MediaKind = MediaKind.IMAGE) =
        MediaTile(MediaKey.create(volume, kind, id).getOrNull()!!, "a.jpg", mime, 40, 30, 0, 1, 1, 7, 99)

    private fun video(volume: String = "external_primary", mime: String = "video/mp4") = tile(volume, mime = mime, kind = MediaKind.VIDEO)

    private class Fake(
        var access: EditAccess = EditAccess(false, MediaGrant.FULL, MediaGrant.FULL),
        var document: EditUri? = null,
        var located: LocatedMedia? = null,
        val rows: MutableMap<MediaKey, EditRow> = mutableMapOf(),
        val files: MutableMap<String, FileLookup> = mutableMapOf(),
        var failing: Boolean = false,
    ) : ExternalEditSource {
        val reads = mutableListOf<String>()
        override suspend fun access() = access.also { reads += "access" }
        override suspend fun documentMediaUri() = document.also { reads += "document" }
        override suspend fun fileMediaUri(path: String): FileLookup = (files[path] ?: FileLookup.Unindexed).also { reads += "file $path" }
        override suspend fun volumes() = setOf("external_primary", "1234-abcd")
        override suspend fun locate(volume: String, path: MediaPath, id: Long): LocatedMedia? {
            reads += "locate $volume $path $id"
            if (failing) throw IllegalStateException("provider died")
            return located
        }
        override suspend fun row(key: MediaKey): EditRow = (rows[key] ?: EditRow.Missing).also { reads += "row ${key.volumeName} ${key.mediaStoreId}" }
    }

    private fun resolve(text: String?, source: Fake, editable: suspend (EditSubject) -> Boolean = { true },
        probe: suspend (EditSubject) -> ExternalEditRefusal? = { null }) =
        runBlocking { ExternalEditResolver(own, source, editable, probe).resolve(text?.let(::uri)) }

    private fun check(subject: EditSubject.Imported, source: Fake, editable: suspend (EditSubject) -> Boolean = { true },
        probe: suspend (EditSubject) -> ExternalEditRefusal? = { null }) =
        runBlocking { ExternalEditResolver(own, source, editable, probe).check(subject) }

    private fun refused(reason: ExternalEditRefusal) = ExternalEditOutcome.Refused(reason)

    private fun opened(tile: MediaTile) = ExternalEditOutcome.Open(EditSubject.Library(tile))

    private fun imported(kind: MediaKind = MediaKind.IMAGE, mime: String = "image/jpeg") =
        EditSubject.Imported("/inbox/slot/source.jpg", "a.jpg", kind, mime, 10, 20)

    @Test fun `only content and shared-storage file URIs are accepted, before anything is read`() {
        listOf(null, "http://media/external/images/media/1", "CONTENT://media/external/images/media/1",
            "content:///external/images/media/1", "android.resource://com.x/1").forEach { text ->
            val source = Fake()
            assertEquals(refused(ExternalEditRefusal.UNSUPPORTED), resolve(text, source), text)
            assertTrue(source.reads.isEmpty(), text)
        }
    }

    @Test fun `the app's own providers and other users' providers are refused`() {
        listOf("content://com.mudlej.mjgallery.debug.diagnostics/exports/a.zip",
            "content://com.mudlej.mjgallery.debug.privateshare/share/a.jpg",
            "content://COM.MUDLEJ.MJGALLERY.DEBUG.PRIVATESHARE/share/a.jpg",
            "content://0@com.mudlej.mjgallery.debug.privateshare/share/a.jpg",
            "content://10@media/external/images/media/42").forEach { text ->
            val source = Fake()
            assertEquals(refused(ExternalEditRefusal.UNSUPPORTED), resolve(text, source), text)
            assertTrue(source.reads.isEmpty(), text)
        }
    }

    @Test fun `a MediaStore image opens the provider's own row`() {
        val item = tile()
        val source = Fake(rows = mutableMapOf(item.key to EditRow.Found(item, active = true)))
        assertEquals(opened(item), resolve("content://media/external_primary/images/media/42", source))
        assertEquals(listOf("access", "row external_primary 42"), source.reads)
    }

    @Test fun `the generic external volume is resolved to the item's own volume`() {
        val item = tile(volume = "1234-abcd")
        val source = Fake(located = LocatedMedia("1234-abcd", MediaKind.IMAGE), rows = mutableMapOf(item.key to EditRow.Found(item, true)))
        assertEquals(opened(item), resolve("content://media/external/images/media/42", source))
        assertEquals(listOf("access", "locate external IMAGES 42", "row 1234-abcd 42"), source.reads)
    }


    @Test fun `a MediaStore video opens the provider's own row`() {
        val item = video()
        val source = Fake(rows = mutableMapOf(item.key to EditRow.Found(item, active = true)))
        assertEquals(opened(item), resolve("content://media/external_primary/video/media/42", source))
        assertEquals(listOf("access", "row external_primary 42"), source.reads)
    }

    @Test fun `a video on the generic external volume is resolved to its own volume`() {
        val item = video(volume = "1234-abcd")
        val source = Fake(located = LocatedMedia("1234-abcd", MediaKind.VIDEO), rows = mutableMapOf(item.key to EditRow.Found(item, true)))
        assertEquals(opened(item), resolve("content://media/external/video/media/42", source))
        assertEquals(listOf("access", "locate external VIDEO 42", "row 1234-abcd 42"), source.reads)
    }

    @Test fun `a files or downloads row opens as the kind MediaStore gives it`() {
        val image = tile()
        val clip = video()
        val rows = mutableMapOf<MediaKey, EditRow>(image.key to EditRow.Found(image, true), clip.key to EditRow.Found(clip, true))
        listOf("content://media/external/file/42", "content://media/external/downloads/42").forEach { text ->
            assertEquals(opened(image), resolve(text, Fake(located = LocatedMedia("external_primary", MediaKind.IMAGE), rows = rows)), text)
            val source = Fake(located = LocatedMedia("external_primary", MediaKind.VIDEO), rows = rows)
            assertEquals(opened(clip), resolve(text, source), text)
            assertEquals(listOf("access", "locate external FILES 42", "row external_primary 42"), source.reads, text)
            assertEquals(refused(ExternalEditRefusal.UNSUPPORTED), resolve(text, Fake(located = LocatedMedia("external_primary", null), rows = rows)), text)
        }
    }

    @Test fun `malformed MediaStore paths are refused`() {
        listOf("content://media/external/images/media/-1", "content://media/external/images/media/abc",
            "content://media/internal/images/media/4", "content://media/external/audio/media/4",
            "content://media/picker/0/com.android.providers.media.photopicker/media/42",
            "content://media/external/images/media/42/extra", "content://media/External/images/media/4",
            "content://media/external/images/media/99999999999999999999", "content://media/external/video/media/abc",
            "content://media/internal/video/media/4", "content://media/external/video/media/42/extra",
            "content://media/external/video/thumbnails/4", "content://media/external/video/42",
            "content://media/external/videos/media/4").forEach { text ->
            val source = Fake()
            assertEquals(refused(ExternalEditRefusal.UNSUPPORTED), resolve(text, source), text)
            assertTrue(source.reads.isEmpty(), text)
        }
    }

    @Test fun `another app's provider goes to the import path after the access check and reads nothing else`() {
        listOf("content://com.example.files.provider/root/a.jpg", "content://com.example.files.provider/root/a.mp4",
            "content://com.android.providers.downloads.documents/document/5", "content://com.example.files/../../etc/passwd",
            "content://com.whatsapp.provider.media/item/1").forEach { text ->
            val source = Fake()
            assertEquals(ExternalEditOutcome.Foreign, resolve(text, source), text)
            assertEquals(listOf("access"), source.reads, text)
            val denied = Fake(access = EditAccess(true, MediaGrant.FULL, MediaGrant.FULL))
            assertEquals(refused(ExternalEditRefusal.NEEDS_ACCESS), resolve(text, denied), text)
            assertEquals(refused(ExternalEditRefusal.NEEDS_ACCESS), resolve(text, Fake(access = EditAccess(false, MediaGrant.DENIED,
                MediaGrant.DENIED))), text)
        }
    }

    @Test fun `own authorities, other users and other schemes never reach the import path`() {
        listOf("content://com.mudlej.mjgallery.debug.privateshare/share/a.jpg", "content://com.mudlej.mjgallery.debug.diagnostics/a",
            "content://10@com.example.files/a.jpg", "file:///data/data/com.example/a.jpg", "content:///a.jpg",
            "http://com.example.files/a.jpg").forEach { text ->
            assertEquals(refused(ExternalEditRefusal.UNSUPPORTED), resolve(text, Fake()), text)
        }
    }

    @Test fun `a shared-storage file opens the library row MediaStore maps it to`() {
        val t = tile()
        val source = Fake(located = LocatedMedia("external_primary", MediaKind.IMAGE))
        source.files["/storage/emulated/0/DCIM/a.jpg"] = FileLookup.Indexed(uri("content://media/external_primary/file/42"))
        source.rows[t.key] = EditRow.Found(t, true)
        assertEquals(opened(t), resolve("file:///storage/emulated/0/DCIM/a.jpg", source))
    }

    @Test fun `a shared-storage file MediaStore does not know goes to the import path`() {
        assertEquals(ExternalEditOutcome.Foreign, resolve("file:///sdcard/Download/a.jpg", Fake()))
    }

    @Test fun `a shared-storage path that really leads outside shared storage is refused`() {
        val source = Fake()
        source.files["/sdcard/Download/link.jpg"] = FileLookup.Outside
        assertEquals(refused(ExternalEditRefusal.UNSUPPORTED), resolve("file:///sdcard/Download/link.jpg", source))
    }

    @Test fun `file paths outside shared storage or climbing out are refused before anything is read`() {
        listOf("file:///data/data/x/a.jpg", "file:///storage/emulated/0/../../data/a.jpg", "file:///sdcardx/a.jpg",
            "file://host/storage/a.jpg", "file:///").forEach { text ->
            val source = Fake()
            assertEquals(refused(ExternalEditRefusal.UNSUPPORTED), resolve(text, source), text)
            assertTrue(source.reads.isEmpty(), text)
        }
    }

    @Test fun `an imported file opens only under the app's access to its kind and when an editor accepts its bytes`() {
        assertEquals(ExternalEditOutcome.Open(imported()), check(imported(), Fake()))
        val video = imported(MediaKind.VIDEO, "video/mp4")
        assertEquals(ExternalEditOutcome.Open(video), check(video, Fake()))
        assertEquals(refused(ExternalEditRefusal.NEEDS_ACCESS), check(imported(), Fake(access = EditAccess(false, MediaGrant.DENIED,
            MediaGrant.FULL))))
        assertEquals(refused(ExternalEditRefusal.NEEDS_ACCESS), check(video, Fake(access = EditAccess(false, MediaGrant.FULL,
            MediaGrant.DENIED))))
        assertEquals(refused(ExternalEditRefusal.NEEDS_ACCESS), check(imported(), Fake(access = EditAccess(true, MediaGrant.FULL,
            MediaGrant.FULL))))
        assertEquals(ExternalEditOutcome.Open(imported()), check(imported(), Fake(access = EditAccess(false, MediaGrant.SELECTED,
            MediaGrant.DENIED))))
        assertEquals(refused(ExternalEditRefusal.FORMAT), check(imported(mime = "image/bmp"), Fake(), editable = ::editable))
        listOf(ExternalEditRefusal.FORMAT, ExternalEditRefusal.CANNOT_PLAY, ExternalEditRefusal.UNREADABLE).forEach { reason ->
            assertEquals(refused(reason), check(video, Fake(), probe = { reason }))
        }
        assertEquals(refused(ExternalEditRefusal.UNREADABLE), check(video, Fake(), probe = { throw IllegalStateException("died") }))
    }

    @Test fun `a document is opened only when the platform maps it to a MediaStore image or video`() {
        val item = tile()
        val clip = video()
        val rows = mutableMapOf<MediaKey, EditRow>(item.key to EditRow.Found(item, true), clip.key to EditRow.Found(clip, true))
        val document = "content://com.android.providers.media.documents/document/image%3A42"
        assertEquals(opened(item),
            resolve(document, Fake(document = uri("content://media/external_primary/images/media/42"), rows = rows)))
        assertEquals(opened(clip), resolve("content://com.android.providers.media.documents/document/video%3A42",
            Fake(document = uri("content://media/external_primary/video/media/42"), rows = rows)))
        assertEquals(ExternalEditOutcome.Foreign, resolve(document, Fake(rows = rows)))
        assertEquals(refused(ExternalEditRefusal.UNSUPPORTED),
            resolve(document, Fake(document = uri("content://com.mudlej.mjgallery.debug.privateshare/a"), rows = rows)))
        assertEquals(refused(ExternalEditRefusal.UNSUPPORTED),
            resolve(document, Fake(document = uri("content://media/internal/video/media/42"), rows = rows)))
    }

    @Test fun `missing access sends the user to the app before anything else is read`() {
        listOf(EditAccess(true, MediaGrant.FULL, MediaGrant.FULL), EditAccess(false, MediaGrant.DENIED, MediaGrant.DENIED)).forEach { access ->
            listOf("content://media/external_primary/images/media/42", "content://media/external_primary/video/media/42",
                "content://media/external/file/42").forEach { text ->
                val source = Fake(access = access)
                assertEquals(refused(ExternalEditRefusal.NEEDS_ACCESS), resolve(text, source), text)
                assertEquals(listOf("access"), source.reads, text)
            }
        }
        assertTrue(ExternalEditRefusal.NEEDS_ACCESS.offersApp)
    }

    @Test fun `each kind needs its own grant`() {
        val image = tile()
        val clip = video()
        val rows = mutableMapOf<MediaKey, EditRow>(image.key to EditRow.Found(image, true), clip.key to EditRow.Found(clip, true))
        val imagesOnly = EditAccess(false, MediaGrant.FULL, MediaGrant.DENIED)
        val videosOnly = EditAccess(false, MediaGrant.DENIED, MediaGrant.FULL)
        val deniedVideo = Fake(access = imagesOnly, rows = rows)
        assertEquals(refused(ExternalEditRefusal.NEEDS_ACCESS), resolve("content://media/external_primary/video/media/42", deniedVideo))
        assertEquals(listOf("access"), deniedVideo.reads)
        assertEquals(opened(image), resolve("content://media/external_primary/images/media/42", Fake(access = imagesOnly, rows = rows)))
        val deniedImage = Fake(access = videosOnly, rows = rows)
        assertEquals(refused(ExternalEditRefusal.NEEDS_ACCESS), resolve("content://media/external/images/media/42", deniedImage))
        assertEquals(listOf("access"), deniedImage.reads)
        assertEquals(opened(clip), resolve("content://media/external_primary/video/media/42", Fake(access = videosOnly, rows = rows)))
        assertEquals(refused(ExternalEditRefusal.NEEDS_ACCESS), resolve("content://media/external/file/42",
            Fake(access = imagesOnly, located = LocatedMedia("external_primary", MediaKind.VIDEO), rows = rows)))
        assertEquals(refused(ExternalEditRefusal.NEEDS_ACCESS), resolve("content://media/external/file/42", Fake(access = imagesOnly)))
        assertEquals(refused(ExternalEditRefusal.NEEDS_ACCESS), resolve("content://com.android.providers.media.documents/document/video%3A42",
            Fake(access = imagesOnly, document = uri("content://media/external_primary/video/media/42"), rows = rows)))
    }

    @Test fun `an item the app cannot see is not allowed under selected access of its kind and unreadable under full access`() {
        val image = "content://media/external_primary/images/media/42"
        val clip = "content://media/external_primary/video/media/42"
        val selectedImages = EditAccess(false, MediaGrant.SELECTED, MediaGrant.FULL)
        val selectedVideos = EditAccess(false, MediaGrant.FULL, MediaGrant.SELECTED)
        assertEquals(refused(ExternalEditRefusal.NOT_ALLOWED), resolve(image, Fake(access = selectedImages)))
        assertEquals(refused(ExternalEditRefusal.UNREADABLE), resolve(clip, Fake(access = selectedImages)))
        assertEquals(refused(ExternalEditRefusal.NOT_ALLOWED), resolve(clip, Fake(access = selectedVideos)))
        assertEquals(refused(ExternalEditRefusal.UNREADABLE), resolve(image, Fake(access = selectedVideos)))
        assertEquals(refused(ExternalEditRefusal.UNREADABLE), resolve(image, Fake()))
        assertEquals(refused(ExternalEditRefusal.UNREADABLE), resolve(clip, Fake()))
        assertEquals(refused(ExternalEditRefusal.NOT_ALLOWED), resolve("content://media/external/images/media/42", Fake(access = selectedImages)))
        assertEquals(refused(ExternalEditRefusal.NOT_ALLOWED), resolve("content://media/external/video/media/42", Fake(access = selectedVideos)))
        assertEquals(refused(ExternalEditRefusal.NOT_ALLOWED), resolve("content://media/external/file/42", Fake(access = selectedVideos)))
        assertEquals(refused(ExternalEditRefusal.UNREADABLE), resolve("content://media/external/file/42", Fake()))
        assertEquals(refused(ExternalEditRefusal.UNREADABLE), resolve("content://media/external/file/42",
            Fake(access = selectedImages, located = LocatedMedia("external_primary", MediaKind.VIDEO))))
        assertTrue(ExternalEditRefusal.NOT_ALLOWED.offersApp)
    }

    @Test fun `pending, trashed, denied, unmounted and failing reads never open the editor`() {
        listOf(tile(), video()).forEach { item ->
            val path = if (item.key.kind == MediaKind.IMAGE) "images" else "video"
            val uri = "content://media/external_primary/$path/media/42"
            assertEquals(refused(ExternalEditRefusal.UNREADABLE), resolve(uri, Fake(rows = mutableMapOf(item.key to EditRow.Found(item, false)))))
            assertEquals(refused(ExternalEditRefusal.NEEDS_ACCESS), resolve(uri, Fake(rows = mutableMapOf(item.key to EditRow.Denied))))
            assertEquals(refused(ExternalEditRefusal.UNREADABLE), resolve("content://media/5678-dcba/$path/media/42", Fake()))
            assertEquals(refused(ExternalEditRefusal.UNREADABLE), resolve("content://media/external/$path/media/42", Fake(failing = true)))
            val other = tile(id = 43, kind = item.key.kind)
            assertEquals(refused(ExternalEditRefusal.UNREADABLE), resolve(uri, Fake(rows = mutableMapOf(item.key to EditRow.Found(other, true)))))
        }
        assertEquals(refused(ExternalEditRefusal.UNREADABLE), resolve("content://media/external_primary/video/media/42",
            Fake(rows = mutableMapOf(video().key to EditRow.Found(tile(), true)))))
    }

    @Test fun `an item the editor does not support is refused by format`() {
        val gif = tile(mime = "image/gif")
        assertEquals(refused(ExternalEditRefusal.FORMAT), resolve("content://media/external_primary/images/media/42",
            Fake(rows = mutableMapOf(gif.key to EditRow.Found(gif, true))), editable = ::editable))
        val clip = video(mime = "video/x-msvideo")
        val rows = mutableMapOf<MediaKey, EditRow>(clip.key to EditRow.Found(clip, true))
        val uri = "content://media/external_primary/video/media/42"
        assertEquals(opened(clip), resolve(uri, Fake(rows = rows), editable = ::editable))
        listOf(ExternalEditRefusal.FORMAT, ExternalEditRefusal.CANNOT_PLAY, ExternalEditRefusal.UNREADABLE).forEach { reason ->
            assertEquals(refused(reason), resolve(uri, Fake(rows = rows), editable = ::editable, probe = { reason }))
        }
        assertEquals(opened(gif), resolve("content://media/external_primary/images/media/42",
            Fake(rows = mutableMapOf(gif.key to EditRow.Found(gif, true))), probe = { null }))
    }

    @Test fun `a GIF opens only when the suspending file check finds it animated`() {
        val gif = tile(mime = "image/gif")
        val uri = "content://media/external_primary/images/media/42"
        val checked = mutableListOf<EditSubject>()
        val animated: suspend (EditSubject) -> Boolean = { item ->
            checked += item
            kotlinx.coroutines.yield()
            true
        }
        assertEquals(opened(gif), resolve(uri, Fake(rows = mutableMapOf(gif.key to EditRow.Found(gif, true))), animated))
        assertEquals(listOf(EditSubject.Library(gif)), checked)
        assertEquals(refused(ExternalEditRefusal.FORMAT), resolve(uri, Fake(rows = mutableMapOf(gif.key to EditRow.Found(gif, true))),
            editable = { false }))
    }
}
