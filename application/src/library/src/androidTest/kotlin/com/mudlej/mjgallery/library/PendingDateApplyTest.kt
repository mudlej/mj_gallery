package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TIMELINE_DATE_RULE_VERSION
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import androidx.sqlite.db.SimpleSQLiteQuery
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import com.mudlej.mjgallery.library.db.DateRuleStateEntity
import com.mudlej.mjgallery.library.db.EFFECTIVE
import com.mudlej.mjgallery.library.db.INDEXED_DATES
import com.mudlej.mjgallery.library.db.MOVE_PENDING
import com.mudlej.mjgallery.library.db.IndexedDate
import com.mudlej.mjgallery.library.db.PendingDateEntity
import com.mudlej.mjgallery.library.db.TimelineSeekStatus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingDateApplyTest {
    private val volume = "external_primary"
    private val camera = "DCIM/Camera/"
    private val day = 86_400_000L
    private val moved = 5 * day + 10

    @Test fun collectingChangesNothingAndOneApplyMovesTheInstantDayCountsAlbumCoverAndFolderOrder() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val epoch = fixture.publishCamera()
            val store = RoomCaptureDateStore(fixture.database)
            val before = requireNotNull(fixture.timeline.presentationSnapshot())
            val media = fixture.publication.mediaRowsForTest()

            store.save(listOf(cache(2, moved)), listOf(pending(2, moved), pending(3, 3_000)))
            assertEquals(before, fixture.timeline.presentationSnapshot())
            assertEquals(media, fixture.publication.mediaRowsForTest())
            assertTrue(store.hasPending())
            assertEquals(1, store.visiblePendingCount(epoch))
            assertEquals(mapOf(2L to IndexedDate(2, 2_000, 1)), store.indexed(volume, MediaKind.IMAGE, epoch, listOf(2L, 99L)))

            assertTrue(store.applyPending(epoch))

            val rows = fixture.publication.mediaRowsForTest()
            assertEquals(listOf(2L, 3L, 1L), rows.map { it.mediaStoreId })
            assertEquals(moved, rows.first().timelineInstant)
            assertEquals(Long.MAX_VALUE - moved, rows.first().timelineSortInstant)
            val after = requireNotNull(fixture.timeline.presentationSnapshot())
            assertEquals(before.presentationRevision + 1, after.presentationRevision)
            assertEquals(3, after.itemCount)
            val dayState = requireNotNull(fixture.timeline.dayState())
            assertEquals(TimelineSeekStatus.READY, dayState.status)
            assertEquals(after.presentationRevision, dayState.presentationRevision)
            assertEquals(mapOf(0L to 2, 5L to 1), fixture.timeline.dayRows().associate { it.epochDay to it.itemCount })
            val album = fixture.database.albumDao().catalogStart(after.presentationRevision, 10).single()
            assertEquals(3, album.itemCount)
            assertEquals(2L, album.coverMediaStoreId)
            assertEquals(Long.MAX_VALUE - moved, fixture.membershipSortInstant(2))
            assertEquals(1, fixture.scalar("SELECT triggersEnabled FROM collection_projection_control"))
            assertFalse(store.hasPending())
            assertEquals(0, store.visiblePendingCount(epoch))
            assertEquals(mapOf(2L to cache(2, moved)), store.cached(volume, null))

            assertFalse(store.applyPending(epoch))
            assertEquals(after, fixture.timeline.presentationSnapshot())
        } finally { fixture.close() }
    }

    @Test fun staleGenerationUnchangedInstantAndUnknownRowsChangeNothingAndAWrongEpochKeepsTheList() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val epoch = fixture.publishCamera()
            val store = RoomCaptureDateStore(fixture.database)
            val before = requireNotNull(fixture.timeline.presentationSnapshot())
            val dayState = requireNotNull(fixture.timeline.dayState())
            val media = fixture.publication.mediaRowsForTest()
            val albums = fixture.database.albumDao().catalogStart(before.presentationRevision, 10)

            store.save(emptyList(), listOf(pending(1, moved, generation = 2), pending(2, 2_000), pending(99, moved)))
            assertEquals(0, store.visiblePendingCount(epoch))
            assertFalse(store.applyPending(epoch + 1))
            assertTrue(store.hasPending())
            assertFalse(store.applyPending(epoch))
            assertFalse(store.hasPending())

            assertEquals(before, fixture.timeline.presentationSnapshot())
            assertEquals(dayState, fixture.timeline.dayState())
            assertEquals(media, fixture.publication.mediaRowsForTest())
            assertEquals(albums, fixture.database.albumDao().catalogStart(before.presentationRevision, 10))
            assertEquals(1, fixture.scalar("SELECT triggersEnabled FROM collection_projection_control"))

            store.save(listOf(cache(2, moved)), emptyList())
            store.prune(volume, listOf(2L))
            assertTrue(store.cached(volume, null).isEmpty())
            assertEquals(null, store.passState(volume))
            val pass = DateRuleStateEntity(volume, TIMELINE_DATE_RULE_VERSION, 7, epoch, "v1", MediaGrant.FULL)
            store.savePass(pass)
            assertEquals(pass, store.passState(volume))
        } finally { fixture.close() }
    }

    @Test fun aHiddenRowMovesWithoutChangingVisibleDayCounts() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val epoch = fixture.publishCamera()
            RoomHiddenMedia(fixture.database) {}.hide(listOf(key(volume, MediaKind.IMAGE, 2)))
            assertEquals(mapOf(0L to 2), fixture.timeline.dayRows().associate { it.epochDay to it.itemCount })
            val store = RoomCaptureDateStore(fixture.database)
            store.save(emptyList(), listOf(pending(2, moved)))

            assertEquals("a hidden item is not offered", 0, store.visiblePendingCount(epoch))
            assertEquals(1, fixture.database.captureDateDao().pendingCount(epoch))
            assertTrue(store.applyPending(epoch))

            assertEquals(TimelineSeekStatus.READY, requireNotNull(fixture.timeline.dayState()).status)
            assertEquals(mapOf(0L to 2), fixture.timeline.dayRows().associate { it.epochDay to it.itemCount })
            assertEquals(moved, fixture.publication.mediaRowsForTest().first { it.mediaStoreId == 2L }.timelineInstant)
            val revision = requireNotNull(fixture.timeline.presentationSnapshot()).presentationRevision
            assertEquals(2, fixture.database.albumDao().catalogStart(revision, 10).single().itemCount)
        } finally { fixture.close() }
    }

    @Test fun aSyncCommitLeavesUnchangedRowsUntouched() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val epoch = fixture.publishCamera()
            val db = fixture.database.openHelper.writableDatabase
            db.execSQL("CREATE TABLE touched (id INTEGER)")
            db.execSQL("CREATE TRIGGER count_touched AFTER UPDATE ON media_item BEGIN INSERT INTO touched VALUES (NEW.mediaStoreId); END")
            fixture.publication.insertStaging((1L..3L).map { id ->
                fixture.staged(volume, MediaKind.IMAGE, id, if (id == 3L) moved else id * 1_000, id)
                    .copy(relativePath = camera, runId = "delta", candidateAccessEpoch = epoch)
            })

            assertTrue(fixture.publication.commitCanonicalDelta(
                runId = "delta", expectedEpoch = epoch, expectedScope = FULL_ACCESS,
                volumeFence = fixture.volume(volume, epoch), activeIds = mapOf(MediaKind.IMAGE to setOf(1L, 2L, 3L)),
            ))

            assertEquals(1, fixture.scalar("SELECT COUNT(*) FROM touched"))
            assertEquals(3, fixture.scalar("SELECT id FROM touched"))
            assertEquals(moved, fixture.publication.mediaRowsForTest().first { it.mediaStoreId == 3L }.timelineInstant)
        } finally { fixture.close() }
    }

    @Test fun aSyncStagedWhileACorrectionWaitedKeepsTheAppliedDate() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val epoch = fixture.publishCamera()
            val store = RoomCaptureDateStore(fixture.database)
            store.save(listOf(cache(2, moved)), listOf(pending(2, moved)))
            fixture.publication.insertStaging(listOf(fixture.staged(volume, MediaKind.IMAGE, 2, 2_000, 2)
                .copy(relativePath = camera, runId = "delta", candidateAccessEpoch = epoch)))

            assertTrue(store.applyPending(epoch))
            assertTrue(fixture.publication.commitCanonicalDelta(
                runId = "delta", expectedEpoch = epoch, expectedScope = FULL_ACCESS,
                volumeFence = fixture.volume(volume, epoch), activeIds = mapOf(MediaKind.IMAGE to setOf(1L, 2L, 3L)),
            ))

            assertEquals(moved, fixture.publication.mediaRowsForTest().first { it.mediaStoreId == 2L }.timelineInstant)
            assertEquals(mapOf(0L to 2, 5L to 1), fixture.timeline.dayRows().filter { it.itemCount > 0 }.associate { it.epochDay to it.itemCount })
            val day = requireNotNull(fixture.timeline.dayState())
            assertEquals(TimelineSeekStatus.READY, day.status)
            assertEquals(requireNotNull(fixture.timeline.presentationSnapshot()).presentationRevision, day.presentationRevision)
        } finally { fixture.close() }
    }

    @Test fun aCompletePassKeepsTheCachedDateOfATrashedImage() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val epoch = fixture.publishCamera()
            val store = RoomCaptureDateStore(fixture.database)
            store.save(listOf(cache(2, moved), cache(3, moved)), emptyList())
            fixture.database.openHelper.writableDatabase.execSQL(
                """
                INSERT INTO trash_item (volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                    durationMillis, timelineInstant, dateAdded, generationModified, size, accessEpoch, generationAdded,
                    expiresAtSeconds, trashedAtMillis, displayNameSearch, displayNameTurkic, dateUnknown)
                VALUES ('$volume', 'IMAGE', 2, '$camera', '2', 'image/jpeg', 1, 1, 0, 2000, 2, 1, 1, $epoch, 1, NULL, 5, '2', '2', 0)
                """.trimIndent(),
            )

            store.prune(volume, listOf(2L, 3L))

            assertEquals(mapOf(2L to cache(2, moved)), store.cached(volume, null))
        } finally { fixture.close() }
    }

    @Test fun pendingDateQueriesReadOnlyThePendingRows() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            fixture.publishCamera()
            val count = fixture.plan("SELECT COUNT(*) $EFFECTIVE", 1L)
            assertTrue(count.toString(), Regex("^SCAN (TABLE pending_date AS )?p\\b").containsMatchIn(count.first()))
            assertTrue(count.toString(), count.any { Regex("^SEARCH (TABLE media_item AS )?m\\b").containsMatchIn(it) && it.contains("sqlite_autoindex_media_item_1") })
            val indexed = fixture.plan(INDEXED_DATES.replace("(:ids)", "(?, ?, ?)").replace(":volume", "?").replace(":kind", "?")
                .replace(":epoch", "?"), volume, "IMAGE", 1L, 1L, 2L, 3L)
            assertTrue(indexed.toString(), indexed.single().contains("sqlite_autoindex_media_item_1"))
            val move = fixture.plan(MOVE_PENDING.replace(":epoch", "?"), 1L)
            assertTrue(move.toString(), move.first().contains("media_item") && move.first().contains("sqlite_autoindex_media_item_1"))
            assertTrue(move.toString(), move.none { it.startsWith("SCAN") && it.contains("media_item") })
        } finally { fixture.close() }
    }

    private fun TimelineReaderRoomFixture.plan(sql: String, vararg arguments: Any): List<String> =
        database.openHelper.readableDatabase.query(SimpleSQLiteQuery("EXPLAIN QUERY PLAN ${sql.replace(":epoch", "?")}", arguments))
            .use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("detail"))) } }

    private suspend fun TimelineReaderRoomFixture.publishCamera(): Long {
        val epoch = publish((1L..3L).map { id -> staged(volume, MediaKind.IMAGE, id, id * 1_000, id).copy(relativePath = camera) })
        val reader = RoomTimelineReader(database, timeline)
        requireNotNull(reader.prepareNavigation(TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")).getOrNull())
        assertEquals(TimelineSeekStatus.READY, requireNotNull(timeline.dayState()).status)
        return epoch
    }

    private fun TimelineReaderRoomFixture.scalar(sql: String): Int =
        database.openHelper.readableDatabase.query(sql).use { it.moveToFirst(); it.getInt(0) }

    private fun TimelineReaderRoomFixture.membershipSortInstant(id: Long): Long = database.openHelper.readableDatabase.query(
        "SELECT timelineSortInstant FROM folder_membership WHERE mediaStoreId = $id AND direct = 1",
    ).use { it.moveToFirst(); it.getLong(0) }

    private fun pending(id: Long, instant: Long, generation: Long = 1) =
        PendingDateEntity(volume, MediaKind.IMAGE, id, generation, instant)

    private fun cache(id: Long, instant: Long?) = CaptureDateEntity(volume, MediaKind.IMAGE, id, 77, 1, instant, false)
}
