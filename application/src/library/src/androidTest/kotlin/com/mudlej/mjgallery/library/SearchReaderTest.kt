package com.mudlej.mjgallery.library

import androidx.paging.AsyncPagingDataDiffer
import androidx.paging.PagingSource
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.searchFold
import com.mudlej.mjgallery.library.db.MediaItemEntity
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.AlbumSql
import com.mudlej.mjgallery.library.db.FolderSql
import com.mudlej.mjgallery.library.db.SearchSql
import androidx.sqlite.db.SimpleSQLiteQuery
import com.mudlej.mjgallery.library.db.publishMissingFolderSortKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchReaderTest {
    private val fixture = TimelineReaderRoomFixture()
    private val database = fixture.database
    private val reader = RoomSearchReader(database)
    private val rows = (1L..192L).map(::row)
    private var hiddenIds = emptySet<Long>()
    private var hiddenAlbum = false
    private var videos = true
    private var cardMounted = true

    @After fun close() = fixture.close()

    @Test fun membershipCountsWindowsAndExactReadsMatchTheFoldInEveryLibraryState(): Unit = runBlocking {
        publish()
        assertEveryQuery("all shown")
        hiddenIds = setOf(5L, 50L, 77L, 140L, 141L)
        assertEquals(hiddenIds.size, RoomHiddenMedia(database) {}.hide(hiddenIds.map(::key)))
        assertTrue(RoomHiddenMedia(database) {}.hideAlbum(AlbumId(PRIMARY, PRIVATE)) > 0)
        hiddenAlbum = true
        assertEveryQuery("hidden")
        database.openHelper.writableDatabase.execSQL("UPDATE access_state SET videoGrant = 'DENIED'")
        videos = false
        assertEveryQuery("videos denied")
        fixture.publication.gateMountedVolumes(setOf(PRIMARY))
        cardMounted = false
        assertEveryQuery("card unmounted")
    }

    @Test fun aStaleRevisionReadsNothing(): Unit = runBlocking {
        publish()
        val revision = fixture.timeline.presentationSnapshot()!!.presentationRevision
        val current = SearchRows(database.searchDao(), revision, searchFold("img"))
        assertTrue(current.count() > 0)
        val stale = SearchRows(database.searchDao(), revision - 1, searchFold("img"))
        assertEquals(0, stale.count())
        assertTrue(stale.start(100).isEmpty())
        assertNull(stale.exact(key(1)))
        assertTrue(stale.keys(rows.map { key(it.mediaStoreId) }.toSet()).isEmpty())
    }

    @Test fun keysetPagesFromAnyAnchorReproduceTheWholeOrderAcrossTies(): Unit = runBlocking {
        publish()
        for (query in listOf(".", "2023", "IMG", "صورة")) {
            val expected = expected(query)
            assertTrue(query, expected.size > 8)
            for (size in listOf(1, 2, 7, 60)) {
                assertEquals("$query $size from start", expected, pages(query, null, size))
                for (anchor in listOf(expected[expected.size / 2], expected.first(), expected.last())) {
                    assertEquals("$query $size from $anchor", expected, pages(query, position(anchor), size))
                }
                val outside = rows.firstOrNull { !matches(it, query) } ?: continue
                assertEquals("$query $size from a non-matching anchor", expected, pages(query, position(outside.mediaStoreId), size))
            }
        }
        assertEquals(emptyList<MediaKey>(), pages("   ", null, 60))
        assertEquals(emptyList<MediaKey>(), pages("zzzz", null, 60))
    }

    @Test fun windowsKeepAGoneOrNoLongerMatchingAnchorInPlace(): Unit = runBlocking {
        val epoch = publish()
        val query = "2023"
        val expected = expected(query)
        val middle = expected[expected.size / 2]
        val window = reader.window(query, position(middle)).getOrNull()!!
        assertEquals(expected.size / 2, window.ordinal)
        assertEquals(expected.size, window.count)
        assertEquals(middle, window.current!!.key)
        assertEquals(expected.subList(expected.size / 2 - 12, expected.size / 2), window.before.map { it.key })
        assertEquals(expected.drop(expected.size / 2 + 1).take(12), window.after.map { it.key })
        val viewer = RoomViewerReader(database).observe(MediaCollection(MediaCollectionMembership.Search(" $query ")), position(middle))
        assertEquals(window, viewer.first().getOrNull())

        val stranger = rows.first { !matches(it, query) && timelineOrder.compare(it, row(middle.mediaStoreId)) > 0 }
        val elsewhere = reader.window(query, position(stranger.mediaStoreId)).getOrNull()!!
        assertNull(elsewhere.current)
        val before = expected.count { timelineOrder.compare(row(it.mediaStoreId), stranger) < 0 }
        assertEquals(before, elsewhere.ordinal)
        assertEquals(expected.take(before).takeLast(12), elsewhere.before.map { it.key })
        assertEquals(expected.drop(before).take(12), elsewhere.after.map { it.key })

        assertTrue(fixture.publication.commitExact(epoch, FULL_ACCESS, fixture.volume(middle.volumeName, epoch), null, middle.kind,
            middle.mediaStoreId))
        val gone = reader.window(query, position(middle)).getOrNull()!!
        assertNull(gone.current)
        assertEquals(expected.size / 2, gone.ordinal)
        assertEquals(expected.size - 1, gone.count)
        assertEquals(window.before, gone.before)
        assertEquals(window.after, gone.after)
        assertNull(reader.exact(query, middle).getOrNull())
        assertEquals(ViewerWindow(emptyList(), null, emptyList(), 0, 0, gone.revision), reader.window(" ", position(middle)).getOrNull())
    }

    @Test fun pagingFollowsInsertsDeletesAndHidingAndAStaleSourceIsInvalid(): Unit = runBlocking {
        val epoch = publish()
        val query = "trip"
        val differ = AsyncPagingDataDiffer(
            object : DiffUtil.ItemCallback<MediaTile>() {
                override fun areItemsTheSame(oldItem: MediaTile, newItem: MediaTile) = oldItem.key == newItem.key
                override fun areContentsTheSame(oldItem: MediaTile, newItem: MediaTile) = oldItem == newItem
            },
            object : ListUpdateCallback {
                override fun onInserted(position: Int, count: Int) = Unit
                override fun onRemoved(position: Int, count: Int) = Unit
                override fun onMoved(fromPosition: Int, toPosition: Int) = Unit
                override fun onChanged(position: Int, count: Int, payload: Any?) = Unit
            },
            mainDispatcher = Dispatchers.Main,
            workerDispatcher = Dispatchers.Default,
        )
        val collection = launch(Dispatchers.Main) { reader.paging(query).collectLatest(differ::submitData) }
        suspend fun shows(keys: List<MediaKey>) = withTimeout(5_000) {
            while (withContext(Dispatchers.Main) { differ.snapshot().items.map { it.key } } != keys) delay(20)
        }
        try {
            val expected = expected(query)
            shows(expected)
            val added = MediaItemEntity(PRIMARY, MediaKind.IMAGE, 9_001, "DCIM/Camera/", "New TRIP.jpg", "image/jpeg", 1, 1, 0,
                9_000_000_000, 9_000, 1, 1, epoch)
            assertTrue(fixture.publication.commitExact(epoch, FULL_ACCESS, fixture.volume(PRIMARY, epoch), added, MediaKind.IMAGE, 9_001))
            shows(listOf(key(9_001)) + expected)
            assertTrue(fixture.publication.commitExact(epoch, FULL_ACCESS, fixture.volume(PRIMARY, epoch), null, MediaKind.IMAGE, 9_001))
            shows(expected)
            val hidden = RoomHiddenMedia(database) {}
            assertEquals(1, hidden.hide(listOf(expected[1])))
            shows(expected - expected[1])
            assertEquals(1, hidden.unhide(listOf(expected[1])))
            shows(expected)
        } finally {
            collection.cancel()
        }

        val source = SearchPagingSource(database, query)
        val first = source.load(PagingSource.LoadParams.Refresh(null, 2, false)) as PagingSource.LoadResult.Page
        val revision = fixture.timeline.presentationSnapshot()!!.presentationRevision
        assertTrue(fixture.publication.commitExact(epoch, FULL_ACCESS, fixture.volume(PRIMARY, epoch), null, key(2).kind, 2))
        assertTrue(fixture.timeline.presentationSnapshot()!!.presentationRevision != revision)
        assertTrue(source.load(PagingSource.LoadParams.Append(first.nextKey!!, 2, false)) is PagingSource.LoadResult.Invalid)
    }

    @Test fun collectionsAreTheAlbumsCatalogAndEveryFolderTheHierarchyShows(): Unit = runBlocking {
        publish()
        fixture.publication.publishMissingFolderSortKeys()
        assertCollections()
        val live = kotlinx.coroutines.channels.Channel<SearchCollections>(kotlinx.coroutines.channels.Channel.UNLIMITED)
        val collection = launch(Dispatchers.Default) { reader.collections().collect { it.getOrNull()?.let(live::trySend) } }
        try {
            assertTrue(live.receive().albums.any { it.id == AlbumId(PRIMARY, PRIVATE) })
            RoomHiddenMedia(database) {}.hide(listOf(7L, 31L, 55L).map(::key))
            RoomHiddenMedia(database) {}.hideAlbum(AlbumId(PRIMARY, PRIVATE))
            withTimeout(5_000) { while (live.receive().albums.any { it.id == AlbumId(PRIMARY, PRIVATE) }) Unit }
        } finally { collection.cancel() }
        assertCollections()
        val shown = reader.collections().first().getOrNull()!!
        assertTrue(shown.albums.none { it.id == AlbumId(PRIMARY, PRIVATE) })
        assertTrue(shown.folders.none { it.id == FolderId(PRIMARY, PRIVATE) })
        assertTrue(shown.folders.any { it.id == FolderId(CARD, PRIVATE) })
        assertTrue(shown.folders.none { it.id.relativePath.isEmpty() })
    }

    @Test fun foldersNeverWaitForTheFolderSortKeys(): Unit = runBlocking {
        val lonely = row(1).copy(mediaStoreId = LONELY_ID, relativePath = LONELY, displayName = "lonely.jpg", kind = MediaKind.IMAGE,
            volumeName = PRIMARY)
        val lonelyKey = requireNotNull(MediaKey.create(PRIMARY, MediaKind.IMAGE, LONELY_ID).getOrNull())
        fixture.publish(rows + lonely)
        fixture.publication.publishMissingFolderSortKeys()
        val shown = reader.collections().first().getOrNull()!!.folders.map { Triple(it.id, it.itemCount, it.cover) }.toSet()
        assertTrue(shown.any { it.first == FolderId(PRIMARY, LONELY) })
        val hidden = RoomHiddenMedia(database) {}
        assertEquals(1, hidden.hide(listOf(lonelyKey)))
        fixture.publication.publishMissingFolderSortKeys()
        assertTrue(reader.collections().first().getOrNull()!!.folders.none { it.id == FolderId(PRIMARY, LONELY) })
        assertEquals(1, hidden.unhide(listOf(lonelyKey)))
        assertEquals("", database.folderDao().collectionSortKeyVersion())
        assertEquals(shown, reader.collections().first().getOrNull()?.folders?.map { Triple(it.id, it.itemCount, it.cover) }?.toSet())
        database.openHelper.writableDatabase.execSQL("UPDATE folder_sort_key SET keysReady = 0 WHERE volumeName = ? AND relativePath = ?",
            arrayOf(PRIMARY, "DCIM/Camera/"))
        assertEquals(shown, reader.collections().first().getOrNull()?.folders?.map { Triple(it.id, it.itemCount, it.cover) }?.toSet())
    }

    @Test fun searchedRangesWalkTheSearchIndexAndKeysUseThePrimaryKey(): Unit = runBlocking {
        publish()
        val revision = fixture.timeline.presentationSnapshot()!!.presentationRevision
        val sql = SearchSql(revision, searchFold("img"))
        val anchor = position(expected("img")[3])
        for ((label, query) in listOf("count" to sql.count(), "ordinal" to sql.countBefore(anchor))) {
            val plan = database.plan(query).also { android.util.Log.i("MJSearchPlans", "$label $it") }
            assertTrue("$label $plan", plan.any { it.contains("USING COVERING INDEX index_media_item_search") })
            assertFalse("$label $plan", plan.any { it.contains("TEMP B-TREE") })
        }
        for ((label, query) in listOf("start" to sql.start(60), "after" to sql.after(anchor, 60),
            "atOrAfter" to sql.atOrAfter(anchor, 60), "before" to sql.before(anchor, 60))) {
            val plan = database.plan(query).also { android.util.Log.i("MJSearchPlans", "$label $it") }
            assertTrue("$label $plan", plan.any { it.contains("USING INDEX index_media_item_search") })
            assertFalse("$label $plan", plan.any { it.contains("TEMP B-TREE") })
        }
        for ((label, sql) in listOf("albums" to AlbumSql.CATALOG_ALL, "folders" to FolderSql.ALL_DIRECTORIES)) {
            val plan = database.plan(SimpleSQLiteQuery(sql, arrayOf(revision))).also { android.util.Log.i("MJSearchPlans", "$label $it") }
            assertFalse("$label $plan", plan.any { it.startsWith("SCAN m") || it.startsWith("SCAN c") || it.startsWith("SCAN s") })
            assertEquals("$label $plan", if (label == "albums") 0 else 1, plan.count { it.startsWith("SCAN n") })
            assertEquals("$label $plan", if (label == "albums") 0 else 1, plan.count { it.contains("TEMP B-TREE") })
        }
        for ((label, query) in listOf("exact" to sql.exact(key(3)), "keys" to sql.keys(PRIMARY, MediaKind.IMAGE, listOf(1, 2, 3)))) {
            val plan = database.plan(query).also { android.util.Log.i("MJSearchPlans", "$label $it") }
            assertTrue("$label $plan", plan.any { it.contains("SEARCH m USING INDEX sqlite_autoindex_media_item_1") ||
                it.contains("SEARCH m USING PRIMARY KEY") })
            assertFalse("$label $plan", plan.any { it.contains("TEMP B-TREE") || it.startsWith("SCAN m") })
        }
    }

    private suspend fun assertEveryQuery(state: String) {
        val all = rows.map { key(it.mediaStoreId) }.toSet()
        for (query in QUERIES) {
            val label = "$state '$query'"
            val expected = expected(query)
            assertEquals(label, expected, pages(query, null, 9))
            assertEquals(label, expected.size, reader.observe(query).first().getOrNull()!!.count)
            assertEquals(label, expected.toSet(), reader.selected(query, all).getOrNull()!!.map { it.key }.toSet())
            for (row in rows) assertEquals("$label ${row.mediaStoreId}", key(row.mediaStoreId).takeIf { it in expected },
                reader.exact(query, key(row.mediaStoreId)).getOrNull()?.key)
            if (expected.isEmpty()) continue
            val index = expected.size / 2
            val window = reader.window(query, position(expected[index])).getOrNull()!!
            assertEquals(label, index, window.ordinal)
            assertEquals(label, expected.size, window.count)
            assertEquals(label, expected[index], window.current?.key)
            assertEquals(label, expected.subList((index - 12).coerceAtLeast(0), index), window.before.map { it.key })
            assertEquals(label, expected.drop(index + 1).take(12), window.after.map { it.key })
        }
        assertEquals(state, activeRows().size, expected(".").size)
    }

    private suspend fun assertCollections() {
        val snapshot = database.albumDao().presentationSnapshot()!!
        val revision = snapshot.presentationRevision
        val collections = reader.collections().first().getOrNull()!!
        assertEquals(revision, collections.revision)
        assertEquals(database.albumDao().catalogStart(revision, 1_000).map { it.toCatalogItem(0, revision).summary }, collections.albums)
        val walked = ArrayList<FolderEntry.Directory>()
        val pending = ArrayDeque<FolderId?>(listOf(null))
        while (pending.isNotEmpty()) {
            val listing = FolderListing(database, snapshot, FolderQuery(pending.removeFirst(), "en", "UTC")).apply { prepare() }
            val first = listing.resolve(null) ?: continue
            (listOf(first) + listing.after(first, listing.count)).map { it.entry }.filterIsInstance<FolderEntry.Directory>()
                .forEach { walked += it; pending += it.id }
        }
        assertTrue(walked.size > 8)
        assertEquals(walked.size, collections.folders.size)
        assertEquals(walked.map { Triple(it.id, it.itemCount, it.cover) }.toSet(),
            collections.folders.map { Triple(it.id, it.itemCount, it.cover) }.toSet())
        collections.folders.forEach { assertEquals(it.id.name, it.displayName) }
    }

    private suspend fun pages(query: String, anchor: TimelinePosition?, size: Int): List<MediaKey> {
        val source = SearchPagingSource(database, query)
        val first = source.load(PagingSource.LoadParams.Refresh(anchor, size, false)) as PagingSource.LoadResult.Page
        val result = ArrayList(first.data)
        var previous = first.prevKey
        while (previous != null) {
            val page = source.load(PagingSource.LoadParams.Prepend(previous, size, false)) as PagingSource.LoadResult.Page
            assertTrue(page.data.size <= size)
            result.addAll(0, page.data)
            previous = page.prevKey
        }
        var next = first.nextKey
        while (next != null) {
            val page = source.load(PagingSource.LoadParams.Append(next, size, false)) as PagingSource.LoadResult.Page
            assertTrue(page.data.size <= size)
            result.addAll(page.data)
            next = page.nextKey
        }
        return result.map { it.key }
    }

    private suspend fun publish(): Long = fixture.publish(rows)

    private fun activeRows() = rows.filter {
        it.mediaStoreId !in hiddenIds && !(hiddenAlbum && it.volumeName == PRIMARY && it.relativePath == PRIVATE) &&
            (videos || it.kind == MediaKind.IMAGE) && (cardMounted || it.volumeName != CARD)
    }

    private fun matches(row: ReconcileStagingEntity, query: String) =
        searchFold(query.trim()).let { it.isNotEmpty() && searchFold(row.displayName).contains(it) }

    private fun expected(query: String) = activeRows().filter { matches(it, query) }.sortedWith(timelineOrder).map { key(it.mediaStoreId) }

    private fun position(key: MediaKey) = position(key.mediaStoreId)
    private fun position(id: Long) = row(id).let { TimelinePosition(it.timelineInstant, it.dateAdded, key(id)) }
    private fun key(id: Long) = row(id).let { requireNotNull(MediaKey.create(it.volumeName, it.kind, id).getOrNull()) }

    private fun row(id: Long) = ReconcileStagingEntity(
        runId = "search", volumeName = if (id % 4 == 0L) CARD else PRIMARY,
        kind = if ((id / 2) % 2 == 0L) MediaKind.IMAGE else MediaKind.VIDEO, mediaStoreId = id,
        relativePath = PATHS[((id / 3) % PATHS.size).toInt()], displayName = NAMES[(id % NAMES.size).toInt()],
        mimeType = "image/jpeg", width = 1, height = 1, durationMillis = 0, timelineInstant = (id / 6) * 3_600_000L,
        dateAdded = (id / 12) * 100L, generationModified = 1, size = id, candidateAccessEpoch = 0,
    )

    private val timelineOrder = compareByDescending<ReconcileStagingEntity> { it.timelineInstant }.thenByDescending { it.dateAdded }
        .thenBy { it.volumeName }.thenBy { it.kind.name }.thenByDescending { it.mediaStoreId }

    private companion object {
        const val PRIMARY = "external_primary"
        const val CARD = "1234-5678"
        const val PRIVATE = "Pictures/Private/"
        const val LONELY = "Pictures/Lonely/"
        const val LONELY_ID = 5_000L
        val PATHS = listOf("DCIM/Camera/", "Pictures/Screenshots/", PRIVATE, "WhatsApp/Media/WhatsApp Images/", null, "")
        val NAMES = listOf("IMG_0012.jpg", "IMG_0013.JPG", "img_1001.jpg", "Screenshot_2023-05-01.png", "VID_2023_trip.mp4",
            "WhatsApp Image 2023-01-02.jpeg", "Été à Paris.jpg", "ete.jpg", "ÉTÉ.JPG", "café.jpg", "CAFE.jpg", "صورة العائلة.jpg",
            "صوره.jpg", "أحمد.jpg", "احمد.jpg", "إسراء.jpg", "İstanbul.jpg", "ısık.jpg", "100%_done.jpg", "100x_done.jpg", "a_b.jpg",
            "ab.jpg", "٢٠٢٣.jpg", "straße.jpg")
        val QUERIES = listOf("IMG", "img_00", "001", "%", "_", "%_", "a_b", "été", "ETE", "cafe", "صورة", "احمد", "اسراء",
            "istanbul", "ISIK", "2023", "٢٠٢٣", "STRASSE", "   ", "ً", ".", "zzzz", " jpg ")
    }
}
