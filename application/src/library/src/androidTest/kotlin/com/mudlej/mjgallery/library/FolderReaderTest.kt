package com.mudlej.mjgallery.library

import androidx.paging.PagingSource
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import com.mudlej.mjgallery.library.db.publishMissingFolderSortKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FolderReaderTest {
    @Test fun proposedEmptyFolderUsesNormalContentWithoutChangingListsAndStillResolvesEjection() = runBlocking {
        val db = database()
        try {
            seed(db, listOf("Pictures/Trips/"))
            val reader = RoomFolderReader(db, Dispatchers.IO)
            val proposed = query("Pictures/New/").copy(retainEmpty = true)
            val empty = reader.open(proposed).getOrNull()!!
            assertEquals(proposed, empty.query)
            assertEquals(0, empty.itemCount)
            val ordinary = reader.open(query("Pictures/")).getOrNull()!!
            assertEquals(listOf("Trips"), ordinary.initialItems.map { (it.entry as FolderEntry.Directory).id.name })
            assertEquals(query("Pictures/"), reader.open(proposed.copy(retainEmpty = false)).getOrNull()!!.query)
            db.libraryDao().gateMountedVolumes(emptySet())
            assertNull(reader.open(proposed).getOrNull()!!.query.folder)
        } finally { db.close() }
    }

    @Test fun invalidationBetweenCountAndFirstRowReturnsStaleInsteadOfThrowing() = runBlocking {
        val db = database()
        try {
            seed(db, listOf("Pictures/Trips/"))
            val snapshot = db.albumDao().presentationSnapshot()!!
            val listing = FolderListing(db, snapshot, query("Pictures/Trips/"))
            listing.prepare()
            assertEquals(1, listing.count)
            db.libraryDao().gateMountedVolumes(emptySet())
            assertNull(listing.resolve(null))
            assertTrue(listing.startWindow(60).isEmpty())
            assertFalse(listing.isCurrent())
        } finally { db.close() }
    }
    @Test fun selectedScopeEjectionAndArabicOrderingStayExact() = runBlocking {
        val db = database()
        try {
            val dao = db.libraryDao()
            val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.SELECTED, MediaGrant.DENIED))
            val names = listOf("صور", "ألبوم", "رحلات", "Trips", "A%_")
            dao.insertStaging(names.mapIndexed { index, name -> row(epoch, index + 1L, "Pictures/$name/") } + listOf(
                row(epoch, 100, "Pictures/VideoOnly/").copy(kind = MediaKind.VIDEO),
                row(epoch, 1, "Pictures/Trips/").copy(volumeName = "card"),
                row(epoch, 101, "Pictures/NoSlash"),
            ))
            assertTrue(dao.publishSnapshot("folders", epoch, listOf("external_primary", "card").map {
                VolumeCheckpointEntity(it, "v1", 1, true, ReconcileState.READY, epoch)
            }))
            val reader = RoomFolderReader(db, Dispatchers.IO)
            val arabic = reader.open(query("Pictures/").copy(localeTag = "ar")).getOrNull()!!
            val actual = arabic.initialItems.map { (it.entry as FolderEntry.Directory).id.name }
            assertEquals((names + "NoSlash").sortedWith(java.text.Collator.getInstance(java.util.Locale.forLanguageTag("ar"))), actual)
            assertEquals(1, reader.open(query("Pictures/NoSlash")).getOrNull()!!.itemCount)
            dao.gateMountedVolumes(setOf("external_primary"))
            val root = reader.open(query()).getOrNull()!!
            assertFalse(root.initialItems.any { (it.entry as? FolderEntry.Volume)?.volumeName == "card" })
            assertNull(reader.open(query().copy(folder = FolderId("card", "Pictures/Trips/"))).getOrNull()!!.query.folder)
        } finally { db.close() }
    }

    @Test fun hundredThousandItemsReturnBoundedPagesWithoutChangingTheProjection(): Unit = runBlocking {
        val recording = AtomicBoolean(false)
        val queries = CopyOnWriteArrayList<String>()
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK)
            .setQueryCallback(
                RoomDatabase.QueryCallback { sql, _ -> if (recording.get()) queries += sql },
                Executor(Runnable::run),
            )
            .build()
        try {
            val dao = db.libraryDao()
            val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
            repeat(100) { batch ->
                dao.insertStaging((1..1000).map { index ->
                    val id = batch * 1000L + index
                    row(epoch, id, "Pictures/Folder${id % 2_000}/")
                })
            }
            assertTrue(dao.publishSnapshot("folders", epoch, listOf(VolumeCheckpointEntity("external_primary", "v1", 1, true, ReconcileState.READY, epoch))))
            val before = db.albumDao().presentationSnapshot()
            val reader = RoomFolderReader(db, Dispatchers.IO)
            val timings = mutableListOf<String>()
            for (path in listOf(null, "Pictures/", "Pictures/Folder0/")) repeat(4) { iteration ->
                queries.clear()
                recording.set(true)
                val started = System.nanoTime()
                val opened = reader.open(query(path)).getOrNull()!!
                val elapsed = (System.nanoTime() - started) / 1_000_000.0
                recording.set(false)
                assertEquals(minOf(60, opened.itemCount), opened.initialItems.size)
                assertEquals(before, db.albumDao().presentationSnapshot())
                val coverQueries = queries.count { it.contains("ORDER BY m.timelineSortInstant") && it.contains("LIMIT 1") }
                assertEquals(0, coverQueries)
                assertTrue("queries=${queries.size}", queries.size <= 9)
                timings += "path=$path iteration=$iteration openMs=$elapsed items=${opened.itemCount} " +
                    "queryCount=${queries.size} coverQueries=$coverQueries materialized=${opened.initialItems.size}"
            }
            val revision = requireNotNull(db.albumDao().presentationSnapshot()).presentationRevision
            val plan = folderChildrenPlan(db, revision)
            assertTrue(plan.toString(), plan.any { it.contains("index_folder_sort_key_en") })
            val hiddenAlbumCover = plan.indexOfFirst { it.contains("SEARCH g USING INDEX sqlite_autoindex_album_aggregate_1") }
            assertTrue(plan.toString(), plan.filterIndexed { index, _ -> hiddenAlbumCover < 0 || index != hiddenAlbumCover + 4 }
                .none { it.contains("TEMP B-TREE") || it.contains("SCAN m") })
            val exactPlan = folderExactPlan(db, revision)
            assertTrue(exactPlan.toString(), exactPlan.any { it.contains("sqlite_autoindex_folder_node_1") })
            timings += "childrenPlan=$plan"
            androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let {
                java.io.File(it, "folder-opening-scale.txt").writeText(timings.joinToString("\n"))
            }
        } finally { db.close() }
    }

    @Test fun hierarchyCountsCoversDirectMediaAndLiteralPaths() = runBlocking {
        val db = database()
        try {
            seed(db, listOf(
                "Pictures/Trips/2026/", "Pictures/Trips/", "Pictures/", "Pictures/A%_/",
                "Pictures/Axx/", "Pictures/A%_/Deep/", "Pictures/TripsExtra/", "pictures/", "", null,
            ), secondVolume = true)
            val reader = RoomFolderReader(db, Dispatchers.IO)
            val root = reader.open(query()).getOrNull()!!
            val rootFolders = root.initialItems.map { it.entry }.filterIsInstance<FolderEntry.Directory>()
            assertEquals(3, rootFolders.size)
            assertEquals(7, rootFolders.first { it.id.relativePath == "Pictures/" && it.id.volumeName == "external_primary" }.itemCount)
            assertEquals(2, root.initialItems.count { it.entry is FolderEntry.Volume })
            assertEquals(2, root.initialItems.count { it.entry is FolderEntry.Media })
            val volume = reader.open(query(), FolderTarget.Volume("card", 0)).getOrNull()!!
            assertEquals(FolderEntry.Volume("card"), volume.resolvedTarget!!.entry)
            val missingVolume = reader.open(query(), FolderTarget.Volume("gone", 0)).getOrNull()!!
            assertEquals(root.resolvedTarget!!.entry.stableKey, missingVolume.resolvedTarget!!.entry.stableKey)
            assertEquals(2, db.folderDao().node(
                db.albumDao().presentationSnapshot()!!.presentationRevision,
                "external_primary",
                "",
            )!!.directItemCount)
            assertEquals(setOf(9L, 10L), FolderMediaRows(db.orderedMediaDao(),
                db.albumDao().presentationSnapshot()!!.presentationRevision, TimelineDirection.NEWEST_FIRST,
                com.mudlej.mjgallery.domain.media.MediaSortField.DATE_TAKEN,
            ).of("external_primary", "").start(60).mapTo(mutableSetOf()) { it.media.key.mediaStoreId })
            val pictures = reader.open(query("Pictures/")).getOrNull()!!
            val trips = FolderId("external_primary", "Pictures/Trips/")
            val directory = reader.open(query("Pictures/"), FolderTarget.Directory(trips, 0)).getOrNull()!!
            assertEquals(trips, (directory.resolvedTarget!!.entry as FolderEntry.Directory).id)
            val dirs = pictures.initialItems.map { it.entry }.filterIsInstance<FolderEntry.Directory>()
            assertEquals(setOf("Trips", "A%_", "Axx", "TripsExtra"), dirs.map { it.id.name }.toSet())
            assertEquals(2, dirs.first { it.id.name == "Trips" }.itemCount)
            assertEquals(2L, dirs.first { it.id.name == "Trips" }.cover.key.mediaStoreId)
            assertEquals(2, dirs.first { it.id.name == "A%_" }.itemCount)
            assertEquals(6L, dirs.first { it.id.name == "A%_" }.cover.key.mediaStoreId)
            assertTrue(pictures.initialItems.last().entry is FolderEntry.Media)
            val rootPosition = com.mudlej.mjgallery.domain.media.TimelinePosition(
                10_000,
                10,
                com.mudlej.mjgallery.domain.media.MediaKey.create(
                    "external_primary",
                    MediaKind.IMAGE,
                    10,
                ).getOrNull()!!,
            )
            val restoredRoot = reader.open(query(), FolderTarget.Media(rootPosition, 0))
                .getOrNull()!!
            assertEquals(10L, (restoredRoot.resolvedTarget!!.entry as FolderEntry.Media)
                .item.media.key.mediaStoreId)
            val leaf = reader.open(query("Pictures/A%_/")).getOrNull()!!
            assertEquals(2, leaf.itemCount)
            assertEquals("Deep", (leaf.initialItems.first().entry as FolderEntry.Directory).id.name)
            assertEquals(4L, (leaf.initialItems.last().entry as FolderEntry.Media).item.media.key.mediaStoreId)
        } finally { db.close() }
    }

    @Test fun staleIcuSortKeysAreRegeneratedInBoundedBatches() = runBlocking {
        val db = database()
        try {
            seed(db, listOf("Pictures/صور/", "Pictures/ألبوم/", "Pictures/رحلات/", "Pictures/Trips/"))
            db.openHelper.writableDatabase.execSQL(
                "UPDATE folder_sort_key SET englishKey = X'FF', arabicKey = X'FF', keyVersion = 'old'",
            )
            db.openHelper.writableDatabase.execSQL(
                "UPDATE collection_projection_control SET sortKeyVersion = 'old'",
            )
            assertEquals(
                FolderReaderFailure.NOT_READY,
                RoomFolderReader(db, Dispatchers.IO)
                    .open(query("Pictures/").copy(localeTag = "ar")).leftOrNull(),
            )

            db.libraryDao().publishMissingFolderSortKeys()

            val actual = RoomFolderReader(db, Dispatchers.IO)
                .open(query("Pictures/").copy(localeTag = "ar")).getOrNull()!!.initialItems
                .map { (it.entry as FolderEntry.Directory).id.name }
            assertEquals(actual.sortedWith(java.text.Collator.getInstance(java.util.Locale.forLanguageTag("ar"))), actual)
            db.query("SELECT COUNT(*) FROM folder_sort_key WHERE keyVersion = 'old'", emptyArray()).use {
                assertTrue(it.moveToFirst())
                assertEquals(0, it.getInt(0))
            }
        } finally { db.close() }
    }

    @Test fun missingPathsResolveOnlyToSurvivingAncestorsAndStalePagesAreRejected() = runBlocking {
        val db = database()
        try {
            seed(db, listOf("Pictures/Trips/"))
            val reader = RoomFolderReader(db, Dispatchers.IO)
            assertEquals(FolderId("external_primary", "Pictures/Trips/"),
                reader.open(query("Pictures/Trips/Gone/Deep/")).getOrNull()!!.query.folder)
            assertNull(reader.open(query("Gone/Deep/")).getOrNull()!!.query.folder)
            val snapshot = db.albumDao().presentationSnapshot()!!
            val listing = FolderListing(db, snapshot, query()).apply { prepare() }
            val seed = reader.open(query()).getOrNull()!!.initialItems
            val source = FolderPagingSource(listing, seed, Dispatchers.IO)
            db.libraryDao().beginScopeReplacement(MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED))
            assertTrue(source.load(PagingSource.LoadParams.Refresh(seed.first(), 60, false)) is PagingSource.LoadResult.Invalid)
            assertEquals(FolderReaderFailure.NOT_READY, reader.open(query()).leftOrNull())
        } finally { db.close() }
    }

    @Test fun largeLevelPagesAreGloballyLocalizedAndMediaRestoresByIdentity() = runBlocking {
        val db = database()
        try {
            val paths = (1..130).map { "Pictures/Folder$it/" } + List(130) { "Pictures/" }
            seed(db, paths)
            val reader = RoomFolderReader(db, Dispatchers.IO)
            val opened = reader.open(query("Pictures/")).getOrNull()!!
            assertEquals(260, opened.itemCount)
            assertEquals(60, opened.initialItems.size)
            val listing = FolderListing(db, db.albumDao().presentationSnapshot()!!,
                query("Pictures/")).apply { prepare() }
            val source = FolderPagingSource(listing, opened.initialItems, Dispatchers.IO)
            val fromStart = source.load(PagingSource.LoadParams.Refresh(null, 60, false)) as PagingSource.LoadResult.Page
            assertEquals(60, fromStart.data.size)
            assertEquals(0, fromStart.data.first().globalOrdinal)
            val all = mutableListOf<FolderPageItem>()
            var load = source.load(PagingSource.LoadParams.Refresh(opened.resolvedTarget, 60, false))
            while (true) {
                val page = load as PagingSource.LoadResult.Page
                all += page.data
                val next = page.nextKey ?: break
                load = source.load(PagingSource.LoadParams.Append(next, 60, false))
            }
            assertEquals(260, all.size)
            assertEquals(260, all.map { it.entry.stableKey }.distinct().size)
            assertTrue(all.take(130).all { it.entry is FolderEntry.Directory })
            val names = all.take(130).map { (it.entry as FolderEntry.Directory).id.name }
            assertEquals(names.sortedWith(java.text.Collator.getInstance(java.util.Locale.ENGLISH)), names)
            val target = all[210]
            val position = (target.entry as FolderEntry.Media).item.position
            val restored = reader.open(query("Pictures/"), FolderTarget.Media(position, 0)).getOrNull()!!
            assertEquals(target.entry.stableKey, restored.resolvedTarget!!.entry.stableKey)
            assertEquals(210, restored.resolvedTarget!!.globalOrdinal)
            assertTrue(restored.initialItems.any { it.entry.stableKey == target.entry.stableKey })
            val headers = restored.initialItems.mapNotNull { (it.entry as? FolderEntry.Media)?.item }
                .filter { it.startsEpochDay }.map { it.media.key.volumeName to it.epochDay }
            assertEquals(headers.distinct(), headers)
        } finally { db.close() }
    }

    @Test fun deletedRootMediaAnchorResolvesAfterThenBeforeWithTheExactOrdinal() = runBlocking {
        val db = database()
        try {
            seed(db, listOf("", ""))
            val reader = RoomFolderReader(db, Dispatchers.IO)
            fun missing(instant: Long) = com.mudlej.mjgallery.domain.media.TimelinePosition(
                instant,
                instant / 1000,
                com.mudlej.mjgallery.domain.media.MediaKey.create(
                    "external_primary",
                    MediaKind.IMAGE,
                    99,
                ).getOrNull()!!,
            )
            for (position in listOf(missing(1_500), missing(500))) {
                val opened = reader.open(query(), FolderTarget.Media(position, 0)).getOrNull()!!
                val resolved = requireNotNull(opened.resolvedTarget)
                assertEquals(1L, (resolved.entry as FolderEntry.Media).item.media.key.mediaStoreId)
                assertEquals(2, resolved.globalOrdinal)
            }
        } finally {
            db.close()
        }
    }

    @Test fun emptyFolderPagingRefreshWithNoAnchorReturnsAnEmptyTerminalPage() = runBlocking {
        val db = database()
        try {
            seed(db, emptyList())
            val snapshot = requireNotNull(db.albumDao().presentationSnapshot())
            val listing = FolderListing(db, snapshot, query()).apply { prepare() }
            val page = FolderPagingSource(listing, emptyList(), Dispatchers.IO)
                .load(PagingSource.LoadParams.Refresh(null, 60, false)) as PagingSource.LoadResult.Page
            assertTrue(page.data.isEmpty())
            assertNull(page.prevKey)
            assertNull(page.nextKey)
        } finally { db.close() }
    }

    @Test fun oldestFirstReversesOnlyTheLooseMediaAndPagesBothWaysWithExactOrdinals() = runBlocking {
        val db = database()
        try {
            val day = 86_400_000L
            val dao = db.libraryDao()
            suspend fun publish(removed: Set<Long>) {
                val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
                dao.insertStaging((1L..5L).map { row(epoch, it, "Pictures/Folder$it/") } + (0 until 150).map { index ->
                    val id = 101L + index
                    row(epoch, id, "Pictures/").copy(timelineInstant = index / 10 * day + index % 10 / 4 * 1_000L, dateAdded = id / 2)
                }.filterNot { it.mediaStoreId in removed })
                assertTrue(dao.publishSnapshot("folders", epoch,
                    listOf(VolumeCheckpointEntity("external_primary", "v1", 1, true, ReconcileState.READY, epoch))))
            }
            publish(emptySet())
            val reader = RoomFolderReader(db, Dispatchers.IO)
            val newestQuery = query("Pictures/")
            val oldestQuery = newestQuery.copy(direction = TimelineDirection.OLDEST_FIRST)
            val newest = pageForward(db, newestQuery)
            val oldestOpened = reader.open(oldestQuery).getOrNull()!!
            assertEquals(oldestQuery, oldestOpened.query)
            assertEquals(newest.take(5).map { it.entry.stableKey }, oldestOpened.initialItems.take(5).map { it.entry.stableKey })
            assertEquals(0, oldestOpened.resolvedTarget!!.globalOrdinal)

            val newestMedia = newest.drop(5).map { (it.entry as FolderEntry.Media).item }
            val middle = newestMedia.reversed()[70].position
            val restored = reader.open(oldestQuery, FolderTarget.Media(middle, 0)).getOrNull()!!
            assertEquals(75, restored.resolvedTarget!!.globalOrdinal)
            assertEquals(70, (restored.resolvedTarget!!.entry as FolderEntry.Media).item.globalOrdinal)
            assertEquals(60, restored.initialItems.size)

            val listing = FolderListing(db, db.albumDao().presentationSnapshot()!!, oldestQuery)
                .apply { prepare() }
            val source = FolderPagingSource(listing, emptyList(), Dispatchers.IO)
            val window = source.load(PagingSource.LoadParams.Refresh(restored.resolvedTarget, 60, false)) as PagingSource.LoadResult.Page
            assertEquals(window.data.first().globalOrdinal, window.itemsBefore)
            val oldest = window.data.toMutableList()
            var next = window.nextKey
            while (next != null) {
                val page = source.load(PagingSource.LoadParams.Append(next, 60, false)) as PagingSource.LoadResult.Page
                oldest += page.data
                next = page.nextKey
            }
            var previous = window.prevKey
            while (previous != null) {
                val page = source.load(PagingSource.LoadParams.Prepend(previous, 60, false)) as PagingSource.LoadResult.Page
                oldest.addAll(0, page.data)
                previous = page.prevKey
            }
            assertEquals(pageForward(db, oldestQuery).map { it.entry.stableKey to it.globalOrdinal },
                oldest.map { it.entry.stableKey to it.globalOrdinal })
            assertEquals((0 until 155).toList(), oldest.map { it.globalOrdinal })
            assertEquals(newest.take(5).map { it.entry.stableKey }, oldest.take(5).map { it.entry.stableKey })
            val oldestMedia = oldest.drop(5).map { (it.entry as FolderEntry.Media).item }
            assertEquals(newestMedia.map { it.position }.reversed(), oldestMedia.map { it.position })
            assertEquals((0 until 150).toList(), oldestMedia.map { it.globalOrdinal })
            assertEquals(oldestMedia.indices.map { it == 0 || oldestMedia[it].epochDay != oldestMedia[it - 1].epochDay },
                oldestMedia.map { it.startsEpochDay })

            fun missing(instant: Long) = com.mudlej.mjgallery.domain.media.TimelinePosition(instant, 0,
                com.mudlej.mjgallery.domain.media.MediaKey.create("external_primary", MediaKind.IMAGE, 9_999).getOrNull()!!)
            suspend fun resolvedMedia(position: com.mudlej.mjgallery.domain.media.TimelinePosition) =
                (reader.open(oldestQuery, FolderTarget.Media(position, 0)).getOrNull()!!.resolvedTarget!!.entry as FolderEntry.Media).item
            assertEquals(oldestMedia[10].position, resolvedMedia(missing(day - 1)).position)
            assertEquals(10, resolvedMedia(missing(day - 1)).globalOrdinal)
            assertEquals(149, resolvedMedia(missing(40 * day)).globalOrdinal)
            assertEquals(0, resolvedMedia(missing(0)).globalOrdinal)

            val removed = listOf(oldestMedia[0], oldestMedia[75], oldestMedia[149])
            publish(removed.mapTo(mutableSetOf()) { it.media.key.mediaStoreId })
            suspend fun survivor(query: FolderQuery, position: com.mudlej.mjgallery.domain.media.TimelinePosition) =
                reader.open(query, FolderTarget.Media(position, 0)).getOrNull()!!.resolvedTarget!!
            assertEquals(152, reader.open(oldestQuery).getOrNull()!!.itemCount)
            val afterOldest = survivor(oldestQuery, removed[0].position)
            assertEquals(oldestMedia[1].position, (afterOldest.entry as FolderEntry.Media).item.position)
            assertEquals(5 to 0, afterOldest.globalOrdinal to (afterOldest.entry as FolderEntry.Media).item.globalOrdinal)
            val afterMiddle = survivor(oldestQuery, removed[1].position)
            assertEquals(oldestMedia[76].position, (afterMiddle.entry as FolderEntry.Media).item.position)
            assertEquals(79 to 74, afterMiddle.globalOrdinal to (afterMiddle.entry as FolderEntry.Media).item.globalOrdinal)
            val afterNewest = survivor(oldestQuery, removed[2].position)
            assertEquals(oldestMedia[148].position, (afterNewest.entry as FolderEntry.Media).item.position)
            assertEquals(151 to 146, afterNewest.globalOrdinal to (afterNewest.entry as FolderEntry.Media).item.globalOrdinal)
            val newestSurvivor = survivor(newestQuery, removed[1].position)
            assertEquals(oldestMedia[74].position, (newestSurvivor.entry as FolderEntry.Media).item.position)
            assertEquals(73, (newestSurvivor.entry as FolderEntry.Media).item.globalOrdinal)
        } finally { db.close() }
    }

    @Test fun oldestFirstRootKeepsVolumesAndFoldersInPlaceAndWalksBackAcrossVolumes() = runBlocking {
        val db = database()
        try {
            val dao = db.libraryDao()
            val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
            dao.insertStaging(listOf("external_primary", "card").flatMap { volume ->
                (listOf(row(epoch, 1, "Pictures/")) + (10L..14L).map { row(epoch, it, if (it % 2L == 0L) "" else null) })
                    .map { it.copy(volumeName = volume) }
            })
            assertTrue(dao.publishSnapshot("folders", epoch, listOf("external_primary", "card").map {
                VolumeCheckpointEntity(it, "v1", 1, true, ReconcileState.READY, epoch)
            }))
            val oldestQuery = query().copy(direction = TimelineDirection.OLDEST_FIRST)
            val forward = pageForward(db, oldestQuery)
            fun describe(items: List<FolderPageItem>) = items.map {
                when (val entry = it.entry) {
                    is FolderEntry.Volume -> "volume:${entry.volumeName}"
                    is FolderEntry.Directory -> "folder:${entry.id.volumeName}"
                    is FolderEntry.Media -> "${entry.item.media.key.volumeName}:${entry.item.media.key.mediaStoreId}:${entry.item.globalOrdinal}"
                }
            }
            assertEquals(listOf("external_primary", "card").flatMap { volume ->
                listOf("volume:$volume", "folder:$volume") + (10L..14L).mapIndexed { index, id -> "$volume:$id:$index" }
            }, describe(forward))
            assertEquals(describe(pageForward(db, query())).map { it.substringBeforeLast(':') }.filter { it.startsWith("card:1") }.reversed(),
                describe(forward).map { it.substringBeforeLast(':') }.filter { it.startsWith("card:1") })

            val listing = FolderListing(db, db.albumDao().presentationSnapshot()!!, oldestQuery)
                .apply { prepare() }
            val backward = mutableListOf(forward.last())
            while (backward.first().globalOrdinal > 0) backward.addAll(0, listing.before(backward.first(), 3))
            assertEquals(describe(forward), describe(backward))
            assertEquals(forward.map { it.globalOrdinal }, backward.map { it.globalOrdinal })
        } finally { db.close() }
    }

    private suspend fun pageForward(db: LibraryDatabase, query: FolderQuery): List<FolderPageItem> {
        val listing = FolderListing(db, db.albumDao().presentationSnapshot()!!, query).apply { prepare() }
        val source = FolderPagingSource(listing, emptyList(), Dispatchers.IO)
        val all = mutableListOf<FolderPageItem>()
        var load = source.load(PagingSource.LoadParams.Refresh(null, 60, false))
        while (true) {
            val page = load as PagingSource.LoadResult.Page
            all += page.data
            val next = page.nextKey ?: break
            load = source.load(PagingSource.LoadParams.Append(next, 60, false))
        }
        return all
    }

    private fun database() = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java)
        .addCallback(COLLECTION_PROJECTION_CALLBACK).build()

    private fun folderChildrenPlan(database: LibraryDatabase, revision: Long): List<String> {
        val explained = com.mudlej.mjgallery.library.db.FolderSql.CHILDREN_EN_START
            .replace(":expectedRevision", revision.toString())
            .replace(":volumeName", "'external_primary'")
            .replace(":parent", "'Pictures/'")
            .replace(":limit", "60")
        return database.query("EXPLAIN QUERY PLAN $explained", emptyArray()).use { cursor ->
            buildList {
                val detail = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) add(cursor.getString(detail))
            }
        }
    }

    private fun folderExactPlan(database: LibraryDatabase, revision: Long): List<String> {
        val explained = com.mudlej.mjgallery.library.db.FolderSql.CHILD_EXACT
            .replace(":expectedRevision", revision.toString())
            .replace(":volumeName", "'external_primary'")
            .replace(":parent", "'Pictures/'")
            .replace(":relativePath", "'Pictures/Folder0/'")
        return database.query("EXPLAIN QUERY PLAN $explained", emptyArray()).use { cursor ->
            buildList {
                val detail = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) add(cursor.getString(detail))
            }
        }
    }

    private fun query(path: String? = null) = FolderQuery(path?.let { FolderId("external_primary", it) }, "en", "UTC")

    private suspend fun seed(db: LibraryDatabase, paths: List<String?>, secondVolume: Boolean = false) {
        val dao = db.libraryDao()
        val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
        val rows = paths.mapIndexed { i, path -> row(epoch, i + 1L, path) }
        dao.insertStaging(rows + if (secondVolume) listOf(row(epoch, 1, "Pictures/Trips/").copy(volumeName = "card")) else emptyList())
        val volumes = if (secondVolume) listOf("external_primary", "card") else listOf("external_primary")
        assertTrue(dao.publishSnapshot("folders", epoch, volumes.map { VolumeCheckpointEntity(it, "v1", 1, true, ReconcileState.READY, epoch) }))
    }

    private fun row(epoch: Long, id: Long, path: String?) = ReconcileStagingEntity(
        runId = "folders", volumeName = "external_primary", kind = MediaKind.IMAGE, mediaStoreId = id,
        relativePath = path, displayName = "$id.jpg", mimeType = "image/jpeg", width = 32, height = 32,
        durationMillis = 0, timelineInstant = id * 1000, dateAdded = id, generationModified = 1,
        size = 128, candidateAccessEpoch = epoch,
    )
}
