package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.MediaItemEntity
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.TimelineSeekStatus
import com.mudlej.mjgallery.library.db.publishMissingFolderSortKeys
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenBulkEquivalenceTest {
    private val primary = "external_primary"
    private val card = "1234-5678"
    private val day = 86_400_000L

    @Test fun perRowAndBulkHideAndUnhideLeaveTheSameLibrary(): Unit = runBlocking {
        val perRow = Library(Int.MAX_VALUE)
        val bulk = Library(0)
        try {
            val keys = rows().associateBy({ it.mediaStoreId }, { key(it.volumeName, it.kind, it.mediaStoreId) })
            val emptied = (40L..43L).map(keys::getValue)
            val covers = perRow.rows("SELECT coverMediaStoreId FROM album_aggregate WHERE relativePath != 'Pictures/Empty/'")
                .map { keys.getValue(it.toLong()) }
            assertEquals(7, covers.size)
            val spread = keys.filterKeys { it % 3 == 0L && it !in 40L..43L }.values.toList()
            val hide = emptied + covers + spread + key(primary, MediaKind.IMAGE, 9_999) + covers.first()
            perRow.assertSameAs(bulk, "seeded")
            val coverBefore = perRow.rows("SELECT coverMediaStoreId FROM album_aggregate WHERE relativePath = 'DCIM/Camera/' AND volumeName = '$primary'")

            assertEquals(perRow.hidden.hide(hide), bulk.hidden.hide(hide))
            perRow.assertSameAs(bulk, "after hide")
            assertEquals(0, perRow.count("album_aggregate WHERE relativePath = 'Pictures/Empty/'"))
            assertEquals(0, perRow.count("folder_node WHERE relativePath = 'Pictures/Empty/'"))
            assertNotEquals(coverBefore, perRow.rows("SELECT coverMediaStoreId FROM album_aggregate WHERE relativePath = 'DCIM/Camera/' AND volumeName = '$primary'"))
            assertEquals(TimelineSeekStatus.READY, bulk.database.timelineDao().dayState()!!.status)

            val unhide = emptied.take(2) + covers.drop(1) + spread.filterIndexed { index, _ -> index % 2 == 0 } +
                keys.getValue(2L) + key(primary, MediaKind.IMAGE, GONE) + key(card, MediaKind.VIDEO, STALE) +
                key(card, MediaKind.VIDEO, STILL_STALE) +
                key(primary, MediaKind.VIDEO, 9_998)
            assertEquals(perRow.hidden.unhide(unhide), bulk.hidden.unhide(unhide))
            perRow.assertSameAs(bulk, "after unhide")
            assertEquals(1, perRow.count("album_aggregate WHERE relativePath = 'Pictures/Empty/'"))
            perRow.settleDays()
            bulk.settleDays()

            perRow.commitNewPhoto(500)
            bulk.commitNewPhoto(500)
            perRow.assertSameAs(bulk, "after a new photo")
            assertEquals(1, bulk.count("folder_membership WHERE mediaStoreId = 500 AND direct = 1"))

            val rest = keys.values.filter { it.mediaStoreId % 2 == 1L }
            assertEquals(perRow.hidden.hide(rest), bulk.hidden.hide(rest))
            perRow.assertSameAs(bulk, "after a second hide")
            assertEquals(TimelineSeekStatus.READY, bulk.database.timelineDao().dayState()!!.status)
            assertEquals(perRow.hidden.unhide(keys.values), bulk.hidden.unhide(keys.values))
            perRow.assertSameAs(bulk, "after unhiding everything")
            assertEquals(TimelineSeekStatus.READY, bulk.database.timelineDao().dayState()!!.status)
            assertEquals(0, bulk.count("hidden_item"))
        } finally {
            perRow.close()
            bulk.close()
        }
    }

    @Test fun nothingToHideOrUnhideLeavesTheRevisionAndTriggersAlone(): Unit = runBlocking {
        val bulk = Library(0)
        try {
            val revision = bulk.database.timelineDao().presentationSnapshot()!!.presentationRevision
            assertEquals(0, bulk.hidden.hide(listOf(key(primary, MediaKind.IMAGE, 9_999))))
            assertEquals(0, bulk.hidden.unhide(listOf(key(primary, MediaKind.IMAGE, 1))))
            assertEquals(revision, bulk.database.timelineDao().presentationSnapshot()!!.presentationRevision)
            assertEquals(1, bulk.count("collection_projection_control WHERE triggersEnabled = 1"))
        } finally { bulk.close() }
    }

    @Test fun hidingAnAlreadyHiddenItemChangesNothingInEitherPath(): Unit = runBlocking {
        for (threshold in listOf(Int.MAX_VALUE, 0)) {
            val library = Library(threshold)
            try {
                val first = key(primary, MediaKind.IMAGE, 1)
                val second = key(primary, MediaKind.IMAGE, 2)
                val newcomer = key(card, MediaKind.IMAGE, 50)
                assertEquals(2, library.hidden.hide(listOf(first, second)))
                library.database.openHelper.writableDatabase.execSQL("UPDATE hidden_item SET hiddenAtMillis = 42")
                val before = library.revision()
                assertEquals(0, library.hidden.hide(listOf(first)))
                assertEquals(before, library.revision())
                assertEquals(42L, library.hiddenAt(1))
                assertEquals(emptyList<MediaKey>(), library.hidden.hideChanged(listOf(first)))
                assertEquals(before, library.revision())
                assertEquals(42L, library.hiddenAt(1))
                assertEquals(listOf(newcomer), library.hidden.hideChanged(listOf(first, newcomer)))
                assertEquals(42L, library.hiddenAt(1))
                assertTrue(library.revision() > before)
                assertTrue(library.hiddenAt(50) != null)
                val afterNew = library.revision()
                assertEquals(0, library.hidden.hide(listOf(first, second, newcomer)))
                assertEquals(afterNew, library.revision())
                assertEquals(42L, library.hiddenAt(1))
            } finally { library.close() }
        }
    }

    private inner class Library(threshold: Int) {
        val fixture = TimelineReaderRoomFixture()
        val database = fixture.database
        val hidden = RoomHiddenMedia(database, threshold) {}
        private val epoch: Long

        init {
            epoch = runBlocking { fixture.publish(rows()) }
            database.openHelper.writableDatabase.apply {
                execSQL("INSERT INTO hidden_item VALUES ('$primary', 'IMAGE', $GONE, 7, 1)")
                execSQL("INSERT INTO hidden_item VALUES ('$card', 'VIDEO', $STALE, 1, 1)")
                execSQL("INSERT INTO hidden_item VALUES ('$card', 'VIDEO', $STILL_STALE, 1, 1)")
            }
            runBlocking { settleDays() }
        }

        suspend fun settleDays() {
            RoomTimelineReader(database, database.timelineDao())
                .prepareNavigation(TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")).getOrNull()!!
            assertEquals(TimelineSeekStatus.READY, database.timelineDao().dayState()!!.status)
        }

        fun close() = fixture.close()

        suspend fun commitNewPhoto(id: Long) {
            assertTrue(database.libraryDao().commitExact(epoch, FULL_ACCESS, fixture.volume(primary, epoch),
                MediaItemEntity(primary, MediaKind.IMAGE, id, "DCIM/Camera/", "IMG_$id.jpg", "image/jpeg", 1, 1, 0,
                    9 * day + id, id, 1, 1, epoch),
                MediaKind.IMAGE, id))
        }

        suspend fun revision() = database.timelineDao().presentationSnapshot()!!.presentationRevision

        fun hiddenAt(id: Long): Long? = database.query("SELECT hiddenAtMillis FROM hidden_item WHERE mediaStoreId = $id", emptyArray()).use {
            if (it.moveToFirst()) it.getLong(0) else null
        }

        suspend fun assertSameAs(other: Library, step: String) {
            database.libraryDao().publishMissingFolderSortKeys()
            other.database.libraryDao().publishMissingFolderSortKeys()
            STATE.forEach { sql -> assertEquals("$step: $sql", rows(sql), other.rows(sql)) }
            val snapshot = database.timelineDao().presentationSnapshot()!!
            assertEquals(step, snapshot, other.database.timelineDao().presentationSnapshot())
            assertEquals(step, snapshot.itemCount, other.database.libraryDao().timelineCount())
            assertEquals(step, database.timelineDao().dayState(), other.database.timelineDao().dayState())
            assertEquals(step, database.timelineDao().dayRows(), other.database.timelineDao().dayRows())
            assertEquals(step, 1, other.count("collection_projection_control WHERE triggersEnabled = 1"))
            assertEquals(step, 1, count("collection_projection_control WHERE triggersEnabled = 1"))
        }

        fun count(from: String) = database.query("SELECT COUNT(*) FROM $from", emptyArray()).use { it.moveToFirst(); it.getInt(0) }

        fun rows(sql: String): List<String> = database.query(sql, emptyArray()).use { cursor ->
            buildList { while (cursor.moveToNext()) add((0 until cursor.columnCount).joinToString { cursor.getString(it) ?: "null" }) }
        }
    }

    private fun rows(): List<ReconcileStagingEntity> = buildList {
        fun add(volume: String, kind: MediaKind, ids: LongRange, path: String?) = ids.forEach { id ->
            add(stagedRow(volume, kind, id, path))
        }
        add(primary, MediaKind.IMAGE, 1L..20L, "DCIM/Camera/")
        add(primary, MediaKind.VIDEO, 21L..26L, "DCIM/Camera/")
        add(primary, MediaKind.IMAGE, 27L..32L, "Pictures/Screenshots/")
        add(primary, MediaKind.IMAGE, 33L..39L, "Pictures/Trips/2024/Rome/")
        add(primary, MediaKind.IMAGE, 40L..43L, "Pictures/Empty/")
        add(primary, MediaKind.IMAGE, 44L..46L, null)
        add(card, MediaKind.IMAGE, 50L..60L, "DCIM/Camera/")
        add(card, MediaKind.VIDEO, 61L..70L, "Movies/Clips/")
        add(card, MediaKind.VIDEO, STALE..STALE, "Movies/")
        add(card, MediaKind.IMAGE, 71L..75L, "Pictures/Trips/2024/")
    }

    private fun stagedRow(volume: String, kind: MediaKind, id: Long, path: String?) = ReconcileStagingEntity(
        runId = "fixture", volumeName = volume, kind = kind, mediaStoreId = id, relativePath = path,
        displayName = "$id", mimeType = if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4",
        width = 1, height = 1, durationMillis = 0, timelineInstant = (id % 7) * day + id * 60_000,
        dateAdded = id + 100, generationModified = 1, size = 1, candidateAccessEpoch = 0,
    )

    private fun key(volume: String, kind: MediaKind, id: Long) = requireNotNull(MediaKey.create(volume, kind, id).getOrNull())

    private companion object {
        const val GONE = 8_888L
        const val STALE = 76L
        const val STILL_STALE = 61L
        val STATE = listOf(
            "SELECT volumeName, kind, mediaStoreId, dateAdded FROM hidden_item ORDER BY 1, 2, 3",
            "SELECT * FROM album_aggregate ORDER BY volumeName, relativePath",
            "SELECT * FROM folder_node ORDER BY volumeName, relativePath",
            "SELECT * FROM folder_membership ORDER BY folderVolumeName, folderRelativePath, kind, mediaStoreId",
            "SELECT volumeName, relativePath, parentPath, hex(englishKey), hex(arabicKey), keysReady, keyVersion " +
                "FROM folder_sort_key ORDER BY volumeName, relativePath",
            "SELECT triggersEnabled, sortKeyVersion FROM collection_projection_control",
            "SELECT * FROM timeline_day_aggregate ORDER BY epochDay",
            "SELECT * FROM timeline_day_state",
            "SELECT * FROM timeline_seek_state",
            "SELECT * FROM access_state",
            "SELECT * FROM trash_state",
            "SELECT * FROM media_item ORDER BY volumeName, kind, mediaStoreId",
        )
    }
}
