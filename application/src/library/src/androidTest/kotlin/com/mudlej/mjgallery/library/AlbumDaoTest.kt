package com.mudlej.mjgallery.library

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import com.mudlej.mjgallery.library.db.descendingTimelineComponent
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumDaoTest {
    private lateinit var database: LibraryDatabase

    @Before
    fun createDatabase() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LibraryDatabase::class.java,
        ).build()
    }

    @After
    fun closeDatabase() = database.close()

    @Test
    fun exactPhysicalAlbumsStaySeparateAndUseSameAlbumNewestCover() = runBlocking {
        val epoch = publish(
            row("external_primary", "DCIM/Camera/", MediaKind.IMAGE, 1, 500, 50),
            row("external_primary", "DCIM/Camera/", MediaKind.VIDEO, 2, 600, 60),
            row("card", "DCIM/Camera/", MediaKind.IMAGE, 3, 700, 70),
            row("external_primary", "DCIM/Camera/Child/", MediaKind.IMAGE, 4, 800, 80),
            row("external_primary", "Pictures/Screenshots/", MediaKind.IMAGE, 5, 100, 10),
            row("external_primary", "Pictures/Other/", MediaKind.IMAGE, 6, 900, 90),
            row("external_primary", "Pictures/Hidden/", MediaKind.IMAGE, 7, 1_000, 100)
                .copy(isPending = true),
            row("external_primary", "Pictures/Trashed/", MediaKind.IMAGE, 8, 1_100, 110)
                .copy(isTrashed = true),
            row("external_primary", null, MediaKind.IMAGE, 9, 1_200, 120),
        )
        val snapshot = requireNotNull(database.albumDao().presentationSnapshot())
        assertEquals(epoch, snapshot.accessEpoch)
        val albums = database.albumDao().catalogPage(snapshot.presentationRevision, 20, 0)

        assertEquals(5, albums.size)
        assertEquals("DCIM/Camera/", albums[0].relativePath)
        assertEquals("card", albums[0].volumeName)
        assertEquals("DCIM/Camera/", albums[1].relativePath)
        assertEquals("external_primary", albums[1].volumeName)
        assertEquals(2, albums[1].itemCount)
        assertEquals(2L, albums[1].coverMediaStoreId)
        assertEquals("Pictures/Screenshots/", albums[2].relativePath)
        assertEquals("Pictures/Other/", albums[3].relativePath)
        assertEquals("DCIM/Camera/Child/", albums[4].relativePath)
        assertNotEquals(albums[1].coverMediaStoreId, albums[4].coverMediaStoreId)
    }

    @Test
    fun albumContentPagesKeepTimelineOrderAcrossDayBoundaryWithoutDuplicates() = runBlocking {
        publish(
            *Array(75) { index ->
                val id = (index + 1).toLong()
                val instant = if (index < 40) 2_000_000_000L - id else 1_900_000_000L - id
                row("external_primary", "Pictures/Trips/", MediaKind.IMAGE, id, instant, id)
            },
            row("external_primary", "Pictures/Other/", MediaKind.IMAGE, 100, 9_000_000_000L, 100),
        )
        val dao = database.albumDao()
        val revision = requireNotNull(dao.presentationSnapshot()).presentationRevision
        val first = dao.contentStart(revision, "external_primary", "Pictures/Trips/", 60)
        val boundary = first.last()
        val second = dao.contentAfter(
            revision,
            "external_primary",
            "Pictures/Trips/",
            descendingTimelineComponent(boundary.timelineInstant),
            descendingTimelineComponent(boundary.dateAdded),
            boundary.kind,
            descendingTimelineComponent(boundary.mediaStoreId),
            60,
        )

        assertEquals(75, dao.contentCount(revision, "external_primary", "Pictures/Trips/"))
        assertEquals(60, first.size)
        assertEquals(15, second.size)
        assertEquals((1L..75L).toList(), (first + second).map { it.mediaStoreId })
        assertEquals(75, (first + second).map { it.mediaStoreId }.toSet().size)

        val snapshot = requireNotNull(dao.presentationSnapshot())
        val source = AlbumContentPagingSource(
            dao,
            AlbumId("external_primary", "Pictures/Trips/"),
            "UTC",
            snapshot,
            75,
        )
        val refresh = source.load(
            PagingSource.LoadParams.Refresh(null, 60, false),
        ).page()
        val append = source.load(
            PagingSource.LoadParams.Append(requireNotNull(refresh.nextKey), 60, false),
        ).page()
        val paged = refresh.data + append.data
        assertEquals((1L..75L).toList(), paged.map { it.media.key.mediaStoreId })
        assertEquals(75, paged.map { it.media.key }.toSet().size)
        assertEquals(listOf(0, 40), paged.mapIndexedNotNull { index, item ->
            index.takeIf { item.startsEpochDay }
        })
    }

    @Test
    fun catalogPagingRestorationUsesDisjointPagesForNonAlignedTargets() = runBlocking {
        publish(
            *Array(100) { ordinal ->
                row(
                    "external_primary",
                    "Pictures/Album${ordinal.toString().padStart(3, '0')}/",
                    MediaKind.IMAGE,
                    (ordinal + 1).toLong(),
                    10_000L - ordinal,
                    10_000L - ordinal,
                )
            },
        )
        val dao = database.albumDao()
        val snapshot = requireNotNull(dao.presentationSnapshot())

        listOf(65, 80, 99).forEach { target ->
            val source = AlbumCatalogPagingSource(dao, snapshot, 100)
            val refresh = source.load(
                PagingSource.LoadParams.Refresh(albumCatalogPageStart(target), 60, false),
            ).page()
            val pages = mutableListOf(refresh)
            var previous = refresh.prevKey
            while (previous != null) {
                val loaded = source.load(
                    PagingSource.LoadParams.Prepend(previous, 60, false),
                ).page()
                pages += loaded
                previous = loaded.prevKey
            }
            var next = refresh.nextKey
            while (next != null) {
                val loaded = source.load(
                    PagingSource.LoadParams.Append(next, 60, false),
                ).page()
                pages += loaded
                next = loaded.nextKey
            }
            val values = pages.flatMap { it.data }
            assertTrue(refresh.data.any { it.globalOrdinal == target })
            assertEquals((0 until 100).toList(), values.map { it.globalOrdinal }.sorted())
            assertEquals(100, values.map { it.summary.id }.toSet().size)
        }
    }

    @Test
    fun readerCatalogIdentitySetIncludesOffPageCollisionsAndRefreshesAtRevisionFence() = runBlocking {
        val firstRows = Array(60) { ordinal ->
            row(
                "external_primary",
                "Pictures/Album$ordinal/",
                MediaKind.IMAGE,
                ordinal + 1L,
                20_000L - ordinal,
                20_000L - ordinal,
            )
        }
        val visible = row("external_primary", "DCIM/Camera/", MediaKind.IMAGE, 100, 10, 10)
        val offPage = row("card-a", "Archive/Camera/", MediaKind.IMAGE, 101, 9, 9)
        publish(*firstRows, visible, offPage)
        val reader = RoomAlbumReader(database, database.albumDao(), Dispatchers.IO)

        val first = requireNotNull(reader.openCatalog().getOrNull())

        assertEquals(62, first.albumIds.size)
        assertTrue(first.albumIds.contains(AlbumId("card-a", "Archive/Camera/")))
        publish(visible, row("card-a", "Archive/Renamed/", MediaKind.IMAGE, 101, 11, 11))
        val refreshed = requireNotNull(reader.openCatalog().getOrNull())

        assertTrue(refreshed.presentationRevision > first.presentationRevision)
        assertEquals(
            setOf(
                AlbumId("external_primary", "DCIM/Camera/"),
                AlbumId("card-a", "Archive/Renamed/"),
            ),
            refreshed.albumIds.toSet(),
        )
    }

    @Test
    fun readerResolvesMissingMediaToDeterministicFollowingNeighbor() = runBlocking {
        publish(
            row("external_primary", "Pictures/Trips/", MediaKind.IMAGE, 1, 900, 90),
            row("external_primary", "Pictures/Trips/", MediaKind.IMAGE, 2, 800, 80),
            row("external_primary", "Pictures/Trips/", MediaKind.IMAGE, 3, 700, 70),
        )
        val missing = requireNotNull(
            com.mudlej.mjgallery.domain.media.MediaKey.create(
                "external_primary",
                MediaKind.IMAGE,
                999,
            ).getOrNull(),
        )
        val reader = RoomAlbumReader(database, database.albumDao(), Dispatchers.IO)
        val generation = reader.openAlbum(
            AlbumId("external_primary", "Pictures/Trips/"),
            "UTC",
            AlbumContentTarget.Media(TimelinePosition(850, 85, missing), 2),
        ).getOrNull()

        assertEquals(2L, requireNotNull(generation).resolvedTarget?.position?.key?.mediaStoreId)
        assertEquals(1, generation.resolvedTarget?.globalOrdinal)
    }

    @Test
    fun catalogPageRejectsAChangedPresentationRevision() = runBlocking {
        val epoch = publish(
            row("external_primary", "Pictures/Old/", MediaKind.IMAGE, 4, 400, 40),
        )
        val dao = database.albumDao()
        val snapshot = requireNotNull(dao.presentationSnapshot())
        val source = AlbumCatalogPagingSource(dao, snapshot, 1)
        val projection = database.libraryDao()
        val fence = requireNotNull(projection.checkpoint("external_primary"))
        assertTrue(
            projection.commitExact(
                epoch,
                MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                fence,
                row("external_primary", "Pictures/New/", MediaKind.IMAGE, 4, 400, 40)
                    .copy(runId = "", candidateAccessEpoch = epoch)
                    .let { staged ->
                        StagedMedia(
                            staged.volumeName,
                            staged.kind,
                            staged.mediaStoreId,
                            staged.relativePath,
                            staged.displayName,
                            staged.mimeType,
                            staged.width,
                            staged.height,
                            staged.durationMillis,
                            staged.timelineInstant,
                            staged.dateAdded,
                            staged.generationModified,
                            staged.size,
                        ).toMediaItem(epoch)
                    },
                MediaKind.IMAGE,
                4,
            ),
        )

        assertTrue(
            source.load(PagingSource.LoadParams.Refresh(0, 60, false)) is
                PagingSource.LoadResult.Invalid,
        )
    }

    @Test
    fun exactPathMoveInvalidatesOldAndNewAlbumMembershipWithoutChangingMediaKey() = runBlocking {
        val epoch = publish(
            row("external_primary", "Pictures/Old/", MediaKind.IMAGE, 4, 400, 40),
        )
        val projection = database.libraryDao()
        val access = requireNotNull(projection.accessState())
        val beforeRevision = access.presentationRevision
        val fence = requireNotNull(projection.checkpoint("external_primary"))

        assertTrue(
            projection.commitExact(
                expectedEpoch = epoch,
                expectedScope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                expectedFence = fence,
                item = StagedMedia(
                    volumeName = "external_primary",
                    kind = MediaKind.IMAGE,
                    mediaStoreId = 4,
                    relativePath = "Pictures/New/",
                    displayName = "4",
                    mimeType = "image/jpeg",
                    width = 1,
                    height = 1,
                    durationMillis = 0,
                    timelineInstant = 400,
                    dateAdded = 40,
                    generationModified = 2,
                    size = 1,
                ).toMediaItem(epoch),
                keyKind = MediaKind.IMAGE,
                keyId = 4,
            ),
        )
        val revision = requireNotNull(projection.accessState()).presentationRevision
        val albums = database.albumDao().catalogPage(revision, 10, 0)

        assertTrue(revision > beforeRevision)
        assertEquals(listOf("Pictures/New/"), albums.map { it.relativePath })
        assertEquals(4L, albums.single().coverMediaStoreId)
    }

    private suspend fun publish(vararg rows: ReconcileStagingEntity): Long {
        val projection = database.libraryDao()
        val epoch = projection.beginScopeReplacement(
            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
        )
        val run = "album-fixture"
        projection.insertStaging(rows.map { it.copy(runId = run, candidateAccessEpoch = epoch) })
        val volumes = rows.map { it.volumeName }.distinct().map { volume ->
            VolumeCheckpointEntity(volume, "v1", 1, true, ReconcileState.READY, epoch)
        }
        assertTrue(projection.publishSnapshot(run, epoch, volumes))
        assertTrue(requireNotNull(projection.accessState()).albumMetadataReady)
        return epoch
    }

    @Test
    fun groupedCatalogKeepsCoverTieBreaksAndExactLongOrdering() = runBlocking {
        publish(
            row("external_primary", "DCIM/Camera/", MediaKind.IMAGE, 1, 0, 0),
            row("external_primary", "Pictures/Trips/", MediaKind.IMAGE, 2, Long.MAX_VALUE, 1),
            row("external_primary", "Pictures/Trips/", MediaKind.IMAGE, 3, Long.MAX_VALUE, 2),
            row("external_primary", "Pictures/Trips/", MediaKind.IMAGE, 4, Long.MAX_VALUE, 2),
            row("external_primary", "Pictures/Trips/", MediaKind.VIDEO, 5, Long.MAX_VALUE, 2),
            row("external_primary", "Pictures/Older/", MediaKind.IMAGE, 6, Long.MAX_VALUE - 1, 2),
        )
        val dao = database.albumDao()
        val revision = requireNotNull(dao.presentationSnapshot()).presentationRevision
        val page = dao.catalogPage(revision, 60, 0)
        assertEquals(listOf(1L, 4L, 6L), page.map { it.coverMediaStoreId })
        assertEquals(4, page[1].itemCount)
        assertEquals(Long.MAX_VALUE, page[1].newestTimelineInstant)
        assertEquals(3, dao.catalogCount(revision))
        page.forEachIndexed { index, album ->
            assertEquals(album, dao.catalogExact(revision, album.volumeName, album.relativePath))
            assertEquals(index, dao.catalogOrdinal(revision, album.pinRank, album.newestTimelineInstant,
                album.volumeName, album.relativePath))
        }
    }

    @Test
    fun emptyCatalogOpensWithoutInventingAnInitialPage() = runBlocking {
        publish()
        val opened = RoomAlbumReader(database, database.albumDao(), Dispatchers.IO).openCatalog().getOrNull()
        assertEquals(0, opened?.itemCount)
        assertTrue(requireNotNull(opened).initialItems.isEmpty())
        assertEquals(null, opened.resolvedTarget)
    }

    private fun row(
        volume: String,
        path: String?,
        kind: MediaKind,
        id: Long,
        instant: Long,
        added: Long,
    ) = ReconcileStagingEntity(
        runId = "",
        volumeName = volume,
        kind = kind,
        mediaStoreId = id,
        relativePath = path,
        displayName = "$id",
        mimeType = if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4",
        width = 1,
        height = 1,
        durationMillis = 0,
        timelineInstant = instant,
        dateAdded = added,
        generationModified = 1,
        size = 1,
        candidateAccessEpoch = 0,
    )

    @Suppress("UNCHECKED_CAST")
    private fun <Key : Any, Value : Any> PagingSource.LoadResult<Key, Value>.page() =
        this as PagingSource.LoadResult.Page<Key, Value>
}
