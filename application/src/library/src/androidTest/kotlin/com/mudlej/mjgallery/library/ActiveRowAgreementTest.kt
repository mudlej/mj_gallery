package com.mudlej.mjgallery.library

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.searchFold
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ActiveRowAgreementTest {
    private lateinit var database: LibraryDatabase
    private val rows = (1L..60L).map { row(VOLUME, MIX, it) } + (61L..64L).map { row(VOLUME, "", it) } +
        (65L..68L).map { row(VOLUME, null, it) } + (101L..110L).map { row(CARD, MIX, it) }
    private val orders = MediaSortField.entries.flatMap { field -> TimelineDirection.entries.map { field to it } }

    @Before fun create(): Unit = runBlocking {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).build()
        val dao = database.libraryDao()
        val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
        dao.insertStaging(rows.map { it.copy(candidateAccessEpoch = epoch) })
        assertTrue(dao.publishSnapshot("rows", epoch, listOf(VOLUME, CARD).map {
            VolumeCheckpointEntity(it, "v1", 1, true, ReconcileState.READY, epoch)
        }))
        val keys = rows.filter { it.mediaStoreId in HIDDEN }.map { MediaKey.create(it.volumeName, it.kind, it.mediaStoreId).getOrNull()!! }
        assertEquals(HIDDEN.size, RoomHiddenMedia(database) {}.hide(keys))
        database.openHelper.writableDatabase.execSQL("UPDATE volume_checkpoint SET mounted = 0 WHERE volumeName = '$CARD'")
    }

    @After fun close() = database.close()

    @Test fun everyCopyOfTheActiveRuleCountsWhatItLists(): Unit = runBlocking {
        assertAgreement(videos = true)
        database.openHelper.writableDatabase.execSQL("UPDATE access_state SET videoGrant = 'DENIED'")
        assertAgreement(videos = false)
    }

    private suspend fun assertAgreement(videos: Boolean) {
        val revision = database.albumDao().presentationSnapshot()!!.presentationRevision
        fun active(path: (String?) -> Boolean) = rows.count {
            it.volumeName == VOLUME && path(it.relativePath) && it.mediaStoreId !in HIDDEN && (videos || it.kind == MediaKind.IMAGE)
        }
        val album = active { it == MIX }
        val root = active { it.isNullOrEmpty() }
        val timeline = active { true }
        val state = if (videos) "full" else "images only"
        assertEquals(state, album, database.albumDao().contentCount(revision, VOLUME, MIX))
        assertEquals(state, album, database.albumDao().contentStart(revision, VOLUME, MIX, LIMIT).size)
        assertEquals(state, album, database.albumDao().contentCountBefore(revision, VOLUME, MIX, Long.MAX_VALUE, Long.MAX_VALUE,
            MediaKind.VIDEO, Long.MAX_VALUE))
        assertEquals(state, timeline, database.libraryDao().timelineCount())
        assertEquals(state, timeline, database.timelineDao().newestRows(revision, LIMIT).size)
        assertEquals(state, timeline, database.timelineDao().oldestRows(revision, LIMIT).size)
        assertEquals(state, timeline, database.timelineDao().newestRowsBeforeCount(revision, Long.MAX_VALUE, Long.MAX_VALUE,
            "~", MediaKind.VIDEO, Long.MAX_VALUE))
        for ((field, direction) in orders) {
            val name = "$state $field $direction"
            val content = AlbumContentRows(database.albumDao(), database.orderedMediaDao(), AlbumId(VOLUME, MIX), revision,
                direction, field)
            assertEquals(name, album, content.count())
            assertEquals(name, album, content.start(LIMIT).size)
            for ((scope, size) in listOf(MediaScope(VOLUME, MIX) to album, MediaScope(VOLUME, "", folderRoot = true) to root)) {
                val ordered = OrderedMediaRows(database.orderedMediaDao(), scope, field, direction, revision)
                assertEquals("$name ${scope.relativePath}", size, ordered.count())
                assertEquals("$name ${scope.relativePath}", size, ordered.start(LIMIT).size)
                assertEquals("$name ${scope.relativePath}", size, ordered.end(LIMIT).size)
            }
        }
        val search = SearchRows(database.searchDao(), revision, searchFold("IMG_"))
        assertEquals("$state search", timeline, search.count())
        val found = search.start(LIMIT)
        assertEquals("$state search", timeline, found.size)
        assertEquals("$state search", timeline - 1, search.ordinal(found.last().position))
        assertEquals("$state search", found.map { it.media.key },
            database.timelineDao().newestRows(revision, LIMIT).map { it.media().key })
        for (direction in TimelineDirection.entries) {
            val ordered = OrderedMediaRows(database.orderedMediaDao(), MediaScope.TIMELINE, MediaSortField.DATE_ADDED, direction, revision)
            assertEquals("$state $direction", timeline, ordered.count())
            assertEquals("$state $direction", timeline, ordered.start(LIMIT).size)
        }
    }

    private fun row(volume: String, path: String?, id: Long) = ReconcileStagingEntity(
        runId = "rows", volumeName = volume, kind = if (id % 2 == 0L) MediaKind.IMAGE else MediaKind.VIDEO, mediaStoreId = id,
        relativePath = path, displayName = "IMG_$id.jpg", mimeType = "image/jpeg", width = 1, height = 1, durationMillis = 0,
        timelineInstant = (id % 7) * 3_600_000L, dateAdded = (id % 5) * 86_400L + id, generationModified = 1, size = id * 10,
        candidateAccessEpoch = 0,
    )

    private companion object {
        const val VOLUME = "external_primary"
        const val CARD = "1234-5678"
        const val MIX = "Pictures/Mix/"
        const val LIMIT = 1_000
        val HIDDEN = setOf(10L, 11L, 62L, 66L, 104L)
    }
}
