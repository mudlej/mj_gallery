package com.mudlej.mjgallery.integration

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class ViewerReturnViewModelTest {
    @Test fun `trash return persists its separate ordering anchor and query`() {
        val saved = SavedStateHandle()
        val model = ViewerReturnViewModel(saved)
        val request = result(MediaCollectionSurface.TRASH).let {
            it.copy(collection = it.collection.copy(membership = MediaCollectionMembership.Trash("صور", TrashSortField.EXPIRING)))
        }
        model.delivered(request.copy(item = request.item.copy(readContext = MediaReadContext.TRASH,
            trashPosition = TrashPosition(9876, request.item.key, 4321, 7, 99, "1name"))))
        val restored = ViewerReturnViewModel(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        assertEquals(model.state.value?.pending, restored.state.value?.pending)
        assertEquals(TrashPosition(9876, request.item.key, 4321, 7, 99, "1name"), restored.state.value?.pending?.trashPosition)
        assertEquals(MediaCollectionMembership.Trash("صور", TrashSortField.EXPIRING),
            restored.state.value?.pending?.collection?.membership)
    }

    @Test fun `delivered result restores only descriptor and identity until a matching terminal receipt`() {
        val saved = SavedStateHandle()
        val original = ViewerReturnViewModel(saved)
        original.delivered(result())
        val request = requireNotNull(original.state.value?.pending)
        val restored = ViewerReturnViewModel(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
        assertEquals(request, restored.state.value?.pending)
        assertFalse(restored.acknowledge(ViewerReturnReceipt("stale", ViewerReturnOutcome.PLACED)))
        assertEquals(request, restored.state.value?.pending)
        assertTrue(restored.acknowledge(ViewerReturnReceipt(request.id, ViewerReturnOutcome.PLACED)))
        assertFalse(restored.acknowledge(ViewerReturnReceipt(request.id, ViewerReturnOutcome.PLACED)))
        assertNull(restored.state.value?.pending)
        assertEquals(ViewerReturnOutcome.PLACED, restored.state.value?.outcome)
    }

    @Test fun `two delivered results supersede even with an unchanged key and old receipts cannot release newer work`() {
        val saved = SavedStateHandle()
        val model = ViewerReturnViewModel(saved)
        model.delivered(result())
        val first = requireNotNull(model.state.value?.pending)
        model.delivered(result())
        val second = requireNotNull(model.state.value?.pending)
        assertNotEquals(first.id, second.id)
        assertFalse(model.acknowledge(ViewerReturnReceipt(first.id, ViewerReturnOutcome.TERMINAL_FALLBACK)))
        assertEquals(second, model.state.value?.pending)
        model.cancel()
        assertEquals(ViewerReturnOutcome.CANCELLED, model.state.value?.outcome)
        assertNull(ViewerReturnViewModel(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })).state.value)
    }

    @Test fun `route matching rejects another directory root and surface`() {
        val model = ViewerReturnViewModel(SavedStateHandle())
        for (surface in MediaCollectionSurface.entries) {
            model.delivered(result(surface))
            val request = requireNotNull(model.state.value?.pending)
            val route = when (surface) {
                MediaCollectionSurface.TRASH -> RootKey(RootDestination.TRASH)
                MediaCollectionSurface.TIMELINE -> RootKey(RootDestination.TIMELINE)
                MediaCollectionSurface.ALBUM -> AlbumKey(ALBUM)
                MediaCollectionSurface.FOLDER -> FolderKey(FolderId(ALBUM.volumeName, ALBUM.relativePath))
                MediaCollectionSurface.HIDDEN -> com.mudlej.mjgallery.navigation.HiddenKey
                MediaCollectionSurface.SEARCH -> com.mudlej.mjgallery.navigation.SearchKey
                MediaCollectionSurface.LOCKED -> null
            }
            assertTrue(request.matches(route))
            if (surface == MediaCollectionSurface.SEARCH) assertFalse(request.matches(RootKey(RootDestination.TIMELINE)))
            else assertFalse(request.matches(com.mudlej.mjgallery.navigation.SearchKey))
            assertFalse(request.matches(SettingsKey))
            assertFalse(request.matches(FolderKey(FolderId("other", "Pictures/Test/"))))
        }
    }

    @Test fun `legacy return descriptor migrates by surface and malformed versions are rejected`() {
        val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull())
        val encodedKey = MediaKeyCodec().encode(key)
        val legacyCases = listOf(
            Triple(MediaCollectionSurface.TIMELINE, "" to "", MediaCollectionMembership.Timeline),
            Triple(MediaCollectionSurface.ALBUM, "external_primary" to "Pictures/Test/",
                MediaCollectionMembership.Album(ALBUM)),
            Triple(MediaCollectionSurface.FOLDER, "external_primary" to "Pictures/Test/",
                MediaCollectionMembership.Folder(FolderId("external_primary", "Pictures/Test/"))),
            Triple(MediaCollectionSurface.FOLDER, "external_primary" to "",
                MediaCollectionMembership.Folder(FolderId("external_primary", ""))),
        )
        legacyCases.forEach { (surface, identity, expected) ->
            val legacy = SavedStateHandle(mapOf(
                "viewer.return.request" to arrayListOf(
                    "legacy",
                    surface.name,
                    identity.first,
                    identity.second,
                    TimelineDirection.NEWEST_FIRST.name,
                    "1000",
                    "1",
                ),
                "viewer.return.key" to encodedKey,
            ))
            val restored = requireNotNull(ViewerReturnViewModel(legacy).state.value?.pending)
            assertEquals(expected, restored.collection.membership)
        }

        val unknown = SavedStateHandle(mapOf(
            "viewer.return.request" to arrayListOf(
                "99", "id", MediaCollectionSurface.TIMELINE.name, "", "",
                TimelineDirection.NEWEST_FIRST.name, "1000", "1",
            ),
            "viewer.return.key" to encodedKey,
        ))
        assertNull(ViewerReturnViewModel(unknown).state.value)
        for ((surface, volume, path) in listOf(
            Triple(MediaCollectionSurface.TIMELINE, "external_primary", ""),
            Triple(MediaCollectionSurface.ALBUM, " ", "Pictures/Test/"),
            Triple(MediaCollectionSurface.FOLDER, " ", ""),
        )) {
            val malformed = SavedStateHandle(mapOf(
                "viewer.return.request" to arrayListOf(
                    "legacy", surface.name, volume, path,
                    TimelineDirection.NEWEST_FIRST.name, "1000", "1",
                ),
                "viewer.return.key" to encodedKey,
            ))
            assertNull(ViewerReturnViewModel(malformed).state.value)
        }
    }

    @Test fun `the return keeps its order and the attributes that order compares across versions`() {
        for (field in MediaSortField.entries) {
            val saved = SavedStateHandle()
            val request = result(MediaCollectionSurface.ALBUM)
            ViewerReturnViewModel(saved).delivered(request.copy(collection = request.collection.copy(
                direction = TimelineDirection.OLDEST_FIRST, field = field)))
            val restored = requireNotNull(ViewerReturnViewModel(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
                .state.value?.pending)
            assertEquals(MediaCollection(MediaCollectionMembership.Album(ALBUM), TimelineDirection.OLDEST_FIRST, field), restored.collection)
            assertEquals(request.item.position(field), restored.position)
        }
        val key = MediaKeyCodec().encode(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()))
        fun restore(vararg fields: String) = ViewerReturnViewModel(SavedStateHandle(mapOf(
            "viewer.return.request" to arrayListOf(*fields), "viewer.return.key" to key))).state.value?.pending
        val previous = requireNotNull(restore("3", "id", "ALBUM", "external_primary", "Pictures/Test/", "NEWEST_FIRST", "1000", "1"))
        assertEquals(MediaSortField.DATE_TAKEN, previous.collection.field)
        assertNull(restore("4", "id", "ALBUM", "external_primary", "Pictures/Test/", "NEWEST_FIRST", "1000", "1", "COLOR", "0", ""))
        assertNull(restore("4", "id", "ALBUM", "external_primary", "Pictures/Test/", "NEWEST_FIRST", "1000", "1", "SIZE", "-4", ""))
    }

    @Test fun `a search return keeps its query, and only the current version can carry one`() {
        val saved = SavedStateHandle()
        ViewerReturnViewModel(saved).delivered(result(MediaCollectionSurface.SEARCH))
        val stored = SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) })
        val restored = requireNotNull(ViewerReturnViewModel(stored).state.value?.pending)
        assertEquals(MediaCollection(MediaCollectionMembership.Search("Été ٢٠٢٣")), restored.collection)
        assertEquals(result().item.position(MediaSortField.DATE_TAKEN), restored.position)
        val fields = requireNotNull(stored.get<ArrayList<String>>("viewer.return.request"))
        assertEquals("5", fields[0])
        stored["viewer.return.request"] = ArrayList(fields).also { it[0] = "4" }
        assertNull(ViewerReturnViewModel(stored).state.value)
        stored["viewer.return.request"] = fields
        stored.remove<String>("viewer.return.search.query")
        assertNull(ViewerReturnViewModel(stored).state.value)
        val key = MediaKeyCodec().encode(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()))
        val previous = ViewerReturnViewModel(SavedStateHandle(mapOf("viewer.return.request" to arrayListOf("4", "id", "ALBUM",
            "external_primary", "Pictures/Test/", "NEWEST_FIRST", "1000", "1", "NAME", "0", "k"), "viewer.return.key" to key)))
        assertEquals(MediaCollectionMembership.Album(ALBUM), previous.state.value?.pending?.collection?.membership)
    }

    @Test fun `a hidden album return keeps its album and plain Hidden keeps none`() {
        for (membership in listOf(MediaCollectionMembership.Hidden(ALBUM), MediaCollectionMembership.Hidden())) {
            val saved = SavedStateHandle()
            val request = result(MediaCollectionSurface.HIDDEN)
            ViewerReturnViewModel(saved).delivered(request.copy(collection = request.collection.copy(membership = membership)))
            val restored = requireNotNull(ViewerReturnViewModel(SavedStateHandle(saved.keys().associateWith { saved.get<Any>(it) }))
                .state.value?.pending)
            assertEquals(membership, restored.collection.membership)
        }
    }

    @Test fun `a hidden album return lands on the Hidden page, never on the album's own route`() {
        val model = ViewerReturnViewModel(SavedStateHandle())
        val request = result(MediaCollectionSurface.HIDDEN)
        model.delivered(request.copy(collection = request.collection.copy(membership = MediaCollectionMembership.Hidden(ALBUM))))
        val pending = requireNotNull(model.state.value?.pending)
        assertTrue(pending.matches(com.mudlej.mjgallery.navigation.HiddenKey))
        assertFalse(pending.matches(AlbumKey(ALBUM)))
        assertFalse(pending.matches(RootKey(RootDestination.TRASH)))
    }

    private fun result(surface: MediaCollectionSurface = MediaCollectionSurface.TIMELINE) = MediaViewingRequest(
        MediaCollection(when (surface) {
            MediaCollectionSurface.TRASH -> MediaCollectionMembership.Trash("صور")
            MediaCollectionSurface.TIMELINE -> MediaCollectionMembership.Timeline
            MediaCollectionSurface.HIDDEN -> MediaCollectionMembership.Hidden()
            MediaCollectionSurface.SEARCH -> MediaCollectionMembership.Search("Été ٢٠٢٣")
            MediaCollectionSurface.LOCKED -> MediaCollectionMembership.Locked
            MediaCollectionSurface.ALBUM -> MediaCollectionMembership.Album(ALBUM)
            MediaCollectionSurface.FOLDER -> MediaCollectionMembership.Folder(
                FolderId(ALBUM.volumeName, ALBUM.relativePath),
            )
        }),
        MediaTile(requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, 1).getOrNull()),
            "not-persisted.jpg", "image/jpeg", 100, 100, 0, 1000, 1, 1, 100),
    )

    private companion object { val ALBUM = AlbumId("external_primary", "Pictures/Test/") }
}
