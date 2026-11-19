package com.mudlej.mjgallery.library

import android.util.Log
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.domain.media.UNGROUPED_SECTION_DAY
import com.mudlej.mjgallery.domain.media.mediaNameSortKey
import com.mudlej.mjgallery.domain.media.mediaPositionComparator
import com.mudlej.mjgallery.domain.media.sectionDay
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MediaScope
import com.mudlej.mjgallery.library.db.OrderedMediaSql
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class OrderedMediaReaderTest {
    private lateinit var database: LibraryDatabase
    private val rows = (1L..150L).map { id -> row(MIX, id) } + (151L..155L).map { row(OTHER, it) } +
        (156L..158L).map { row("", it) } + (159L..160L).map { row(null, it) }
    private val orders = MediaSortField.entries.flatMap { field -> TimelineDirection.entries.map { field to it } }

    @Before fun create(): Unit = runBlocking {
        database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).build()
        val dao = database.libraryDao()
        val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
        dao.insertStaging(rows.map { it.copy(candidateAccessEpoch = epoch) })
        assertTrue(dao.publishSnapshot("sort", epoch, listOf(VolumeCheckpointEntity(VOLUME, "v1", 1, true, ReconcileState.READY, epoch))))
        assertEquals(HIDDEN.size, RoomHiddenMedia(database) {}.hide(rows.filter { it.mediaStoreId in HIDDEN }.map { position(it).key }))
    }

    @After fun close() = database.close()

    @Test fun everyWalkCountAndOrdinalMatchesTheKotlinOrder(): Unit = runBlocking {
        val revision = revision()
        for ((field, direction) in orders) for (scope in listOf(MediaScope(VOLUME, MIX), MediaScope(VOLUME, "", folderRoot = true))) {
            val expected = expected(scope, field, direction)
            val name = "$field $direction ${scope.relativePath}"
            val content = OrderedMediaRows(database.orderedMediaDao(), scope, field, direction, revision)
            assertEquals(name, expected.size, content.count())
            val forward = content.start(7).toMutableList()
            while (true) forward += content.after(forward.last().position, 7).ifEmpty { break }
            assertEquals(name, expected.map { it.key }, forward.map { it.media.key })
            val backward = content.end(7).toMutableList()
            while (true) backward += content.before(backward.last().position, 7).ifEmpty { break }
            assertEquals(name, expected.map { it.key }.reversed(), backward.map { it.media.key })
            expected.forEachIndexed { index, position ->
                assertEquals(name, position.key, content.atOrdinal(index)?.media?.key)
                assertEquals(name, index, content.ordinal(forward[index].position))
                assertEquals(name, position.key, content.exact(position.key)?.media?.key)
            }
            assertEquals(name, expected.drop(3).map { it.key }, content.atOrAfter(forward[3].position, 500).map { it.media.key })
        }
    }

    @Test fun albumsAndFoldersReadTheirOrderIndexWithoutSortingAndCountFromAnIndexAlone(): Unit = runBlocking {
        val revision = revision()
        val anchor = position(rows[40])
        for ((field, direction) in orders) {
            val index = when (field) {
                MediaSortField.DATE_TAKEN -> "index_media_item_active_album"
                MediaSortField.DATE_ADDED -> "index_media_item_album_added"
                MediaSortField.NAME -> "index_media_item_album_name"
                MediaSortField.SIZE -> "index_media_item_album_size"
            }
            val sql = OrderedMediaSql(MediaScope(VOLUME, MIX), field, direction, revision)
            val root = OrderedMediaSql(MediaScope(VOLUME, "", folderRoot = true), field, direction, revision)
            for (scoped in listOf(sql, root)) for (query in listOf(scoped.start(60), scoped.end(60), scoped.after(anchor, 60),
                    scoped.before(anchor, 60), scoped.atOrAfter(anchor, 60), scoped.atOffset(30), scoped.countBefore(anchor),
                    scoped.sectionStart(60))) {
                val plan = database.plan(query)
                assertTrue("$field $direction $plan", plan.any { "USING INDEX $index" in it || "USING COVERING INDEX $index" in it })
                assertTrue("$field $direction $plan", plan.none { "TEMP B-TREE" in it || it.startsWith("SCAN m") })
                if (scoped === root) assertEquals("$field $direction $plan", 2, plan.count { index in it && "relativePath" in it })
            }
            for (count in listOf(sql.count(), root.count())) {
                val plan = database.plan(count)
                assertTrue("$field $direction $plan", plan.any { "SEARCH m USING COVERING INDEX" in it })
                assertTrue("$field $direction $plan", plan.none { "TEMP B-TREE" in it || it.startsWith("SCAN m") })
            }
        }
        Log.i("MJSortPlan", "exact=${database.plan(OrderedMediaSql(MediaScope(VOLUME, MIX), MediaSortField.NAME,
            TimelineDirection.NEWEST_FIRST, revision).exact(VOLUME, MediaKind.IMAGE, 4))}")
    }

    @Test fun albumReaderPagesGroupsAndTargetsEveryOrder(): Unit = runBlocking {
        val albums = RoomAlbumReader(database, database.albumDao(), Dispatchers.IO)
        val album = AlbumId(VOLUME, MIX)
        val zone = ZoneId.of("UTC")
        for ((field, direction) in orders) {
            val expected = expected(MediaScope(VOLUME, MIX), field, direction)
            val generation = albums.openAlbum(album, "UTC", AlbumContentTarget.Start, direction, field).getOrNull()!!
            val snapshot = database.albumDao().presentationSnapshot()!!
            val content = AlbumContentRows(database.albumDao(), database.orderedMediaDao(), album, generation.presentationRevision,
                direction, field)
            val source = AlbumContentPagingSource(database.albumDao(), content, field, "UTC", snapshot, generation.itemCount)
            val items = generation.initialItems.toMutableList()
            while (items.size < generation.itemCount) {
                val last = items.last()
                val page = source.load(PagingSource.LoadParams.Append(AlbumPageKey(last.position, last.globalOrdinal,
                    last.presentationRevision), 60, false)) as PagingSource.LoadResult.Page
                items += page.data
            }
            assertEquals("$field $direction", expected.map { it.key }, items.map { it.media.key })
            assertEquals(items.indices.toList(), items.map { it.globalOrdinal })
            items.forEachIndexed { index, item ->
                assertEquals(field.sectionDay(item.position, zone), item.epochDay)
                assertEquals(field.grouped && (index == 0 || items[index - 1].epochDay != item.epochDay), item.startsEpochDay)
            }
            val days = albums.albumDays(album, "UTC", field).getOrNull()!!
            assertEquals(expected.size, days.itemCount)
            val grouping = items.groupingBy { it.epochDay }.eachCount().toSortedMap()
            assertEquals(grouping.keys.toList(), (0 until days.size).map(days::epochDay))
            assertEquals(grouping.values.toList(), (0 until days.size).map(days::count))
            if (!field.grouped) assertEquals(listOf(UNGROUPED_SECTION_DAY), grouping.keys.toList())
            val reader = AlbumTimelineReader(album, albums, albums)
            val query = TimelineQuery(direction, "UTC", field)
            val middle = items[97]
            val opened = reader.open(query, TimelineTarget.Media(middle.media.key, middle.position)).getOrNull()!!
            assertEquals(97, opened.resolvedTarget!!.globalOrdinal)
            assertEquals(expected.size - 1, reader.open(query, TimelineTarget.End).getOrNull()!!.resolvedTarget!!.globalOrdinal)
            if (field.grouped) {
                val day = items[120].epochDay
                val first = items.indexOfFirst { it.epochDay == day }
                assertEquals(first, reader.open(query, TimelineTarget.Date(day)).getOrNull()!!.resolvedTarget!!.globalOrdinal)
            } else assertEquals(0, reader.open(query, TimelineTarget.Date(5)).getOrNull()!!.resolvedTarget!!.globalOrdinal)
            val first = albums.firstPage(album, generation.presentationRevision, direction, field).getOrNull()!!
            assertEquals(items.take(60).map { it.media }, first)
            assertEquals(items.subList(98, 103).map { it.media }, albums.neighbors(album, generation.presentationRevision,
                middle.position, PreviewNeighborSide.NEXT, 5, direction, field).getOrNull())
            assertEquals(items.subList(92, 97).reversed().map { it.media }, albums.neighbors(album, generation.presentationRevision,
                middle.position, PreviewNeighborSide.PREVIOUS, 5, direction, field).getOrNull())
        }
    }

    @Test fun folderListingAndViewerFollowEveryOrderAndCountTheExitedItem(): Unit = runBlocking {
        val reader = RoomFolderReader(database, Dispatchers.IO)
        val viewer = RoomViewerReader(database)
        for ((field, direction) in orders) {
            val expected = expected(MediaScope(VOLUME, MIX), field, direction)
            val query = FolderQuery(FolderId(VOLUME, MIX), "en", "UTC", direction = direction, field = field)
            val generation = reader.open(query).getOrNull()!!
            val listing = FolderListing(database, database.albumDao().presentationSnapshot()!!, query).apply { prepare() }
            val items = generation.initialItems.toMutableList()
            while (items.size < generation.itemCount) items += listing.after(items.last(), 60)
            val media = items.mapNotNull { it.entry as? FolderEntry.Media }
            assertEquals("$field $direction", expected.map { it.key }, media.map { it.item.media.key })
            assertEquals(field.grouped, media.drop(1).any { it.item.startsEpochDay })
            val target = media[77].item.position
            assertEquals(media[77].item.media.key, (reader.open(query, FolderTarget.Media(target, 0)).getOrNull()!!
                .resolvedTarget!!.entry as FolderEntry.Media).item.media.key)

            for (membership in listOf(MediaCollectionMembership.Album(AlbumId(VOLUME, MIX)),
                    MediaCollectionMembership.Folder(FolderId(VOLUME, MIX)))) {
                val collection = MediaCollection(membership, direction, field)
                for (index in listOf(0, 5, 77, expected.size - 1)) {
                    val window = viewer.observe(collection, media[index].item.position).first().getOrNull()!!
                    assertEquals("$field $direction $index", index, window.ordinal)
                    assertEquals(expected.size, window.count)
                    assertEquals(expected[index].key, window.current?.key)
                    assertEquals(expected.subList(maxOf(0, index - 12), index).map { it.key }, window.before.map { it.key })
                    assertEquals(expected.subList(index + 1, minOf(expected.size, index + 13)).map { it.key }, window.after.map { it.key })
                }
                val gone = media[77].item.position.copy(key = MediaKey.create(VOLUME, MediaKind.IMAGE, 9_999).getOrNull()!!)
                val missing = viewer.observe(collection, gone).first().getOrNull()!!
                assertNull(missing.current)
                val preceding = expected.count { mediaPositionComparator(field, direction).compare(it, gone) < 0 }
                assertEquals("$field $direction gone", preceding, missing.ordinal)
                assertEquals(expected.drop(preceding).take(12).map { it.key }, missing.after.map { it.key })
            }
        }
    }

    @Test fun anOrderWithStaleNameKeysIsRefusedUntilTheyAreFilled(): Unit = runBlocking {
        database.openHelper.writableDatabase.execSQL("UPDATE media_item SET nameSortKey = '' WHERE mediaStoreId % 10 = 3 AND mediaStoreId <= 150")
        val albums = RoomAlbumReader(database, database.albumDao(), Dispatchers.IO)
        val album = AlbumId(VOLUME, MIX)
        assertEquals(AlbumReaderFailure.NOT_READY, albums.openAlbum(album, "UTC", direction = TimelineDirection.NEWEST_FIRST,
            field = MediaSortField.NAME).leftOrNull())
        assertTrue(albums.openAlbum(album, "UTC", field = MediaSortField.SIZE).isRight())
        val folder = FolderQuery(FolderId(VOLUME, MIX), "en", "UTC", field = MediaSortField.NAME)
        assertEquals(FolderReaderFailure.NOT_READY, RoomFolderReader(database, Dispatchers.IO).open(folder).leftOrNull())
        val viewer = RoomViewerReader(database)
        val collection = MediaCollection(MediaCollectionMembership.Album(album), field = MediaSortField.NAME)
        assertEquals(TimelineReaderFailure.NOT_READY, viewer.observe(collection, position(rows[0])).first().leftOrNull())
        assertTrue(RoomFolderReader(database, Dispatchers.IO).open(folder.copy(folder = FolderId(VOLUME, OTHER))).isRight())

        assertTrue(NameSortKeyFill(database, kotlinx.coroutines.flow.MutableStateFlow(LibraryState.Bootstrapping), {},
            Dispatchers.IO, 0).fill())
        val opened = albums.openAlbum(album, "UTC", field = MediaSortField.NAME).getOrNull()!!
        assertEquals(expected(MediaScope(VOLUME, MIX), MediaSortField.NAME, TimelineDirection.NEWEST_FIRST).take(60).map { it.key },
            opened.initialItems.map { it.media.key })
        assertFalse(viewer.observe(collection, position(rows[0])).first().isLeft())
    }

    private suspend fun revision() = database.albumDao().presentationSnapshot()!!.presentationRevision

    private fun expected(scope: MediaScope, field: MediaSortField, direction: TimelineDirection): List<TimelinePosition> =
        rows.filter { if (scope.folderRoot) it.relativePath.isNullOrEmpty() else it.relativePath == scope.relativePath }
            .filter { it.mediaStoreId !in HIDDEN }
            .map(::position).sortedWith(mediaPositionComparator(field, direction))

    private fun position(row: ReconcileStagingEntity) = TimelinePosition(row.timelineInstant, row.dateAdded,
        MediaKey.create(row.volumeName, row.kind, row.mediaStoreId).getOrNull()!!, row.size, mediaNameSortKey(row.displayName))

    private fun row(path: String?, id: Long): ReconcileStagingEntity {
        val number = (id % 13).toString().padStart(if (id % 3 == 0L) 3 else 1, '0')
        return ReconcileStagingEntity(
            runId = "sort", volumeName = VOLUME, kind = if (id % 2 == 0L) MediaKind.IMAGE else MediaKind.VIDEO,
            mediaStoreId = id, relativePath = path, displayName = "${if (id % 4 < 2) "IMG" else "img"}_$number.jpg",
            mimeType = "image/jpeg", width = 1, height = 1, durationMillis = 0,
            timelineInstant = (id % 7) * 3_600_000L * 20, dateAdded = (id % 5) * 86_400L + id % 2, generationModified = 1,
            size = (id % 4) * 100L, candidateAccessEpoch = 0,
        )
    }

    private companion object {
        const val VOLUME = "external_primary"
        const val MIX = "Pictures/Mix/"
        const val OTHER = "Pictures/Other/"
        val HIDDEN = setOf(41L, 88L, 157L)
    }
}
