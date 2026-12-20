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

    @Test fun aDenyThenRegrantKeepsKnownTrashDates(): Unit = runBlocking {
        val library = LibraryCoordinatorFixture()
        try {
            val trashed = com.mudlej.mjgallery.library.row(volume, MediaKind.IMAGE, 1).copy(isTrashed = true, expiresAtSeconds = 2_000_000_000L)
            library.mediaStore.rows = listOf(trashed)
            library.coordinator.refreshForTest()
            val epoch = library.database.libraryDao().accessState()!!.accessEpoch
            val checkpoint = library.database.libraryDao().checkpoint(volume)!!
            assertTrue(library.database.libraryDao().commitExact(epoch, scope, checkpoint, null, MediaKind.IMAGE, 1, trashed.toTrashItem(epoch, 456)))
            library.permission.scope = DENIED
            library.coordinator.refreshForTest()
            library.permission.scope = FULL
            library.coordinator.refreshForTest()
            val key = requireNotNull(MediaKey.create(volume, MediaKind.IMAGE, 1).getOrNull())
            assertEquals(456L, RoomTrashReader(library.database).exact(key).getOrNull()!!.trashedAtMillis)
        } finally { library.close() }
    }

    @Test fun staleActiveDeltaCannotUndoNewerTrashMoveOrSweepItOut() = runBlocking {
        val epoch = fixture.publish(listOf(row(1), row(2)))
        val fence = fixture.volume(volume, epoch)
        dao.insertStaging(listOf(row(1).copy(runId = "stale", candidateAccessEpoch = epoch, generationModified = 2)))
        val latest = trash(1, epoch, 123).copy(generationModified = 3)
        assertTrue(dao.commitExact(epoch, scope, fence.copy(durableGeneration = 3), null, MediaKind.IMAGE, 1, latest))
        val revision = fixture.database.trashDao().revision()
        assertTrue(dao.commitCanonicalDelta("stale", epoch, scope, volumeFence = fence.copy(durableGeneration = 2),
            activeIds = mapOf(MediaKind.IMAGE to setOf(2L))))
        assertEquals(listOf(2L), dao.mediaRowsForTest().map { it.mediaStoreId })
        assertEquals(latest, dao.trashItem(volume, MediaKind.IMAGE, 1))
        assertEquals(revision, fixture.database.trashDao().revision())
        assertEquals(listOf(1L), page(TimelineDirection.NEWEST_FIRST).map { it.media.key.mediaStoreId })
    }

    @Test fun tombstonesBlockStaleTrashUntilTheCanonicalFenceCatchesUp() = runBlocking {
        val epoch = fixture.publish(listOf(row(1, 123)))
        val fence = fixture.volume(volume, epoch)
        assertTrue(dao.commitExact(epoch, scope, fence.copy(durableGeneration = 3), null, MediaKind.IMAGE, 1))
        for (generation in listOf(2L, 3L)) {
            dao.insertStaging(listOf(row(1, 123).copy(runId = "delta", candidateAccessEpoch = epoch)))
            assertTrue(dao.commitCanonicalDelta("delta", epoch, scope, volumeFence = fence.copy(durableGeneration = generation),
                activeIds = mapOf(MediaKind.IMAGE to setOf(1L))))
            assertEquals(if (generation == 2L) 0 else 1, reader.observe().first().getOrNull()!!.count)
            fixture.database.query("SELECT COUNT(*) FROM exact_tombstone", emptyArray()).use {
                assertTrue(it.moveToFirst())
                assertEquals(if (generation == 2L) 1 else 0, it.getInt(0))
            }
        }
    }

    @Test fun authoritativeReplacementAndAccessEpochChangesClearTombstones() = runBlocking {
        var epoch = fixture.publish(listOf(row(1)))
        suspend fun remove() {
            assertTrue(dao.commitExact(epoch, scope, fixture.volume(volume, epoch).copy(durableGeneration = 9), null, MediaKind.IMAGE, 1))
        }
        fun assertTombstonesCleared() {
            fixture.database.query("SELECT COUNT(*) FROM exact_tombstone", emptyArray()).use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        }
        remove()
        assertTrue(dao.commitVolumeReplacement("empty", epoch, scope, fixture.volume(volume, epoch).copy(opaqueVersion = "v2")))
        assertTombstonesCleared()
        assertTrue(dao.commitExact(epoch, scope, fixture.volume(volume, epoch).copy(opaqueVersion = "v2", durableGeneration = 9),
            null, MediaKind.IMAGE, 1))
        epoch = dao.beginScopeReplacement(scope)
        assertTombstonesCleared()
        fixture.database.openHelper.writableDatabase.execSQL("INSERT INTO exact_tombstone VALUES (?, ?, ?, ?)",
            arrayOf<Any>(volume, "IMAGE", 1L, 9L))
        assertTrue(dao.commitEvaluatingVolume("empty", scope, fixture.volume(volume, epoch)))
        assertTombstonesCleared()
    }

    @Test fun filenameSearchFoldsAccentsCaseAndArabicAndTakesWildcardsLiterally() = runBlocking {
        val names = listOf("ÉTÉ_100%.jpg", "eteX1000.jpg", "İSTANBUL.jpg", "أحمد.jpg", "مدرسة.png")
        fixture.publish(names.mapIndexed { index, name -> row(index + 1L, 100L + index).copy(displayName = name, displayNameSearch = searchFold(name)) })
        suspend fun found(query: String) =
            reader.tiles(query, TrashSortField.DATE_DELETED, TimelineDirection.NEWEST_FIRST).getOrNull()!!.map { it.displayName }.toSet()
        assertEquals(setOf("ÉTÉ_100%.jpg", "eteX1000.jpg"), found("ete"))
        assertEquals(setOf("ÉTÉ_100%.jpg"), found("été_"))
        assertEquals(setOf("ÉTÉ_100%.jpg"), found("E_1"))
        assertEquals(setOf("ÉTÉ_100%.jpg"), found("100%"))
        assertEquals(emptySet<String>(), found("200%"))
        assertEquals(emptySet<String>(), found("%".repeat(2)))
        assertEquals(setOf("İSTANBUL.jpg"), found("istanbul"))
        assertEquals(setOf("İSTANBUL.jpg"), found("ISTANBUL"))
        assertEquals(setOf("أحمد.jpg"), found("احمد"))
        assertEquals(setOf("مدرسة.png"), found("مدرسه"))
        assertEquals(names.toSet(), found("  "))
        assertEquals(emptySet<String>(), found("ـ"))
        assertEquals(emptySet<String>(), found("\u064B"))
        assertEquals(emptySet<String>(), found(" \u0640 "))
        assertEquals(1, reader.observe(" Istanbul ").first().getOrNull()!!.count)
    }

    @Test fun aQueryThatFoldsToNothingShowsNothingSoEmptyTrashDeletesNothing() = runBlocking {
        fixture.publish((1L..3L).map { row(it, 100L + it) })
        val keys = (1L..3L).map { requireNotNull(MediaKey.create(volume, MediaKind.IMAGE, it).getOrNull()) }.toSet()
        for (query in listOf("\u0640", "\u064B", "\u0301", " \u0640\u064B ")) {
            assertTrue("$query tiles", reader.tiles(query, TrashSortField.DATE_DELETED, TimelineDirection.NEWEST_FIRST).getOrNull()!!.isEmpty())
            assertEquals("$query count", 0, reader.observe(query).first().getOrNull()!!.count)
            assertEquals("$query day", 0, reader.count(query, TrashDay(TrashSortField.DATE_DELETED, 0L, Long.MAX_VALUE)).getOrNull())
            assertTrue("$query selection", RoomMediaSelectionReader(fixture.database)
                .observe(MediaSelectionScope.Trash(query), keys).first().getOrNull()!!.isEmpty())
        }
        assertEquals(3, reader.tiles("  ", TrashSortField.DATE_DELETED, TimelineDirection.NEWEST_FIRST).getOrNull()!!.size)
        assertEquals(3, reader.observe(" ").first().getOrNull()!!.count)
    }

    @Test fun viewerWindowAndPagingRemainBoundedAndFencedAfterAccessLoss() = runBlocking {
        fixture.publish((1L..600).map { row(it, it * 100) })
        val position = TrashPosition(30000, requireNotNull(MediaKey.create(volume, MediaKind.IMAGE, 300).getOrNull()))
        val window = reader.window("", TrashSortField.DATE_DELETED, TimelineDirection.NEWEST_FIRST, position).getOrNull()!!
        assertEquals(300, window.ordinal)
        assertEquals(12, window.before.size)
        assertEquals(12, window.after.size)
        assertEquals(300L, window.current!!.key.mediaStoreId)
        val source = TrashPagingSource(fixture.database, "", TrashSortField.DATE_DELETED, TimelineDirection.NEWEST_FIRST)
        val page = source.load(PagingSource.LoadParams.Refresh(300, 60, false)) as PagingSource.LoadResult.Page
        assertEquals(60, page.data.size)
        assertEquals(300, page.data.first().globalOrdinal)
        source.invalidate()
        dao.gateAccess(MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED), false)
        assertNull(reader.exact(position.key).getOrNull())
        assertTrue(reader.window("", TrashSortField.DATE_DELETED, TimelineDirection.NEWEST_FIRST, position).isLeft())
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

    @Test fun narrowScopeReplacementKeepsUnscannedTrashDate() = runBlocking {
        val videoKey = requireNotNull(MediaKey.create(volume, MediaKind.VIDEO, 2).getOrNull())
        val video = fixture.staged(volume, MediaKind.VIDEO, 2, 2, 2).copy(isTrashed = true, trashedAtMillis = 456)
        fixture.publish(listOf(row(1), video))
        assertEquals(456L, reader.exact(videoKey).getOrNull()!!.trashedAtMillis)

        val imagesOnly = MediaAccessScope(MediaGrant.FULL, MediaGrant.DENIED)
        val narrowEpoch = dao.beginScopeReplacement(imagesOnly)
        val narrowRun = "images-$narrowEpoch"
        dao.insertStaging(listOf(fixture.staged(volume, MediaKind.IMAGE, 1, 1, 1)
            .copy(runId = narrowRun, candidateAccessEpoch = narrowEpoch)))
        assertTrue(dao.commitEvaluatingVolume(narrowRun, imagesOnly, fixture.volume(volume, narrowEpoch)))
        assertTrue(dao.finishEvaluatingSnapshot(narrowEpoch, listOf(fixture.volume(volume, narrowEpoch))))
        assertEquals(456L, dao.trashItem(volume, MediaKind.VIDEO, 2)?.trashedAtMillis)

        val fullEpoch = dao.beginScopeReplacement(scope)
        val fullRun = "full-$fullEpoch"
        dao.insertStaging(listOf(
            fixture.staged(volume, MediaKind.IMAGE, 1, 1, 1)
                .copy(runId = fullRun, candidateAccessEpoch = fullEpoch),
            fixture.staged(volume, MediaKind.VIDEO, 2, 2, 2)
                .copy(runId = fullRun, candidateAccessEpoch = fullEpoch, isTrashed = true),
        ))
        assertTrue(dao.commitEvaluatingVolume(fullRun, scope, fixture.volume(volume, fullEpoch)))
        assertTrue(dao.finishEvaluatingSnapshot(fullEpoch, listOf(fixture.volume(volume, fullEpoch))))
        assertEquals(456L, reader.exact(videoKey).getOrNull()?.trashedAtMillis)
    }

    @Test fun canonicalDeltaHiddenOnlyKeepsRevisionAndVisibleChangeAdvancesOnce() = runBlocking {
        val epoch = fixture.publish(listOf(
            fixture.staged(volume, MediaKind.IMAGE, 1, 1, 1).copy(relativePath = "Pictures/Camera/"),
            fixture.staged(volume, MediaKind.IMAGE, 9, 9, 9).copy(relativePath = "Pictures/Private/"),
        ))
        fixture.database.openHelper.writableDatabase.execSQL(
            "INSERT INTO hidden_album VALUES ('$volume', 'Pictures/Private/', 1)")
        val hiddenRevision = dao.accessState()!!.presentationRevision
        dao.insertStaging(listOf(
            fixture.staged(volume, MediaKind.IMAGE, 2, 2, 2)
                .copy(runId = "hidden", candidateAccessEpoch = epoch, relativePath = "Pictures/Private/"),
        ))
        assertTrue(dao.commitCanonicalDelta("hidden", epoch, scope, volumeFence = fixture.volume(volume, epoch),
            activeIds = mapOf(MediaKind.IMAGE to setOf(1L, 2L, 9L), MediaKind.VIDEO to emptySet())))
        assertEquals(setOf(1L, 2L, 9L), dao.mediaRowsForTest().map { it.mediaStoreId }.toSet())
        assertEquals(hiddenRevision, dao.accessState()!!.presentationRevision)

        dao.insertStaging(listOf(
            fixture.staged(volume, MediaKind.IMAGE, 3, 3, 3)
                .copy(runId = "visible", candidateAccessEpoch = epoch, relativePath = "Pictures/Camera/"),
        ))
        assertTrue(dao.commitCanonicalDelta("visible", epoch, scope, volumeFence = fixture.volume(volume, epoch),
            activeIds = mapOf(MediaKind.IMAGE to setOf(1L, 2L, 3L, 9L), MediaKind.VIDEO to emptySet())))
        assertEquals(hiddenRevision + 1, dao.accessState()!!.presentationRevision)
    }

    @Test fun canonicalTrashSweepAdvancesRevisionOnceForSeveralDeletedRows() = runBlocking {
        val epoch = fixture.publish(listOf(row(1), row(2, 200), row(3, 300), row(4, 400)))
        val revision = requireNotNull(fixture.database.trashDao().revision())
        dao.insertStaging(listOf(row(1).copy(runId = "sweep", candidateAccessEpoch = epoch)))
        assertTrue(dao.commitCanonicalDelta("sweep", epoch, scope, volumeFence = fixture.volume(volume, epoch),
            activeIds = mapOf(MediaKind.IMAGE to setOf(1L), MediaKind.VIDEO to emptySet())))
        assertEquals(revision + 1, requireNotNull(fixture.database.trashDao().revision()))
    }

    private suspend fun page(direction: TimelineDirection): List<TrashItem> {
        val source = TrashPagingSource(fixture.database, "", TrashSortField.DATE_DELETED, direction)
        val result = source.load(PagingSource.LoadParams.Refresh(null, 60, false)) as PagingSource.LoadResult.Page
        source.invalidate()
        return result.data
    }
    private fun row(id: Long, at: Long? = null, trashed: Boolean = at != null) =
        fixture.staged(volume, MediaKind.IMAGE, id, id, id).copy(isTrashed = trashed, trashedAtMillis = at)
    private fun trash(id: Long, epoch: Long, at: Long?) = TrashItemEntity(volume, MediaKind.IMAGE, id,
        null, "$id", "image/jpeg", 1, 1, 0, id, id, 1, 1, epoch, null, null, at)
}
