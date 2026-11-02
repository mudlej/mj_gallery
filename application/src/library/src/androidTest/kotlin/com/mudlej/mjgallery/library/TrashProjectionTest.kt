package com.mudlej.mjgallery.library

import androidx.paging.PagingSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.library.db.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrashProjectionTest {
    private val fixture = TimelineReaderRoomFixture()
    private val dao = fixture.publication
    private val reader = RoomTrashReader(fixture.database)
    private val volume = "external_primary"
    private val scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
    @After fun close() = fixture.close()

    @Test fun fullPublicationSeparatesActiveTrashAndPendingAndOrdersUnknownLast() = runBlocking {
        fixture.publish(listOf(row(1), row(2, 200), row(3, 100), row(4, trashed = true), row(5).copy(isPending = true)))
        assertEquals(listOf(1L), dao.mediaRowsForTest().map { it.mediaStoreId })
        assertEquals(3, reader.observe().first().getOrNull()!!.count)
        val newest = page(TimelineDirection.NEWEST_FIRST)
        assertEquals(listOf(2L, 3L, 4L), newest.map { it.media.key.mediaStoreId })
        assertEquals(listOf(3L, 2L, 4L), page(TimelineDirection.OLDEST_FIRST).map { it.media.key.mediaStoreId })
        assertTrue(newest.all { it.media.readContext == MediaReadContext.TRASH })
    }

    @Test fun exactAndDeltaMoveMembershipAtomicallyAndCanonicalSweepDeletesExpired() = runBlocking {
        val epoch = fixture.publish(listOf(row(1), row(2)))
        val key = requireNotNull(MediaKey.create(volume, MediaKind.IMAGE, 1).getOrNull())
        val trash = trash(1, epoch, 123)
        assertTrue(dao.commitExact(epoch, scope, fixture.volume(volume, epoch), null, key.kind, key.mediaStoreId, trash))
        assertEquals(listOf(2L), dao.mediaRowsForTest().map { it.mediaStoreId })
        assertEquals(123L, reader.exact(key).getOrNull()!!.trashedAtMillis)
        dao.insertStaging(listOf(row(2, 200).copy(runId = "delta", candidateAccessEpoch = epoch)))
        val before = dao.accessState()!!.presentationRevision
        assertTrue(dao.commitCanonicalDelta("delta", epoch, scope, volumeFence = fixture.volume(volume, epoch),
            activeIds = mapOf(MediaKind.IMAGE to setOf(2L), MediaKind.VIDEO to emptySet())))
        assertTrue(dao.mediaRowsForTest().isEmpty())
        assertNull(reader.exact(key).getOrNull())
        assertEquals(1, reader.observe().first().getOrNull()!!.count)
        assertTrue(dao.accessState()!!.presentationRevision > before)
        assertEquals(0, dao.timelineCount())
        assertTrue(dao.commitExact(epoch, scope, fixture.volume(volume, epoch), fixture.media(epoch, 2, 2, 2),
            MediaKind.IMAGE, 2))
        assertEquals(0, reader.observe().first().getOrNull()!!.count)
        assertEquals(1, dao.timelineCount())
    }

    @Test fun knownDateSurvivesSameEpisodeButNotChangedExpiryOrVersion() = runBlocking {
        val epoch = fixture.publish(listOf(row(1, trashed = true)))
        val key = requireNotNull(MediaKey.create(volume, MediaKind.IMAGE, 1).getOrNull())
        val known = trash(1, epoch, 345).copy(expiresAtSeconds = 999, generationAdded = 1)
        dao.commitExact(epoch, scope, fixture.volume(volume, epoch), null, key.kind, 1, known)
        dao.commitExact(epoch, scope, fixture.volume(volume, epoch), null, key.kind, 1, known.copy(trashedAtMillis = null))
        assertEquals(345L, reader.exact(key).getOrNull()!!.trashedAtMillis)
        dao.commitExact(epoch, scope, fixture.volume(volume, epoch), null, key.kind, 1, known.copy(trashedAtMillis = null, expiresAtSeconds = 1000))
        assertNull(reader.exact(key).getOrNull()!!.trashedAtMillis)
        dao.commitExact(epoch, scope, fixture.volume(volume, epoch), null, key.kind, 1, known)
        dao.insertStaging(listOf(row(1, trashed = true).copy(runId = "version", candidateAccessEpoch = epoch,
            expiresAtSeconds = 999, generationAdded = 1)))
        dao.commitVolumeReplacement("version", epoch, scope, fixture.volume(volume, epoch).copy(opaqueVersion = "v2"))
        assertNull(reader.exact(key).getOrNull()!!.trashedAtMillis)
    }

    @Test fun filenameSearchUsesUnicodeNormalizationAndEscapesWildcards() = runBlocking {
        fixture.publish(listOf(row(1, 100).copy(displayName = "ÉTÉ_100%.jpg", displayNameSearch = trashSearchName("ÉTÉ_100%.jpg"))))
        assertEquals(1, reader.observe("été_").first().getOrNull()!!.count)
        assertEquals(1, reader.observe("100%").first().getOrNull()!!.count)
        assertEquals(0, reader.observe("200%").first().getOrNull()!!.count)
    }

    @Test fun viewerWindowAndPagingRemainBoundedAndFencedAfterAccessLoss() = runBlocking {
        fixture.publish((1L..600).map { row(it, it * 100) })
        val position = TrashPosition(30000, requireNotNull(MediaKey.create(volume, MediaKind.IMAGE, 300).getOrNull()))
        val window = reader.window("", TimelineDirection.NEWEST_FIRST, position).getOrNull()!!
        assertEquals(300, window.ordinal)
        assertEquals(12, window.before.size)
        assertEquals(12, window.after.size)
        assertEquals(300L, window.current!!.key.mediaStoreId)
        val source = TrashPagingSource(fixture.database, "", TimelineDirection.NEWEST_FIRST)
        val page = source.load(PagingSource.LoadParams.Refresh(300, 60, false)) as PagingSource.LoadResult.Page
        assertEquals(60, page.data.size)
        assertEquals(300, page.data.first().globalOrdinal)
        source.invalidate()
        dao.gateAccess(MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED), false)
        assertNull(reader.exact(position.key).getOrNull())
        assertTrue(reader.window("", TimelineDirection.NEWEST_FIRST, position).isLeft())
    }

    @Test fun emptyCanonicalRefreshPreservesTrashRevisionAndOrderingUsesIndexes() = runBlocking {
        val epoch = fixture.publish(listOf(row(1, 100), row(2, trashed = true)))
        val revision = fixture.database.trashDao().revision()
        dao.commitCanonicalDelta("empty", epoch, scope, volumeFence = fixture.volume(volume, epoch),
            activeIds = mapOf(MediaKind.IMAGE to setOf(1L, 2L), MediaKind.VIDEO to emptySet()))
        dao.markTrashInitialized()
        assertEquals(revision, fixture.database.trashDao().revision())
        for (direction in TimelineDirection.entries) {
            val sql = "EXPLAIN QUERY PLAN SELECT m.*" + filteredTrash("") + trashOrder(direction) + " LIMIT 60"
            fixture.database.query(sql, emptyArray()).use { cursor ->
                while (cursor.moveToNext()) assertFalse(cursor.getString(3), cursor.getString(3).contains("TEMP B-TREE"))
            }
        }
    }

    private suspend fun page(direction: TimelineDirection): List<TrashItem> {
        val source = TrashPagingSource(fixture.database, "", direction)
        val result = source.load(PagingSource.LoadParams.Refresh(null, 60, false)) as PagingSource.LoadResult.Page
        source.invalidate()
        return result.data
    }
    private fun row(id: Long, at: Long? = null, trashed: Boolean = at != null) =
        fixture.staged(volume, MediaKind.IMAGE, id, id, id).copy(isTrashed = trashed, trashedAtMillis = at)
    private fun trash(id: Long, epoch: Long, at: Long?) = TrashItemEntity(volume, MediaKind.IMAGE, id,
        null, "$id", "image/jpeg", 1, 1, 0, id, id, 1, 1, epoch, null, null, at)
}
