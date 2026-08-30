package com.mudlej.mjgallery.library.db

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryDaoTest {
    private lateinit var database: LibraryDatabase
    private lateinit var dao: LibraryDao

    @Before
    fun createDatabase() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LibraryDatabase::class.java,
        ).build()
        dao = database.libraryDao()
    }

    @After fun closeDatabase() = database.close()

    @Test
    fun readyEpochMountedAndGrantGateRowsAndOrderEveryTuple() = runTest {
        val epoch = dao.beginScopeReplacement(FULL)
        val run = "ordered"
        dao.insertStaging(
            listOf(
                staged(run, epoch, "b", MediaKind.IMAGE, Long.MAX_VALUE, 10, 8),
                staged(run, epoch, "z", MediaKind.VIDEO, 1, 11, 7),
                staged(run, epoch, "z", MediaKind.VIDEO, 2, 10, 9),
                staged(run, epoch, "a", MediaKind.VIDEO, 3, 10, 8),
                staged(run, epoch, "a", MediaKind.IMAGE, 4, 10, 8),
                staged(run, epoch, "a", MediaKind.IMAGE, Long.MAX_VALUE, 10, 8),
            ),
        )
        assertTrue(dao.publishSnapshot(run, epoch, listOf(volume("a", epoch), volume("b", epoch), volume("z", epoch))))
        assertEquals(
            listOf(1L, 2L, Long.MAX_VALUE, 4L, 3L, Long.MAX_VALUE),
            loadAll().map(MediaTileRow::mediaStoreId),
        )

        val imageOnlyEpoch = dao.beginScopeReplacement(
            MediaAccessScope(MediaGrant.FULL, MediaGrant.DENIED),
        )
        dao.insertStaging(
            listOf(
                staged("image-only", imageOnlyEpoch, "a", MediaKind.IMAGE, 20, 20, 20),
                staged("image-only", imageOnlyEpoch, "a", MediaKind.VIDEO, 21, 21, 21),
            ),
        )
        dao.publishSnapshot("image-only", imageOnlyEpoch, listOf(volume("a", imageOnlyEpoch)))
        assertEquals(listOf(MediaKind.IMAGE), loadAll().map(MediaTileRow::kind))

        val unmountedEpoch = dao.beginScopeReplacement(FULL)
        dao.insertStaging(
            listOf(staged("unmounted", unmountedEpoch, "a", MediaKind.IMAGE, 22, 22, 22)),
        )
        dao.publishSnapshot(
            "unmounted",
            unmountedEpoch,
            listOf(volume("a", unmountedEpoch, mounted = false)),
        )
        assertTrue(loadAll().isEmpty())

        dao.beginScopeReplacement(FULL)
        assertTrue(loadAll().isEmpty())
    }

    @Test
    fun publishedProjectionSurvivesRefreshAndMountGateHidesOnlyEjectedVolumes() = runTest {
        val epoch = dao.beginScopeReplacement(FULL)
        dao.insertStaging(
            listOf(
                staged("cached", epoch, "external_primary", MediaKind.IMAGE, 1, 2, 2),
                staged("cached", epoch, "card", MediaKind.IMAGE, 2, 1, 1),
            ),
        )
        assertTrue(
            dao.publishSnapshot(
                "cached",
                epoch,
                listOf(volume("external_primary", epoch), volume("card", epoch)),
            ),
        )

        val published = requireNotNull(dao.readPublishedProjection())
        assertEquals(FULL, published.scope)
        assertEquals(epoch, published.accessEpoch)
        assertEquals(2, published.itemCount)

        dao.gateMountedVolumes(setOf("external_primary"))
        assertEquals(listOf(1L), loadAll().map(MediaTileRow::mediaStoreId))
        val gatedCard = dao.checkpoints(epoch).single { it.volumeName == "card" }
        assertFalse(gatedCard.mounted)
        assertEquals(ReconcileState.UNAVAILABLE, gatedCard.reconcileState)
    }

    @Test
    fun pendingAndTrashedCandidatesNeverEnterPublishedProjection() = runTest {
        val epoch = dao.beginScopeReplacement(FULL)
        dao.insertStaging(
            listOf(
                staged("active-only", epoch, "external_primary", MediaKind.IMAGE, 1, 3, 3),
                staged("active-only", epoch, "external_primary", MediaKind.IMAGE, 2, 2, 2)
                    .copy(isPending = true),
                staged("active-only", epoch, "external_primary", MediaKind.IMAGE, 3, 1, 1)
                    .copy(isTrashed = true),
            ),
        )
        assertTrue(
            dao.publishSnapshot(
                "active-only",
                epoch,
                listOf(volume("external_primary", epoch)),
            ),
        )

        assertEquals(listOf(1L), loadAll().map(MediaTileRow::mediaStoreId))
    }

    @Test
    fun fullTimelineDayIndexGroupsEveryPublishedRowBeforePaging() = runTest {
        val firstDay = 1_700_049_600_000L
        val secondDay = firstDay - 86_400_000L
        val epoch = dao.beginScopeReplacement(FULL)
        val run = "timeline-days"
        dao.insertStaging(
            listOf(
                staged(run, epoch, "external_primary", MediaKind.IMAGE, 1, firstDay, 5),
                staged(run, epoch, "external_primary", MediaKind.IMAGE, 2, firstDay, 4),
                staged(run, epoch, "external_primary", MediaKind.IMAGE, 3, firstDay, 3),
                staged(run, epoch, "external_primary", MediaKind.IMAGE, 4, secondDay, 2),
                staged(run, epoch, "external_primary", MediaKind.IMAGE, 5, secondDay, 1),
            ),
        )
        assertTrue(
            dao.publishSnapshot(
                run,
                epoch,
                listOf(volume("external_primary", epoch)),
            ),
        )

        assertEquals(
            listOf(
                TimelineDayRow(timelineInstant = firstDay, itemCount = 3),
                TimelineDayRow(timelineInstant = secondDay, itemCount = 2),
            ),
            dao.timelineDayRows(),
        )
    }

    @Test
    fun deniedUnpublishedAndZeroRowReadyNeverExposePriorMembership() = runTest {
        val oldEpoch = dao.beginScopeReplacement(FULL)
        dao.insertStaging(listOf(staged("old", oldEpoch, "external_primary", MediaKind.IMAGE, 9, 9, 9)))
        dao.publishSnapshot("old", oldEpoch, listOf(volume("external_primary", oldEpoch)))
        assertEquals(1, loadAll().size)

        val deniedEpoch = dao.beginScopeReplacement(DENIED)
        dao.insertStaging(listOf(staged("never", deniedEpoch, "external_primary", MediaKind.IMAGE, 10, 10, 10)))
        assertTrue(loadAll().isEmpty())
        assertTrue(dao.commitDenied(deniedEpoch))
        assertTrue(loadAll().isEmpty())
        assertEquals(1, dao.stagingCountForTest("never"))

        val emptyEpoch = dao.beginScopeReplacement(FULL)
        assertTrue(dao.publishSnapshot("empty", emptyEpoch, listOf(volume("external_primary", emptyEpoch))))
        assertEquals(0, dao.timelineCount())
    }

    @Test
    fun pagingTargetsSixtyAndPublishAtomicallyInvalidatesPriorSource() = runTest {
        val sourceBeforePublish = dao.timelinePagingSource()
        val invalidated = AtomicBoolean(false)
        sourceBeforePublish.registerInvalidatedCallback { invalidated.set(true) }
        sourceBeforePublish.load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 60, placeholdersEnabled = false),
        )
        listOf(60, 61, 121).forEachIndexed { runIndex, count ->
            val epoch = dao.beginScopeReplacement(FULL)
            val run = "page-$count"
            dao.insertStaging(
                (1L..count.toLong()).map { id ->
                    staged(run, epoch, "external_primary", MediaKind.IMAGE, id, id, id)
                },
            )
            dao.publishSnapshot(run, epoch, listOf(volume("external_primary", epoch)))
            if (runIndex == 0) assertTrue(invalidated.get())

            val first = dao.timelinePagingSource().load(
                PagingSource.LoadParams.Refresh(key = null, loadSize = 60, placeholdersEnabled = true),
            ) as PagingSource.LoadResult.Page<Int, MediaTileRow>
            assertEquals(minOf(60, count), first.data.size)
            assertFalse(first.itemsBefore > 0)
            assertEquals(count.toLong(), first.data.first().mediaStoreId)
            assertEquals(count - first.data.size, first.itemsAfter)
            assertEquals(count > 60, first.nextKey != null)
        }
    }

    @Test
    fun activeTimelineQueryUsesTimelineIndex() = runTest {
        val cursor = database.query(
            "EXPLAIN QUERY PLAN SELECT * FROM media_item WHERE accessEpoch = ? ORDER BY timelineInstant DESC, dateAdded DESC, volumeName ASC, kind ASC, mediaStoreId DESC",
            arrayOf(1L),
        )
        val details = buildList {
            cursor.use {
                val column = it.getColumnIndexOrThrow("detail")
                while (it.moveToNext()) add(it.getString(column))
            }
        }
        assertTrue(details.any { it.contains("index_media_item_active_timeline") })
    }

    private suspend fun loadAll(): List<MediaTileRow> {
        val result = dao.timelinePagingSource().load(
            PagingSource.LoadParams.Refresh(key = null, loadSize = 200, placeholdersEnabled = false),
        )
        return (result as PagingSource.LoadResult.Page<Int, MediaTileRow>).data
    }

    private fun staged(
        run: String,
        epoch: Long,
        volume: String,
        kind: MediaKind,
        id: Long,
        instant: Long,
        added: Long,
    ) = ReconcileStagingEntity(
        runId = run,
        volumeName = volume,
        kind = kind,
        mediaStoreId = id,
        displayName = "$id",
        mimeType = if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4",
        width = 1,
        height = 1,
        durationMillis = 0,
        timelineInstant = instant,
        dateAdded = added,
        generationModified = 1,
        size = 1,
        candidateAccessEpoch = epoch,
    )

    private fun volume(name: String, epoch: Long, mounted: Boolean = true) =
        VolumeCheckpointEntity(
            volumeName = name,
            opaqueVersion = "v1",
            durableGeneration = 1,
            mounted = mounted,
            reconcileState = if (mounted) ReconcileState.READY else ReconcileState.UNAVAILABLE,
            committedAccessEpoch = epoch,
        )

    private companion object {
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val DENIED = MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED)
    }
}
