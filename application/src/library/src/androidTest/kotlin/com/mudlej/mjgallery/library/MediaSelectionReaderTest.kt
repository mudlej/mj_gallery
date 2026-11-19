package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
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
    private fun key(id: Long) = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())
}
