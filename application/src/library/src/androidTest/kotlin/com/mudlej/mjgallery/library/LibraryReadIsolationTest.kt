package com.mudlej.mjgallery.library

import android.content.Context
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.buildLibraryDatabase
import com.mudlej.mjgallery.library.db.keepScreenTablesObserved
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LibraryReadIsolationTest {
    private val name = "read-isolation-test.db"
    private val volume = "external_primary"
    private val camera = "DCIM/Camera/"
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private lateinit var database: LibraryDatabase

    @Before fun open() {
        context.deleteDatabase(name)
        database = buildLibraryDatabase(context, name)
    }

    @After fun close() {
        scope.cancel()
        database.close()
        context.deleteDatabase(name)
    }

    @Test fun everyScreenLoadsWhileAWriteIsHeldOpen() = runBlocking {
        val rows = TimelineReaderRoomFixture()
        val staged = try {
            (1L..40L).map { id -> rows.staged(volume, MediaKind.IMAGE, id, id * 1_000, id).copy(relativePath = camera) } to
                { epoch: Long -> rows.volume(volume, epoch) }
        } finally { rows.close() }
        val dao = database.libraryDao()
        val epoch = dao.beginScopeReplacement(FULL_ACCESS)
        dao.insertStaging(staged.first.map { it.copy(runId = "seed", candidateAccessEpoch = epoch) })
        assertTrue(dao.publishSnapshot("seed", epoch, listOf(staged.second(epoch))))
        withTimeout(10_000) { database.keepScreenTablesObserved(scope).await() }

        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writer = scope.launch(Dispatchers.IO) {
            database.withTransaction {
                dao.setCollectionTriggers(true)
                holding.complete(Unit)
                release.await()
            }
        }
        holding.await()
        val loads = scope.async(Dispatchers.IO) {
                val utc = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
                val anchor = TimelinePosition(40_000, 40, key(volume, MediaKind.IMAGE, 40))
                val album = AlbumId(volume, camera)

                val window = RoomViewerReader(database).observe(MediaCollection(MediaCollectionMembership.Timeline), anchor).first()
                assertEquals(40L, window.getOrNull()?.current?.key?.mediaStoreId)
                val inAlbum = RoomViewerReader(database).observe(MediaCollection(MediaCollectionMembership.Album(album)), anchor).first()
                assertEquals(40, inAlbum.getOrNull()?.count)
                assertNotNull(database.timelineDao().observePreviewSource(volume, MediaKind.IMAGE, 40).first())

                val timeline = requireNotNull(RoomTimelineReader(database, database.timelineDao()).open(utc, TimelineTarget.Start).getOrNull())
                assertEquals(40, timeline.itemCount)
                timeline.pages.first()
                val added = utc.copy(field = MediaSortField.DATE_ADDED)
                val byAdded = OrderedTimelineReader(database, Dispatchers.IO)
                val addedTimeline = requireNotNull(byAdded.open(added, TimelineTarget.Start).getOrNull())
                assertEquals(40, addedTimeline.itemCount)
                addedTimeline.pages.first()
                assertEquals(40, byAdded.prepareNavigation(added).getOrNull()?.itemCount)

                val albums = RoomAlbumReader(database, database.albumDao(), Dispatchers.IO)
                val catalog = requireNotNull(albums.openCatalog().getOrNull())
                catalog.pages.first()
                val content = requireNotNull(albums.openAlbum(album, "UTC").getOrNull())
                content.pages.first()
                for (field in listOf(MediaSortField.NAME, MediaSortField.SIZE, MediaSortField.DATE_ADDED)) {
                    val sorted = requireNotNull(albums.openAlbum(album, "UTC", field = field).getOrNull())
                    sorted.pages.first()
                    assertEquals(40, albums.albumDays(album, "UTC", field).getOrNull()?.itemCount)
                    val byField = RoomViewerReader(database).observe(MediaCollection(MediaCollectionMembership.Album(album),
                        field = field), anchor).first()
                    assertEquals(40, byField.getOrNull()?.count)
                }

                val folders = requireNotNull(
                    RoomFolderReader(database, Dispatchers.IO).open(FolderQuery(null, "en", "UTC")).getOrNull(),
                )
                folders.pages.first()
                RoomFolderReader(database, Dispatchers.IO).open(FolderQuery(com.mudlej.mjgallery.domain.media.FolderId(volume, camera),
                    "en", "UTC", field = MediaSortField.NAME)).getOrNull()!!.pages.first()

                assertTrue(RoomHiddenMedia(database) {}.observe().first().isRight())

                val memories = RoomMemoriesReader(database)
                val firstDay = LocalDate.ofEpochDay(0)
                val cards = memories.observeCards(firstDay.plusYears(1), ZoneId.of("UTC")).first().getOrNull()
                assertEquals(listOf(40), cards?.map { it.count })
                val story = memories.observeStory(cards!!.single().cohort, null).first().getOrNull()
                assertEquals(1L, story?.current?.key?.mediaStoreId)
                assertEquals(12, story?.after?.size)
                assertTrue(RoomMemorySources(database).observeChoices().first().isRight())
        }
        val loaded = try {
            withTimeoutOrNull(20_000) { loads.await() }
        } finally {
            release.complete(Unit)
            writer.join()
        }
        assertNotNull("screens stopped loading behind a held write", loaded)
    }
}
