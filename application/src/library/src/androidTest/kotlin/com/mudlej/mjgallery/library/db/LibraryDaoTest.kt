package com.mudlej.mjgallery.library.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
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
    private lateinit var dao: LibraryProjectionDao
    private lateinit var timeline: TimelineDao

    @Before
    fun createDatabase() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext<Context>(),
            LibraryDatabase::class.java,
        ).build()
        dao = database.libraryDao()
        timeline = database.timelineDao()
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
            loadAll().map(TimelinePageRow::mediaStoreId),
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
        assertEquals(listOf(MediaKind.IMAGE), loadAll().map(TimelinePageRow::kind))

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
        assertEquals(listOf(1L), loadAll().map(TimelinePageRow::mediaStoreId))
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

        assertEquals(listOf(1L), loadAll().map(TimelinePageRow::mediaStoreId))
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

        val countCursor = database.query(
            """
            EXPLAIN QUERY PLAN
            SELECT COUNT(*) FROM media_item AS m
            JOIN access_state AS a
              ON a.singletonId = 1 AND a.phase = 'READY' AND a.accessEpoch = m.accessEpoch
            JOIN volume_checkpoint AS v
              ON v.volumeName = m.volumeName AND v.mounted = 1
             AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
            WHERE (m.kind = 'IMAGE' AND a.imageGrant != 'DENIED')
               OR (m.kind = 'VIDEO' AND a.videoGrant != 'DENIED')
            """.trimIndent(),
            emptyArray(),
        )
        val countDetails = buildList {
            countCursor.use {
                val column = it.getColumnIndexOrThrow("detail")
                while (it.moveToNext()) add(it.getString(column))
            }
        }
        assertTrue(countDetails.any { it.contains("index_media_item_active_timeline") })
    }

    @Test
    fun initialPublicationOwnsOneCoherentPresentationRevisionAndCount() = runTest {
        assertEquals(null, timeline.presentationSnapshot())
        val firstEpoch = dao.beginScopeReplacement(FULL)
        assertPresentation(firstEpoch, 0, 0, AccessPhase.EVALUATING, FULL)
        val epoch = dao.beginScopeReplacement(FULL)
        assertEquals(firstEpoch + 1, epoch)
        assertPresentation(epoch, 0, 0, AccessPhase.EVALUATING, FULL)
        dao.insertStaging(
            listOf(
                staged("initial", epoch, "external_primary", MediaKind.IMAGE, 1, 2, 2),
                staged("initial", epoch, "external_primary", MediaKind.VIDEO, 2, 1, 1),
            ),
        )

        assertTrue(dao.publishSnapshot("initial", epoch, listOf(volume("external_primary", epoch))))

        assertPresentation(epoch, 1, 2, AccessPhase.READY, FULL)
        val published = requireNotNull(dao.readPublishedProjection())
        assertEquals(1L, published.presentationRevision)
        assertEquals(2, published.itemCount)
        assertFalse(dao.publishSnapshot("stale", epoch, listOf(volume("external_primary", epoch))))
        assertPresentation(epoch, 1, 2, AccessPhase.READY, FULL)
    }

    @Test
    fun exactInsertUpdateRemovalAndNoOpsAdvanceExactlyOnce() = runTest {
        val epoch = publish("exact", listOf(staged("exact", 1, "external_primary", MediaKind.IMAGE, 1, 1, 1)))
        val fence = volume("external_primary", epoch)
        val inserted = media(epoch, "external_primary", MediaKind.IMAGE, 2, 2, 2)

        assertTrue(dao.commitExact(epoch, FULL, fence, inserted, MediaKind.IMAGE, 2))
        assertPresentation(epoch, 2, 2, AccessPhase.READY, FULL)

        assertTrue(dao.commitExact(epoch, FULL, fence, inserted, MediaKind.IMAGE, 2))
        assertPresentation(epoch, 2, 2, AccessPhase.READY, FULL)

        val updated = inserted.copy(
            displayName = "updated",
            timelineInstant = 3,
            timelineSortInstant = descendingTimelineComponent(3),
        )
        assertTrue(dao.commitExact(epoch, FULL, fence, updated, MediaKind.IMAGE, 2))
        assertPresentation(epoch, 3, 2, AccessPhase.READY, FULL)
        assertEquals("updated", dao.mediaRowsForTest().first { it.mediaStoreId == 2L }.displayName)

        assertTrue(dao.commitExact(epoch, FULL, fence, null, MediaKind.IMAGE, 2))
        assertPresentation(epoch, 4, 1, AccessPhase.READY, FULL)

        assertTrue(dao.commitExact(epoch, FULL, fence, null, MediaKind.IMAGE, 2))
        assertPresentation(epoch, 4, 1, AccessPhase.READY, FULL)

        assertFalse(
            dao.commitExact(
                epoch,
                FULL,
                fence.copy(durableGeneration = 0),
                media(epoch, "external_primary", MediaKind.IMAGE, 3, 3, 3),
                MediaKind.IMAGE,
                3,
            ),
        )
        assertPresentation(epoch, 4, 1, AccessPhase.READY, FULL)
    }

    @Test
    fun canonicalDeltaAdvancesForOneCombinedChangeButNotCheckpointOnlyOrStaleCommits() = runTest {
        val epoch = publish(
            "canonical-initial",
            listOf(
                staged("canonical-initial", 1, "external_primary", MediaKind.IMAGE, 1, 2, 2),
                staged("canonical-initial", 1, "external_primary", MediaKind.IMAGE, 2, 1, 1),
            ),
        )
        dao.insertStaging(
            listOf(
                staged("canonical-change", epoch, "external_primary", MediaKind.IMAGE, 1, 3, 3)
                    .copy(displayName = "updated", generationModified = 2),
                staged("canonical-change", epoch, "external_primary", MediaKind.IMAGE, 3, 4, 4)
                    .copy(generationModified = 2),
            ),
        )
        assertTrue(
            dao.commitCanonicalDelta(
                runId = "canonical-change",
                expectedEpoch = epoch,
                expectedScope = FULL,
                volumeFence = volume("external_primary", epoch).copy(durableGeneration = 2),
                activeIds = mapOf(MediaKind.IMAGE to setOf(1, 3)),
            ),
        )
        assertPresentation(epoch, 2, 2, AccessPhase.READY, FULL)
        assertEquals(setOf(1L, 3L), dao.mediaRowsForTest().map { it.mediaStoreId }.toSet())

        assertTrue(
            dao.commitCanonicalDelta(
                runId = "canonical-noop",
                expectedEpoch = epoch,
                expectedScope = FULL,
                volumeFence = volume("external_primary", epoch).copy(durableGeneration = 3),
                activeIds = mapOf(MediaKind.IMAGE to setOf(1, 3)),
            ),
        )
        assertPresentation(epoch, 2, 2, AccessPhase.READY, FULL)
        assertEquals(3L, dao.checkpoint("external_primary")?.durableGeneration)

        assertFalse(
            dao.commitCanonicalDelta(
                runId = "canonical-stale",
                expectedEpoch = epoch,
                expectedScope = FULL,
                volumeFence = volume("external_primary", epoch).copy(durableGeneration = 2),
                activeIds = mapOf(MediaKind.IMAGE to setOf(1, 3)),
            ),
        )
        assertPresentation(epoch, 2, 2, AccessPhase.READY, FULL)
    }

    @Test
    fun backgroundAndVolumeReplacementSeparateProviderFencesFromPresentationChanges() = runTest {
        val epoch = publish(
            "replacement-initial",
            listOf(staged("replacement-initial", 1, "external_primary", MediaKind.IMAGE, 1, 1, 1)),
        )
        val existing = dao.mediaRowsForTest().single()
        dao.insertStaging(listOf(existing.toStaging("background-noop")))
        assertTrue(
            dao.publishBackgroundSnapshot(
                "background-noop",
                epoch,
                FULL,
                listOf(volume("external_primary", epoch).copy(durableGeneration = 2)),
            ),
        )
        assertPresentation(epoch, 1, 1, AccessPhase.READY, FULL)

        dao.insertStaging(
            listOf(existing.copy(displayName = "background-updated", generationModified = 3).toStaging("background-change")),
        )
        assertTrue(
            dao.publishBackgroundSnapshot(
                "background-change",
                epoch,
                FULL,
                listOf(volume("external_primary", epoch).copy(durableGeneration = 3)),
            ),
        )
        assertPresentation(epoch, 2, 1, AccessPhase.READY, FULL)

        val backgroundUpdated = dao.mediaRowsForTest().single()
        dao.insertStaging(listOf(backgroundUpdated.toStaging("volume-noop")))
        assertTrue(
            dao.commitVolumeReplacement(
                "volume-noop",
                epoch,
                FULL,
                volume("external_primary", epoch).copy(opaqueVersion = "v2", durableGeneration = 3),
            ),
        )
        assertPresentation(epoch, 2, 1, AccessPhase.READY, FULL)

        dao.insertStaging(
            listOf(staged("volume-change", epoch, "external_primary", MediaKind.IMAGE, 4, 4, 4)),
        )
        assertTrue(
            dao.commitVolumeReplacement(
                "volume-change",
                epoch,
                FULL,
                volume("external_primary", epoch).copy(opaqueVersion = "v3", durableGeneration = 1),
            ),
        )
        assertPresentation(epoch, 3, 1, AccessPhase.READY, FULL)
        assertEquals(listOf(4L), dao.mediaRowsForTest().map(MediaItemEntity::mediaStoreId))
    }

    @Test
    fun deniedScopeMountGatingAndRemountPublishTruthfulAtomicSnapshots() = runTest {
        val epoch = dao.beginScopeReplacement(FULL)
        dao.insertStaging(
            listOf(
                staged("mounts", epoch, "external_primary", MediaKind.IMAGE, 1, 2, 2),
                staged("mounts", epoch, "card", MediaKind.IMAGE, 2, 1, 1),
            ),
        )
        assertTrue(
            dao.publishSnapshot(
                "mounts",
                epoch,
                listOf(
                    volume("external_primary", epoch),
                    volume("card", epoch),
                    volume("empty_card", epoch),
                ),
            ),
        )
        assertPresentation(epoch, 1, 2, AccessPhase.READY, FULL)

        dao.gateMountedVolumes(setOf("external_primary", "card"))
        assertPresentation(epoch, 2, 2, AccessPhase.READY, FULL)
        dao.gateMountedVolumes(setOf("external_primary"))
        assertPresentation(epoch, 3, 1, AccessPhase.READY, FULL)
        dao.gateMountedVolumes(setOf("external_primary"))
        assertPresentation(epoch, 3, 1, AccessPhase.READY, FULL)

        val card = dao.mediaRowsForTest().single { it.volumeName == "card" }
        dao.insertStaging(listOf(card.toStaging("remount")))
        assertTrue(
            dao.commitVolumeReplacement(
                "remount",
                epoch,
                FULL,
                volume("card", epoch).copy(durableGeneration = 2),
            ),
        )
        assertPresentation(epoch, 4, 2, AccessPhase.READY, FULL)

        val deniedEpoch = dao.beginScopeReplacement(DENIED)
        assertPresentation(deniedEpoch, 5, 0, AccessPhase.EVALUATING, DENIED)
        assertTrue(dao.commitDenied(deniedEpoch))
        assertPresentation(deniedEpoch, 6, 0, AccessPhase.READY, DENIED)
        assertFalse(dao.commitDenied(deniedEpoch))
        assertPresentation(deniedEpoch, 6, 0, AccessPhase.READY, DENIED)

        val unavailableEpoch = dao.beginScopeReplacement(FULL)
        assertPresentation(unavailableEpoch, 7, 0, AccessPhase.EVALUATING, FULL)
        assertEquals(1, dao.markUnavailable(unavailableEpoch, "diagnostic"))
        val unavailable = requireNotNull(timeline.presentationSnapshot())
        assertEquals(AccessPhase.UNAVAILABLE, unavailable.phase)
        assertEquals("diagnostic", unavailable.diagnosticId)
        assertEquals(8L, unavailable.presentationRevision)
        assertEquals(0, unavailable.itemCount)
        assertEquals(0, dao.markUnavailable(unavailableEpoch, "other"))
        assertEquals(8L, timeline.presentationSnapshot()?.presentationRevision)
    }

    @Test
    fun staleCanonicalDeltaPreservesNewerTrashRestorePublicationAndRemoval() = runTest {
        val epoch = dao.beginScopeReplacement(FULL)
        val volumeName = "external_primary"
        val kind = MediaKind.IMAGE
        val fence = volume(volumeName, epoch)
        val original = (1L..3L).map { staged("initial", epoch, volumeName, kind, it, it, it) }
        dao.insertStaging(original.map { if (it.mediaStoreId == 2L) it.copy(isTrashed = true) else it })
        assertTrue(dao.publishSnapshot("initial", epoch, listOf(fence)))
        dao.insertStaging(original.map {
            it.copy(runId = "stale", isTrashed = it.mediaStoreId == 2L, generationModified = 2)
        } + staged("stale", epoch, volumeName, kind, 4, 4, 4).copy(isPending = true, generationModified = 2))
        val newerFence = fence.copy(durableGeneration = 3)
        val trashed = TrashItemEntity(volumeName, kind, 1, null, "1", "image/jpeg", 1, 1, 0,
            1, 1, 3, 1, epoch, null, null, 123)
        assertTrue(dao.commitExact(epoch, FULL, newerFence, null, kind, 1, trashed))
        assertTrue(dao.commitExact(epoch, FULL, newerFence,
            media(epoch, volumeName, kind, 2, 2, 2).copy(generationModified = 3), kind, 2))
        assertTrue(dao.commitExact(epoch, FULL, newerFence, null, kind, 3))
        for (id in 4L..5L) assertTrue(dao.commitExact(epoch, FULL, newerFence,
            media(epoch, volumeName, kind, id, id, id).copy(generationModified = 3), kind, id))
        val presentation = timeline.presentationSnapshot()
        val trashRevision = database.trashDao().revision()

        assertTrue(dao.commitCanonicalDelta("stale", epoch, FULL, volumeFence = fence.copy(durableGeneration = 2),
            activeIds = mapOf(kind to setOf(1L, 3L))))

        assertEquals(setOf(2L, 4L, 5L), dao.mediaRowsForTest().map { it.mediaStoreId }.toSet())
        assertEquals(trashed, dao.trashItem(volumeName, kind, 1))
        assertEquals(null, dao.trashItem(volumeName, kind, 2))
        assertEquals(presentation, timeline.presentationSnapshot())
        assertEquals(trashRevision, database.trashDao().revision())
        assertEquals(2L, dao.checkpoint(volumeName)?.durableGeneration)
        assertEquals(0, dao.stagingCountForTest("stale"))
    }

    private suspend fun loadAll(): List<TimelinePageRow> {
        val presentation = timeline.presentationSnapshot()
            ?.takeIf { it.phase == AccessPhase.READY }
            ?: return emptyList()
        return timeline.newestRows(presentation.presentationRevision, 200)
    }

    private suspend fun publish(run: String, staged: List<ReconcileStagingEntity>): Long {
        val epoch = dao.beginScopeReplacement(FULL)
        dao.insertStaging(staged.map { it.copy(candidateAccessEpoch = epoch) })
        assertTrue(dao.publishSnapshot(run, epoch, listOf(volume("external_primary", epoch))))
        assertPresentation(epoch, 1, staged.size, AccessPhase.READY, FULL)
        return epoch
    }

    private suspend fun assertPresentation(
        accessEpoch: Long,
        revision: Long,
        itemCount: Int,
        phase: AccessPhase,
        scope: MediaAccessScope,
    ) {
        val snapshot = requireNotNull(timeline.presentationSnapshot())
        assertEquals(accessEpoch, snapshot.accessEpoch)
        assertEquals(revision, snapshot.presentationRevision)
        assertEquals(itemCount, snapshot.itemCount)
        assertEquals(itemCount, dao.timelineCount())
        assertEquals(phase, snapshot.phase)
        assertEquals(scope, snapshot.scope)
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

    private fun media(
        epoch: Long,
        volume: String,
        kind: MediaKind,
        id: Long,
        instant: Long,
        added: Long,
    ) = MediaItemEntity(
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
        accessEpoch = epoch,
    )

    private fun MediaItemEntity.toStaging(run: String) = ReconcileStagingEntity(
        runId = run,
        volumeName = volumeName,
        kind = kind,
        mediaStoreId = mediaStoreId,
        displayName = displayName,
        mimeType = mimeType,
        width = width,
        height = height,
        durationMillis = durationMillis,
        timelineInstant = timelineInstant,
        dateAdded = dateAdded,
        generationModified = generationModified,
        size = size,
        candidateAccessEpoch = accessEpoch,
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
