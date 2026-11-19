package com.mudlej.mjgallery.library

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.TimelineSeekStatus
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import java.time.Instant
import java.time.ZoneOffset
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HiddenAlbumAgreementTest {
    private lateinit var database: LibraryDatabase
    private val rows = (1L..80L).map { row(VOLUME, PATHS[(it % PATHS.size).toInt()], it) } +
        (101L..130L).map { row(CARD, PATHS[(it % PATHS.size).toInt()], it) }

    @Before fun create(): Unit = runBlocking {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).build()
        val dao = database.libraryDao()
        val epoch = dao.beginScopeReplacement(FULL_ACCESS)
        dao.insertStaging(rows.map { it.copy(candidateAccessEpoch = epoch) })
        assertTrue(dao.publishSnapshot("rows", epoch, listOf(VOLUME, CARD).map {
            VolumeCheckpointEntity(it, "v1", 1, true, ReconcileState.READY, epoch)
        }))
        RoomTimelineReader(database, database.timelineDao()).prepareNavigation(TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"))
        val hidden = RoomHiddenMedia(database) {}
        hidden.hide(rows.filter { it.mediaStoreId in ONE_BY_ONE }.map { key(it) })
        HIDDEN_ALBUMS.forEach { hidden.hideAlbum(AlbumId(VOLUME, it)) }
    }

    @After fun close() = database.close()

    @Test fun pagesCountsOrdinalsAndDayCountsAgreeInEveryOrder(): Unit = runBlocking {
        val shown = rows.filter { it.mediaStoreId !in ONE_BY_ONE && !(it.volumeName == VOLUME && it.relativePath in HIDDEN_ALBUMS) }
        assertTrue(shown.size in 40..rows.size - 30)
        val revision = database.timelineDao().presentationSnapshot()!!.presentationRevision
        assertEquals(shown.size, database.libraryDao().timelineCount())
        assertEquals(shown.size, database.timelineDao().presentationSnapshot()!!.itemCount)
        val newest = database.timelineDao().newestRows(revision, LIMIT)
        assertEquals(shown.map { "${it.volumeName}/${it.mediaStoreId}" }.toSet(), newest.map { "${it.volumeName}/${it.mediaStoreId}" }.toSet())
        assertEquals(newest.reversed(), database.timelineDao().oldestRows(revision, LIMIT))
        newest.forEachIndexed { index, row ->
            assertEquals("taken ${row.mediaStoreId}", index, database.timelineDao().newestRowsBeforeCount(revision,
                descendingTimelineComponent(row.timelineInstant), descendingTimelineComponent(row.dateAdded), row.volumeName,
                row.kind, descendingTimelineComponent(row.mediaStoreId)))
        }
        for (direction in TimelineDirection.entries) {
            val ordered = OrderedMediaRows(database.orderedMediaDao(), MediaScope.TIMELINE, MediaSortField.DATE_ADDED, direction, revision)
            val listed = ordered.start(LIMIT)
            assertEquals("$direction", shown.size, listed.size)
            assertEquals("$direction", shown.size, ordered.count())
            listed.forEachIndexed { index, row -> assertEquals("$direction added ${row.media.key}", index, ordered.ordinal(row.position)) }
        }
        val days = shown.groupingBy { Instant.ofEpochMilli(it.timelineInstant).atZone(ZoneOffset.UTC).toLocalDate().toEpochDay() }.eachCount()
        assertEquals(TimelineSeekStatus.READY, database.timelineDao().dayState()!!.status)
        assertEquals(days.toSortedMap().toList(), database.timelineDao().dayRows().map { it.epochDay to it.itemCount })
        for (field in MediaSortField.entries) for (direction in TimelineDirection.entries) {
            for (path in PATHS.filterNotNull().filter { it.isNotEmpty() }) {
                val expected = shown.count { it.volumeName == VOLUME && it.relativePath == path }
                val content = AlbumContentRows(database.albumDao(), database.orderedMediaDao(), AlbumId(VOLUME, path), revision, direction, field)
                assertEquals("$field $direction $path", expected, content.count())
                assertEquals("$field $direction $path", expected, content.start(LIMIT).size)
            }
        }
    }

    private fun key(row: ReconcileStagingEntity) = MediaKey.create(row.volumeName, row.kind, row.mediaStoreId).getOrNull()!!

    private fun row(volume: String, path: String?, id: Long) = ReconcileStagingEntity(
        runId = "rows", volumeName = volume, kind = if (id % 2 == 0L) MediaKind.IMAGE else MediaKind.VIDEO, mediaStoreId = id,
        relativePath = path, displayName = "IMG_$id.jpg", mimeType = "image/jpeg", width = 1, height = 1, durationMillis = 0,
        timelineInstant = (id % 7) * 30 * 3_600_000L, dateAdded = id % 3, generationModified = 1, size = id * 10,
        candidateAccessEpoch = 0,
    )

    private companion object {
        const val VOLUME = "external_primary"
        const val CARD = "1234-5678"
        const val LIMIT = 1_000
        val HIDDEN_ALBUMS = listOf("Pictures/Private/", "Pictures/Private/Deep/")
        val PATHS = listOf("Pictures/Mix/", "Pictures/Private/", "DCIM/Camera/", "Pictures/Private/Deep/", null, "")
        val ONE_BY_ONE = setOf(7L, 8L, 13L, 14L, 20L, 27L, 104L, 111L)
    }
}
