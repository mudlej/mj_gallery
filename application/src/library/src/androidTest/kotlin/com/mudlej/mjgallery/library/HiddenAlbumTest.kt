package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.MediaItemEntity
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.TimelineSeekStatus
import com.mudlej.mjgallery.library.db.publishMissingFolderSortKeys
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HiddenAlbumTest {
    private val primary = "external_primary"
    private val card = "1234-5678"
    private val camera = "DCIM/Camera/"
    private val private = "Pictures/Private/"
    private val sub = "Pictures/Private/Sub/"
    private val other = "Pictures/Other/"
    private val day = 86_400_000L
    private val album = AlbumId(primary, private)

    @Test fun hidingAndUnhidingWriteOneRecordAndEveryCountStaysExact(): Unit = runBlocking {
        for (threshold in listOf(Int.MAX_VALUE, 0)) {
            val library = Library(threshold)
            try {
                val projection = library.projection()
                val revision = library.revision()
                assertEquals(4, library.hidden.hideAlbum(album))
                assertEquals(0, library.hidden.hideAlbum(album))
                assertEquals(0, library.count("hidden_item"))
                assertEquals(projection, library.projection())
                assertTrue(library.revision() > revision)
                library.assertConsistent()
                assertEquals(TimelineSeekStatus.READY, library.database.timelineDao().dayState()!!.status)
                val folders = library.database.folderDao()
                val now = library.revision()
                assertEquals(1, folders.node(now, primary, private)!!.itemCount)
                assertEquals(0, folders.node(now, primary, private)!!.directItemCount)
                assertEquals(3, folders.descendantCount(now, primary, "Pictures/"))
                assertEquals(0, folders.directCount(now, primary, private))
                assertTrue(library.database.albumDao().catalogStart(now, 50).none { it.volumeName == primary && it.relativePath == private })

                assertEquals(4, library.hidden.unhideAlbum(album))
                assertEquals(0, library.hidden.unhideAlbum(album))
                assertEquals(projection, library.projection())
                library.assertConsistent()
                assertEquals(TimelineSeekStatus.READY, library.database.timelineDao().dayState()!!.status)
                assertEquals(0, library.count("hidden_album"))
            } finally { library.close() }
        }
    }

    @Test fun rowsArrivingInAHiddenAlbumByEveryCommitPathAreHiddenAndRowsLeavingItShowAgain(): Unit = runBlocking {
        val library = Library(Int.MAX_VALUE)
        try {
            library.hidden.hideAlbum(album)
            library.settleDays()
            val revision = library.revision()
            library.commitExact(row(30, private))
            assertEquals(revision, library.revision())
            library.assertHidden(30, true)

            library.commitDelta(listOf(row(31, private), library.current.getValue(9).copy(relativePath = private)))
            library.assertHidden(31, true)
            library.assertHidden(9, true)
            assertEquals(TimelineSeekStatus.READY, library.database.timelineDao().dayState()!!.status)

            library.commitExact(library.current.getValue(1).copy(relativePath = private))
            library.assertHidden(1, true)
            library.commitExact(library.current.getValue(5).copy(relativePath = other))
            library.assertHidden(5, false)
            library.commitDelta(listOf(library.current.getValue(6).copy(relativePath = other)))
            library.assertHidden(6, false)
            assertEquals(TimelineSeekStatus.READY, library.database.timelineDao().dayState()!!.status)

            library.republish(row(32, private))
            library.assertHidden(32, true)
            library.replaceVolume(row(33, private))
            library.assertHidden(33, true)
            library.publishInBackground(row(34, private))
            library.assertHidden(34, true)
            library.settleDays()
            library.commitExact(row(35, private).copy(dateAdded = 9_000))
            library.commitExact(library.current.getValue(35).copy(dateAdded = 9_001))
            library.assertHidden(35, true)
            library.commitDelta(listOf(library.current.getValue(7).copy(relativePath = other)), drop = listOf(8L))
            library.assertHidden(7, false)
            assertEquals(TimelineSeekStatus.READY, library.database.timelineDao().dayState()!!.status)

            assertEquals(0, library.count("hidden_item"))
            assertEquals(listOf(1L, 9L, 30L, 31L, 32L, 33L, 34L, 35L), library.albumIds())
            assertEquals(8, library.hidden.read().getOrNull()!!.albums.single().itemCount)
            assertTrue(library.hidden.read().getOrNull()!!.items.isEmpty())
            library.hidden.unhideAlbum(album)
            library.assertConsistent()
            assertEquals(TimelineSeekStatus.READY, library.database.timelineDao().dayState()!!.status)
        } finally { library.close() }
    }

    @Test fun anItemHiddenOneByOneInsideAHiddenAlbumIsCountedOnceAndStaysHiddenAfterTheAlbum(): Unit = runBlocking {
        val library = Library(Int.MAX_VALUE)
        try {
            assertEquals(2, library.hidden.hide(listOf(key(primary, 6), key(primary, 2))))
            assertEquals(3, library.hidden.hideAlbum(album))
            library.assertConsistent()
            val content = library.hidden.read().getOrNull()!!
            assertEquals(listOf(2L), content.items.map { it.media.key.mediaStoreId })
            assertEquals(4, content.albums.single().itemCount)
            assertEquals(key(primary, 7), content.albums.single().cover?.key)
            assertEquals(1, library.hidden.hide(listOf(key(primary, 7))))
            assertEquals(0, library.hidden.unhide(listOf(key(primary, 6), key(primary, 7))))
            library.assertConsistent()
            assertEquals(TimelineSeekStatus.READY, library.database.timelineDao().dayState()!!.status)

            assertEquals(2, library.hidden.unhideAlbum(album))
            library.assertConsistent()
            assertEquals(listOf(2L, 6L, 7L), library.hidden.read().getOrNull()!!.items.map { it.media.key.mediaStoreId }.sorted())
            assertEquals(TimelineSeekStatus.READY, library.database.timelineDao().dayState()!!.status)
        } finally { library.close() }
    }

    @Test fun anEmptyHiddenAlbumStaysRecordedAndHidesOnlyItsOwnVolume(): Unit = runBlocking {
        val library = Library(Int.MAX_VALUE)
        try {
            val empty = AlbumId(primary, "Pictures/Later/")
            val revision = library.revision()
            assertEquals(0, library.hidden.hideAlbum(empty))
            assertEquals(revision, library.revision())
            assertEquals(listOf(HiddenAlbum(empty, 0, null)), library.hidden.read().getOrNull()!!.albums)
            assertEquals(0, library.hidden.prune())
            assertEquals(0, library.hidden.hideAlbum(AlbumId(primary, "")))
            assertEquals(1, library.count("hidden_album"))

            library.commitExact(row(50, "Pictures/Later/"))
            library.commitExact(row(51, "Pictures/Later/", volume = card))
            library.assertHidden(50, true, empty)
            assertEquals(1, library.hidden.read().getOrNull()!!.albums.single().itemCount)
            val now = library.revision()
            assertEquals(listOf("$card Pictures/Later/ 1"), library.database.albumDao().catalogStart(now, 50)
                .filter { it.relativePath == "Pictures/Later/" }.map { "${it.volumeName} ${it.relativePath} ${it.itemCount}" })

            assertEquals(2, library.hidden.hideAlbum(AlbumId(card, private)))
            assertEquals(2, library.hidden.read().getOrNull()!!.albums.size)
            library.assertConsistent()
            library.republish(row(52, "Pictures/Later/"))
            library.assertConsistent()
            assertEquals(2, library.hidden.read().getOrNull()!!.albums.single { it.album == empty }.itemCount)
            library.database.libraryDao().gateMountedVolumes(setOf(primary))
            assertEquals(listOf(empty), library.hidden.read().getOrNull()!!.albums.map { it.album })
        } finally { library.close() }
    }

    @Test fun aHideReportsExactlyWhatItChanged(): Unit = runBlocking {
        for (threshold in listOf(Int.MAX_VALUE, 0)) {
            val library = Library(threshold)
            try {
                assertEquals(setOf(key(primary, 2), key(card, 21)),
                    library.hidden.hideChanged(listOf(key(primary, 2), key(primary, 9_999), key(card, 21))).toSet())
                assertTrue(library.hidden.hideAlbumChanged(album))
                assertFalse(library.hidden.hideAlbumChanged(album))
                assertFalse(library.hidden.hideAlbumChanged(AlbumId(primary, "")))
                assertTrue(library.hidden.hideAlbumChanged(AlbumId(primary, "Pictures/Later/")))
            } finally { library.close() }
        }
    }

    @Test fun aHideStillReportsWhatItChangedWhenTheRefreshAfterItFails(): Unit = runBlocking {
        val library = Library(Int.MAX_VALUE)
        try {
            val recorded = mutableListOf<com.mudlej.mjgallery.diagnostics.DiagnosticEvent>()
            val sink = object : com.mudlej.mjgallery.diagnostics.DiagnosticSink {
                override fun record(event: com.mudlej.mjgallery.diagnostics.DiagnosticEvent) { recorded += event }
            }
            val failing = RoomHiddenMedia(library.database, Int.MAX_VALUE, sink) { throw android.database.sqlite.SQLiteException("busy") }
            assertEquals(listOf(key(primary, 2)), failing.hideChanged(listOf(key(primary, 2))))
            assertTrue(failing.hideAlbumChanged(album))
            assertEquals(2, recorded.size)
        } finally { library.close() }
    }

    @Test fun theSingleItemHiddenCheckAnswersForVisibleAndBothKindsOfHidden(): Unit = runBlocking {
        val library = Library(Int.MAX_VALUE)
        try {
            assertFalse(library.hidden.isHidden(key(primary, 3), AlbumId(primary, camera)).getOrNull()!!)
            assertFalse(library.hidden.isHidden(key(primary, 5), album).getOrNull()!!)
            library.hidden.hide(listOf(key(primary, 2)))
            assertTrue(library.hidden.isHidden(key(primary, 2), AlbumId(primary, camera)).getOrNull()!!)
            assertFalse(library.hidden.isHidden(key(primary, 3), AlbumId(primary, camera)).getOrNull()!!)
            library.hidden.hideAlbum(album)
            assertTrue(library.hidden.isHidden(key(primary, 5), album).getOrNull()!!)
            assertTrue(library.hidden.isHidden(key(primary, 6), album).getOrNull()!!)
            assertFalse(library.hidden.isHidden(key(primary, 11), AlbumId(primary, sub)).getOrNull()!!)
            assertFalse(library.hidden.isHidden(key(primary, 3), AlbumId(primary, camera)).getOrNull()!!)
            assertFalse(library.hidden.isHidden(key(card, 21), AlbumId(card, private)).getOrNull()!!)
        } finally { library.close() }
    }

    @Test fun theHiddenReadsTheViewerAndTheSelectionAgree(): Unit = runBlocking {
        val library = Library(Int.MAX_VALUE)
        try {
            library.hidden.hide(listOf(key(primary, 2), key(primary, 9), key(card, 21), key(primary, 6)))
            library.hidden.hideAlbum(album)
            val content = library.hidden.read().getOrNull()!!
            val items = content.items.map { it.media }
            assertEquals(listOf(key(primary, 2), key(primary, 9), key(card, 21)), items.map { it.key })
            val albumItems = readHiddenAlbum(library.database, album).getOrNull()!!
            assertEquals(listOf(7L, 6L, 5L, 8L).map { key(primary, it) }, albumItems.map { it.key })
            assertEquals(albumItems.first(), content.albums.single().cover)
            assertEquals(HiddenAlbumContent(albumItems, 1), library.hidden.readHiddenAlbumContent(album).getOrNull()!!)
            assertEquals(3, library.hidden.readHiddenAlbumContent(album).getOrNull()!!.unhideCount)
            assertEquals(library.database.albumDao().catalogIdentities(library.revision()).map { AlbumId(it.volumeName, it.relativePath) }
                .toSet(), content.catalogAlbums.toSet())
            assertTrue(content.catalogAlbums.isNotEmpty() && album !in content.catalogAlbums)
            assertEquals(items, library.viewerOrder(MediaCollectionMembership.Hidden(), items.first()))
            assertEquals(albumItems, library.viewerOrder(MediaCollectionMembership.Hidden(album), albumItems.first()))
            val keys = (items + albumItems).map(MediaTile::key)
            assertEquals(keys.toSet(), readHiddenSelection(library.database, keys + key(primary, 3)).getOrNull()!!.map { it.key }.toSet())
            assertTrue(library.viewerOrder(MediaCollectionMembership.Timeline, null).none { it.key in keys })
            val revision = library.revision()
            assertNull(library.database.timelineDao().activeRow(revision, primary, MediaKind.IMAGE, 7))
            assertEquals(0, library.database.albumDao().contentCount(revision, primary, private))
            assertEquals(0, library.database.folderDao().directCount(revision, primary, private))
        } finally { library.close() }
    }

    private inner class Library(threshold: Int) {
        val fixture = TimelineReaderRoomFixture()
        val database = fixture.database
        val hidden = RoomHiddenMedia(database, threshold) {}
        val current = LinkedHashMap<Long, ReconcileStagingEntity>()
        var epoch = 0L
        private var generation = 1L

        init {
            seedRows().forEach { current[it.mediaStoreId] = it }
            runBlocking {
                epoch = fixture.publish(current.values.toList())
                settleDays()
            }
        }

        fun close() = fixture.close()

        suspend fun revision() = database.timelineDao().presentationSnapshot()!!.presentationRevision

        suspend fun settleDays() {
            RoomTimelineReader(database, database.timelineDao())
                .prepareNavigation(TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")).getOrNull()!!
            assertEquals(TimelineSeekStatus.READY, database.timelineDao().dayState()!!.status)
        }

        suspend fun commitExact(row: ReconcileStagingEntity) {
            current[row.mediaStoreId] = row
            assertTrue(database.libraryDao().commitExact(epoch, FULL_ACCESS, fixture.volume(row.volumeName, epoch).copy(durableGeneration = generation),
                MediaItemEntity(row.volumeName, row.kind, row.mediaStoreId, row.relativePath, row.displayName, row.mimeType, 1, 1, 0,
                    row.timelineInstant, row.dateAdded, row.generationModified, 1, epoch), row.kind, row.mediaStoreId))
            assertConsistent()
        }

        suspend fun commitDelta(rows: List<ReconcileStagingEntity>, drop: List<Long> = emptyList()) {
            rows.forEach { current[it.mediaStoreId] = it }
            drop.forEach { current.remove(it) }
            generation++
            val run = "delta-$generation"
            database.libraryDao().insertStaging(rows.map { it.copy(runId = run, candidateAccessEpoch = epoch, generationModified = generation) })
            assertTrue(database.libraryDao().commitCanonicalDelta(run, epoch, FULL_ACCESS,
                volumeFence = fixture.volume(primary, epoch).copy(durableGeneration = generation),
                activeIds = mapOf(MediaKind.IMAGE to current.values.filter { it.volumeName == primary }.map { it.mediaStoreId }.toSet())))
            assertConsistent()
        }

        suspend fun republish(row: ReconcileStagingEntity) {
            current[row.mediaStoreId] = row
            epoch = fixture.publish(current.values.toList())
            generation = 1
            assertConsistent()
        }

        suspend fun replaceVolume(row: ReconcileStagingEntity) {
            current[row.mediaStoreId] = row
            val run = "replace-$epoch"
            database.libraryDao().insertStaging(current.values.filter { it.volumeName == primary }.map { it.copy(runId = run, candidateAccessEpoch = epoch) })
            assertTrue(database.libraryDao().commitVolumeReplacement(run, epoch, FULL_ACCESS, fixture.volume(primary, epoch)))
            assertConsistent()
        }

        suspend fun publishInBackground(row: ReconcileStagingEntity) {
            current[row.mediaStoreId] = row
            val run = "background-$epoch"
            database.libraryDao().insertStaging(current.values.map { it.copy(runId = run, candidateAccessEpoch = epoch) })
            assertTrue(database.libraryDao().publishBackgroundSnapshot(run, epoch, FULL_ACCESS,
                listOf(fixture.volume(primary, epoch), fixture.volume(card, epoch))))
            assertConsistent()
        }

        suspend fun assertHidden(id: Long, hiddenNow: Boolean, inAlbum: AlbumId = album) {
            val revision = revision()
            assertEquals(hiddenNow, database.timelineDao().activeRow(revision, primary, MediaKind.IMAGE, id) == null)
            assertEquals(hiddenNow, readHiddenAlbum(database, inAlbum).getOrNull()!!.any { it.key.mediaStoreId == id })
            assertTrue(hidden.read().getOrNull()!!.items.none { it.media.key.mediaStoreId == id })
            assertEquals(!hiddenNow, viewerOrder(MediaCollectionMembership.Timeline, null).any { it.key.mediaStoreId == id })
        }

        fun albumIds() = rows("SELECT mediaStoreId FROM media_item WHERE volumeName = '$primary' AND relativePath = '$private' ORDER BY 1")
            .map(String::toLong)

        suspend fun viewerOrder(membership: MediaCollectionMembership, first: MediaTile?) = withContext(Dispatchers.Main) {
            val anchor = first?.let { TimelinePosition(it.timelineInstant, it.dateAdded, it.key) }
                ?: TimelinePosition(Long.MAX_VALUE, Long.MAX_VALUE, key(primary, 0))
            val window = requireNotNull(RoomViewerReader(database).observe(MediaCollection(membership), anchor).first().getOrNull())
            listOfNotNull(window.current) + window.after
        }

        fun projection() = PROJECTION.map(::rows)

        suspend fun assertConsistent() {
            database.libraryDao().publishMissingFolderSortKeys()
            val revision = revision()
            val visible = rows("SELECT m.volumeName, m.relativePath, m.timelineInstant $VISIBLE")
            val snapshot = database.timelineDao().presentationSnapshot()!!
            assertEquals(visible.size, snapshot.itemCount)
            assertEquals(visible.size, database.libraryDao().timelineCount())
            assertEquals(visible.size, database.timelineDao().newestRows(revision, 1_000).size)
            assertEquals(visible.size, database.timelineDao().newestRowsBeforeCount(revision, Long.MAX_VALUE, Long.MAX_VALUE, "~",
                MediaKind.VIDEO, Long.MAX_VALUE))
            assertEquals(rows("SELECT m.volumeName, m.relativePath, COUNT(*) $VISIBLE AND m.relativePath IS NOT NULL GROUP BY 1, 2 ORDER BY 1, 2"),
                database.albumDao().catalogStart(revision, 100).map { "${it.volumeName}, ${it.relativePath}, ${it.itemCount}" }
                    .sorted())
            assertEquals(rows("SELECT m.volumeName, m.relativePath, COUNT(*) FROM media_item AS m WHERE m.relativePath IS NOT NULL " +
                "$NOT_HIDDEN GROUP BY 1, 2 ORDER BY 1, 2"), rows("SELECT volumeName, relativePath, itemCount FROM album_aggregate ORDER BY 1, 2"))
            val paths = visible.map { it.split(", ") }.groupingBy { it[0] to it[1] }.eachCount()
            val folders = paths.keys.flatMap { (volume, path) -> ancestors(path).map { volume to it } }.toSet() +
                (primary to private) + (card to private) + (primary to "Pictures/Later/")
            for ((volume, folder) in folders) {
                val expected = paths.filterKeys { it.first == volume && it.second.startsWith(folder) }.values.sum()
                assertEquals("$volume $folder", expected, database.folderDao().descendantCount(revision, volume, folder))
                assertEquals("$volume $folder", expected.takeIf { it > 0 }, database.folderDao().node(revision, volume, folder)?.itemCount)
                assertEquals("$volume $folder", paths[volume to folder] ?: 0, database.folderDao().directCount(revision, volume, folder))
            }
            val days = database.timelineDao().dayState()!!
            if (days.status == TimelineSeekStatus.READY) {
                assertEquals(snapshot.presentationRevision, days.presentationRevision)
                assertEquals(rows("SELECT m.timelineInstant / $day, COUNT(*) $VISIBLE GROUP BY 1 ORDER BY 1"),
                    database.timelineDao().dayRows().filter { it.itemCount > 0 }.sortedBy { it.epochDay }.map { "${it.epochDay}, ${it.itemCount}" })
            }
        }

        private fun ancestors(path: String) = buildList {
            add("")
            var at = 0
            while (true) {
                val slash = path.indexOf('/', at)
                if (slash < 0) break
                add(path.substring(0, slash + 1))
                at = slash + 1
            }
        }

        fun count(from: String) = database.query("SELECT COUNT(*) FROM $from", emptyArray()).use { it.moveToFirst(); it.getInt(0) }

        fun rows(sql: String): List<String> = database.query(sql, emptyArray()).use { cursor ->
            buildList { while (cursor.moveToNext()) add((0 until cursor.columnCount).joinToString { cursor.getString(it) ?: "null" }) }
        }
    }

    private fun seedRows() = (1L..11L).map { id -> row(id, when { id <= 4 -> camera; id <= 8 -> private; id <= 10 -> other; else -> sub }) } +
        listOf(row(20, private, volume = card), row(21, private, volume = card), row(22, camera, volume = card))

    private fun row(id: Long, path: String, volume: String = primary) = ReconcileStagingEntity(
        runId = "fixture", volumeName = volume, kind = MediaKind.IMAGE, mediaStoreId = id, relativePath = path,
        displayName = "$id", mimeType = "image/jpeg", width = 1, height = 1, durationMillis = 0,
        timelineInstant = (id % 4) * day + id * 60_000, dateAdded = id + 100, generationModified = 1, size = 1, candidateAccessEpoch = 0,
    )

    private fun key(volume: String, id: Long) = requireNotNull(MediaKey.create(volume, MediaKind.IMAGE, id).getOrNull())

    private companion object {
        const val NOT_HIDDEN = """
            AND NOT EXISTS (SELECT 1 FROM hidden_item AS h WHERE h.volumeName = m.volumeName AND h.kind = m.kind
                AND h.mediaStoreId = m.mediaStoreId AND h.dateAdded = m.dateAdded)
        """
        const val VISIBLE = """
            FROM media_item AS m JOIN volume_checkpoint AS v ON v.volumeName = m.volumeName AND v.mounted = 1
            WHERE NOT EXISTS (SELECT 1 FROM hidden_album AS ha WHERE ha.volumeName = m.volumeName AND ha.relativePath = m.relativePath)
        """ + NOT_HIDDEN
        val PROJECTION = listOf(
            "SELECT * FROM album_aggregate ORDER BY volumeName, relativePath",
            "SELECT * FROM folder_node ORDER BY volumeName, relativePath",
            "SELECT * FROM folder_membership ORDER BY folderVolumeName, folderRelativePath, kind, mediaStoreId",
            "SELECT volumeName, kind, mediaStoreId FROM hidden_item ORDER BY 1, 2, 3",
        )
    }
}
