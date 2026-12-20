package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.HiddenItemEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

class MediaSelectionReaderTest {
    @Test fun selectedKeysAreRevalidatedInTheirExactCollectionOutsidePagingWindows() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val rows = (1L..90L).map { id -> fixture.staged("external_primary", MediaKind.IMAGE, id, id * 1000, id)
                .copy(relativePath = if (id == 90L) "Pictures/Other/" else "Pictures/Selected/") }
            fixture.publish(rows)
            val reader = RoomMediaSelectionReader(fixture.database)
            val keys = setOf(key(1), key(89), key(90), key(999))
            suspend fun read(scope: MediaSelectionScope) = withContext(Dispatchers.Main) {
                requireNotNull(reader.observe(scope, keys).first().getOrNull()).map { it.key }.toSet()
            }
            assertEquals(setOf(key(1), key(89), key(90)), read(MediaSelectionScope.Timeline))
            assertEquals(setOf(key(1), key(89)), read(MediaSelectionScope.Album(AlbumId("external_primary", "Pictures/Selected/"))))
            assertEquals(setOf(key(1), key(89)), read(MediaSelectionScope.Folder(FolderId("external_primary", "Pictures/Selected/"))))
            assertTrue(read(MediaSelectionScope.Folder(FolderId("external_primary", "Pictures/"))).isEmpty())
            assertEquals(setOf(key(89)), read(MediaSelectionScope.Search(" 8")))
            assertEquals(setOf(key(1), key(89), key(90)), read(MediaSelectionScope.Search("")) + read(MediaSelectionScope.Search("1")) +
                read(MediaSelectionScope.Search("9")))
            assertTrue(read(MediaSelectionScope.Search("  ")).isEmpty())
            fixture.publish(rows.filter { it.mediaStoreId != 1L })
            assertEquals(setOf(key(89), key(90)), read(MediaSelectionScope.Timeline))
            fixture.publication.beginScopeReplacement(MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED))
            assertTrue(reader.observe(MediaSelectionScope.Timeline, keys).first().isLeft())
        } finally { fixture.close() }
    }
    @Test fun batchedSelectionKeepsKeyOrderAcrossVolumesAndKindsAndDropsMissingKeys() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val path = "Pictures/Selected/"
            val rows = (1L..5L).map { fixture.staged("external_primary", MediaKind.IMAGE, it, it * 1000, it) } +
                (6L..8L).map { fixture.staged("external_primary", MediaKind.VIDEO, it, it * 1000, it) } +
                (9L..10L).map { fixture.staged(CARD, MediaKind.IMAGE, it, it * 1000, it) }
            fixture.publish(rows.map { it.copy(relativePath = path) })
            val reader = RoomMediaSelectionReader(fixture.database)
            val v7 = key("external_primary", MediaKind.VIDEO, 7)
            val i3 = key(3)
            val s9 = key(CARD, MediaKind.IMAGE, 9)
            val i1 = key(1)
            val v6 = key("external_primary", MediaKind.VIDEO, 6)
            val s10 = key(CARD, MediaKind.IMAGE, 10)
            val keys = linkedSetOf(v7, i3, s9, key(999), i1, v6, s10)
            suspend fun read(scope: MediaSelectionScope) = withContext(Dispatchers.Main) {
                requireNotNull(reader.observe(scope, keys).first().getOrNull()).map { it.key }
            }
            assertEquals(listOf(v7, i3, s9, i1, v6, s10), read(MediaSelectionScope.Timeline))
            assertEquals(listOf(v7, i3, i1, v6), read(MediaSelectionScope.Album(AlbumId("external_primary", path))))
            assertEquals(listOf(v7, i3, i1, v6), read(MediaSelectionScope.Folder(FolderId("external_primary", path))))
            assertEquals(listOf(s9, s10), read(MediaSelectionScope.Folder(FolderId(CARD, path))))
            fixture.database.favoritesDao().setFavorite("external_primary", MediaKind.IMAGE, listOf(1L), true)
            fixture.database.favoritesDao().setFavorite("external_primary", MediaKind.VIDEO, listOf(7L), true)
            fixture.database.favoritesDao().setFavorite(CARD, MediaKind.IMAGE, listOf(9L), true)
            assertEquals(listOf(v7, s9, i1), read(MediaSelectionScope.Favorites))
            fixture.database.hiddenDao().upsert(listOf(HiddenItemEntity("external_primary", MediaKind.VIDEO, 7, 7, 1),
                HiddenItemEntity(CARD, MediaKind.IMAGE, 10, 10, 1), HiddenItemEntity("external_primary", MediaKind.IMAGE, 3, 3, 1)))
            assertEquals(listOf(v7, i3, s10), read(MediaSelectionScope.Hidden))
            assertEquals(listOf(s9, i1, v6), read(MediaSelectionScope.Timeline))
        } finally { fixture.close() }
    }

    private fun key(volume: String, kind: MediaKind, id: Long) = requireNotNull(MediaKey.create(volume, kind, id).getOrNull())
    private fun key(id: Long) = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())
    private companion object { const val CARD = "1234-5678" }
}
