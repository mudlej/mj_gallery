package com.mudlej.mjgallery.library

import androidx.paging.PagingSource
import androidx.room.withTransaction
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.TimelineSeekStatus
import com.mudlej.mjgallery.library.db.TIMELINE_SEEK_STRIDE
import java.time.LocalDate
import java.time.ZoneOffset
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineReaderMetadataAndFencingTest {
    private lateinit var fixture: TimelineReaderRoomFixture
    private val database get() = fixture.database
    private val publication get() = fixture.publication
    private val dao get() = fixture.timeline

    @Before fun createDatabase() { fixture = TimelineReaderRoomFixture() }
    @After fun closeDatabase() = fixture.close()

    @Test
    fun navigationMetadataDoesNotPrepareSeekAnchorsForDeepOpens() = runTest {
        publish((1L..600L).map { id -> staged("external_primary", MediaKind.IMAGE, id, id, id) })
        val reader = RoomTimelineReader(database, dao)
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")

        val index = requireNotNull(reader.prepareNavigation(query).getOrNull())

        assertEquals(600, index.itemCount)
        assertEquals(TimelineSeekStatus.DIRTY, dao.seekState()?.status)
        assertEquals(0, fixture.anchorCount())
        assertEquals(0L, reader.counters().dirtySeekRebuilds)
        assertNotNull(reader.open(query, TimelineTarget.Fraction(0.5)).getOrNull())
        assertEquals(TimelineSeekStatus.READY, dao.seekState()?.status)
        assertEquals(2, fixture.anchorCount())
        assertEquals(1L, reader.counters().dirtySeekRebuilds)
    }

    @Test
    fun ordinalOpenOwnsSeekPreparationWithoutNavigationMetadata() = runTest {
        publish((1L..600L).map { id -> staged("external_primary", MediaKind.IMAGE, id, id, id) })
        val snapshot = requireNotNull(dao.presentationSnapshot())
        val reader = RoomTimelineReader(database, dao)
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")

        val generation = requireNotNull(
            reader.open(
                query,
                TimelineTarget.Ordinal(
                    300,
                    TimelineReaderSnapshot(query, snapshot.presentationRevision, snapshot.itemCount),
                ),
            ).getOrNull(),
        )

        assertEquals(300, generation.resolvedTarget?.globalOrdinal)
        assertEquals(0L, reader.counters().navigationBuilds)
        assertEquals(1L, reader.counters().dirtySeekRebuilds)
        assertEquals(TimelineSeekStatus.READY, dao.seekState()?.status)
    }

    @Test
    fun mediaRestoreResolvesExactOrdinalWithoutMetadataOrSeekRebuild() = runTest {
        publish((1L..600L).map { id -> staged("external_primary", MediaKind.IMAGE, id, id, id) })
        val reader = RoomTimelineReader(database, dao)
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val position = fixture.position("external_primary", MediaKind.IMAGE, 300, 300, 300)

        val generation = requireNotNull(
            reader.open(query, TimelineTarget.Media(position.key, position)).getOrNull(),
        )

        assertEquals(300, generation.resolvedTarget?.globalOrdinal)
        assertEquals(300L, generation.resolvedTarget?.position?.key?.mediaStoreId)
        assertEquals(
            299,
            requireNotNull(
                reader.open(
                    query.copy(direction = TimelineDirection.OLDEST_FIRST),
                    TimelineTarget.Media(position.key, position),
                ).getOrNull(),
            ).resolvedTarget?.globalOrdinal,
        )
        assertEquals(0L, reader.counters().navigationBuilds)
        assertEquals(0L, reader.counters().dirtySeekRebuilds)
        assertEquals(TimelineSeekStatus.DIRTY, dao.seekState()?.status)
        assertEquals(0, fixture.anchorCount())
    }

    @Test
    fun metadataRejectsFinalFenceChanges() = runTest {
        val epoch = publish(listOf(staged("external_primary", MediaKind.IMAGE, 1, 1, 1)))
        val racingReader = RoomTimelineReader(
            database,
            dao,
            TimelineSeekRebuildObserver {},
            TimelineGenerationReadObserver { boundary ->
                if (boundary == TimelineGenerationReadBoundary.AFTER_NAVIGATION_BATCH) {
                    assertTrue(
                        publication.commitExact(
                            expectedEpoch = epoch,
                            expectedScope = FULL_ACCESS,
                            expectedFence = fixture.volume("external_primary", epoch),
                            item = fixture.media(epoch, 2, 2, 2),
                            keyKind = MediaKind.IMAGE,
                            keyId = 2,
                        ),
                    )
                }
            },
        )
        assertEquals(
            TimelineReaderFailure.STALE_GENERATION,
            racingReader.prepareNavigation(
                TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
            ).leftOrNull(),
        )
    }

    @Test
    fun ordinalFromAnOlderOrDifferentQuerySnapshotIsRejectedBeforeSeek() = runTest {
        val epoch = publish(
            (1L..3L).map { id -> staged("external_primary", MediaKind.IMAGE, id, id, id) },
        )
        val reader = RoomTimelineReader(database, dao)
        val newest = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val initial = requireNotNull(reader.open(newest).getOrNull())
        val oldOrdinal = TimelineTarget.Ordinal(1, initial.snapshot)
        val wrongQueryOrdinal = TimelineTarget.Ordinal(
            1,
            initial.snapshot.copy(query = TimelineQuery(TimelineDirection.OLDEST_FIRST, "UTC")),
        )

        assertEquals(
            TimelineReaderFailure.STALE_GENERATION,
            reader.open(newest, wrongQueryOrdinal).leftOrNull(),
        )
        assertTrue(
            publication.commitExact(
                epoch,
                FULL_ACCESS,
                fixture.volume("external_primary", epoch),
                fixture.media(epoch, 4, 4, 4),
                MediaKind.IMAGE,
                4,
            ),
        )
        assertEquals(
            TimelineReaderFailure.STALE_GENERATION,
            reader.open(newest, oldOrdinal).leftOrNull(),
        )
        assertEquals(0L, reader.counters().dirtySeekRebuilds)
        assertEquals(0, fixture.anchorCount())
    }

    @Test
    fun cancelledMetadataBuildDoesNotPublishCacheOrSeekAnchors() = runTest {
        publish((1L..600L).map { id -> staged("external_primary", MediaKind.IMAGE, id, id, id) })
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        var cancelNextBatch = true
        val reader = RoomTimelineReader(
            database,
            dao,
            TimelineSeekRebuildObserver {},
            TimelineGenerationReadObserver { boundary ->
                if (boundary == TimelineGenerationReadBoundary.AFTER_NAVIGATION_BATCH && cancelNextBatch) {
                    cancelNextBatch = false
                    throw CancellationException("cancel metadata")
                }
            },
        )
        var cancellation: CancellationException? = null
        try {
            reader.prepareNavigation(query)
        } catch (failure: CancellationException) {
            cancellation = failure
        }
        assertNotNull(cancellation)
        assertEquals(TimelineSeekStatus.DIRTY, dao.seekState()?.status)
        assertEquals(0, fixture.anchorCount())
        val fresh = requireNotNull(reader.prepareNavigation(query).getOrNull())
        assertEquals(600, fresh.itemCount)
        assertEquals(TimelineSeekStatus.DIRTY, dao.seekState()?.status)
        assertEquals(0, fixture.anchorCount())
    }

    @Test
    fun fullVolumeReplacementMarksDaysDirtyAndTheNextReadRebuildsExactlyOnce() = runTest {
        val epoch = publish((1L..600L).map { id -> staged("external_primary", MediaKind.IMAGE, id, id, id) })
        val reader = RoomTimelineReader(database, dao)
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        requireNotNull(reader.prepareNavigation(query).getOrNull())
        assertEquals(600L, reader.counters().navigationScalarRows)
        val run = "day-full-replacement"
        publication.insertStaging(
            (1L..600L).map { id ->
                staged("external_primary", MediaKind.IMAGE, id, id + 1_000, id).copy(
                    runId = run,
                    candidateAccessEpoch = epoch,
                )
            },
        )

        assertTrue(
            publication.commitVolumeReplacement(
                run,
                epoch,
                FULL_ACCESS,
                fixture.volume("external_primary", epoch).copy(durableGeneration = 2),
            ),
        )
        assertEquals(TimelineSeekStatus.DIRTY, requireNotNull(dao.dayState()).status)

        val rebuilt = requireNotNull(reader.prepareNavigation(query).getOrNull())
        assertEquals(600, rebuilt.itemCount)
        assertEquals(1_200L, reader.counters().navigationScalarRows)
        assertTrue(rebuilt === reader.prepareNavigation(query).getOrNull())
        assertEquals(1_200L, reader.counters().navigationScalarRows)
    }

    @Test
    fun dayCountsStayReadyForEveryPhotoWhateverTheDeviceZone() = runTest {
        val zone = java.time.ZoneId.of("America/St_Johns")
        val change = zone.rules.transitions.last { it.dateTimeBefore.toLocalDate() > it.dateTimeAfter.toLocalDate() }
        val modern = LocalDate.of(2024, 5, 1).utcMillis()
        val epoch = publish((1L..3L).map { id -> staged("external_primary", MediaKind.IMAGE, id, modern + id, id) })
        val reader = RoomTimelineReader(database, dao)
        val index = requireNotNull(reader.prepareNavigation(TimelineQuery(TimelineDirection.NEWEST_FIRST, zone.id)).getOrNull())
        assertTrue(index === reader.prepareNavigation(TimelineQuery(TimelineDirection.NEWEST_FIRST, "Asia/Tokyo")).getOrNull())

        assertTrue(publication.commitExact(epoch, FULL_ACCESS, fixture.volume("external_primary", epoch),
            fixture.media(epoch, 4, modern + 4, 4), MediaKind.IMAGE, 4))
        assertEquals(TimelineSeekStatus.READY, requireNotNull(dao.dayState()).status)

        assertTrue(publication.commitExact(epoch, FULL_ACCESS, fixture.volume("external_primary", epoch),
            fixture.media(epoch, 5, change.toEpochSecond() * 1_000 - 1, 5), MediaKind.IMAGE, 5))
        assertEquals(TimelineSeekStatus.READY, requireNotNull(dao.dayState()).status)
        assertEquals(5, requireNotNull(reader.prepareNavigation(TimelineQuery(TimelineDirection.NEWEST_FIRST, zone.id)).getOrNull()).itemCount)
    }

    @Test
    fun transactionRollbackRestoresMediaRevisionAndReadyDayAggregateTogether() = runTest {
        val epoch = publish((1L..3L).map { id -> staged("external_primary", MediaKind.IMAGE, id, id, id) })
        val reader = RoomTimelineReader(database, dao)
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val initial = requireNotNull(reader.prepareNavigation(query).getOrNull())
        val snapshot = requireNotNull(dao.presentationSnapshot())
        val dayState = requireNotNull(dao.dayState())

        try {
            database.withTransaction {
                assertTrue(
                    publication.commitExact(
                        epoch,
                        FULL_ACCESS,
                        fixture.volume("external_primary", epoch),
                        fixture.media(epoch, 4, 4, 4),
                        MediaKind.IMAGE,
                        4,
                    ),
                )
                throw ControlledRollback
            }
        } catch (failure: IllegalStateException) {
            assertTrue(failure === ControlledRollback)
        }

        assertEquals(snapshot, dao.presentationSnapshot())
        assertEquals(dayState, dao.dayState())
        assertEquals(setOf(1L, 2L, 3L), publication.mediaRowsForTest().map { it.mediaStoreId }.toSet())
        assertTrue(initial === reader.prepareNavigation(query).getOrNull())
        assertEquals(3L, reader.counters().navigationScalarRows)
    }

    @Test
    fun exactPublicationBurstKeepsDayAndCollectionProjectionsWritable() = runTest {
        val epoch = publish(listOf(
            staged("external_primary", MediaKind.IMAGE, 1, 1, 1).copy(relativePath = "Pictures/Test/"),
        ))
        val reader = RoomTimelineReader(database, dao)
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        requireNotNull(reader.prepareNavigation(query).getOrNull())
        val fence = fixture.volume("external_primary", epoch)

        (2L..576L).forEach { id ->
            assertTrue(
                publication.commitExact(
                    epoch,
                    FULL_ACCESS,
                    fence,
                    fixture.media(epoch, id, id, id).copy(relativePath = "Pictures/Test/"),
                    MediaKind.IMAGE,
                    id,
                ),
            )
        }

        assertEquals(576, requireNotNull(dao.presentationSnapshot()).itemCount)
        assertEquals(576, requireNotNull(reader.prepareNavigation(query).getOrNull()).itemCount)
        assertEquals(576, database.albumDao().catalogStart(
            requireNotNull(dao.presentationSnapshot()).presentationRevision,
            1,
        ).single().itemCount)

        (1L..576L).forEach { id ->
            assertTrue(publication.commitExact(epoch, FULL_ACCESS, fence, null, MediaKind.IMAGE, id))
        }
        assertEquals(0, requireNotNull(dao.presentationSnapshot()).itemCount)
        assertTrue(publication.mediaRowsForTest().isEmpty())
    }

    @Test
    fun canonicalDeltaJoinsRowsAlreadyPublishedByTheExactLane() = runTest {
        val path = "Pictures/MJGalleryTests/"
        val epoch = publish(listOf(
            staged("external_primary", MediaKind.IMAGE, 1, 1, 1).copy(relativePath = path),
        ))
        val fence = fixture.volume("external_primary", epoch)
        (2L..316L).forEach { id ->
            assertTrue(publication.commitExact(
                epoch, FULL_ACCESS, fence,
                fixture.media(epoch, id, id, id).copy(relativePath = path), MediaKind.IMAGE, id,
            ))
        }
        val run = "exact-canonical-join"
        publication.insertStaging((1L..576L).map { id ->
            staged("external_primary", MediaKind.IMAGE, id, id, id).copy(
                runId = run,
                relativePath = path,
                candidateAccessEpoch = epoch,
            )
        })

        assertTrue(publication.commitCanonicalDelta(
            runId = run,
            expectedEpoch = epoch,
            expectedScope = FULL_ACCESS,
            volumeFence = fence.copy(durableGeneration = 2),
            activeIds = mapOf(MediaKind.IMAGE to (1L..576L).toSet()),
        ))

        assertEquals(576, requireNotNull(dao.presentationSnapshot()).itemCount)
        assertEquals(576, database.albumDao().catalogStart(
            requireNotNull(dao.presentationSnapshot()).presentationRevision, 1,
        ).single().itemCount)
        assertTrue(publication.commitCanonicalDelta(
            "delete-all", epoch, FULL_ACCESS,
            volumeFence = fence.copy(durableGeneration = 3),
            activeIds = mapOf(MediaKind.IMAGE to emptySet()),
        ))
        assertEquals(0, requireNotNull(dao.presentationSnapshot()).itemCount)
    }

    @Test
    fun scalarMetadataQueriesExcludePendingTrashedRowsAndRejectWrongRevision() = runTest {
        val august30 = LocalDate.of(2026, 8, 30)
        val august12 = LocalDate.of(2026, 8, 12)
        val august29 = LocalDate.of(2026, 8, 29)
        val august28 = LocalDate.of(2026, 8, 28)
        publish(
            listOf(
                staged("external_primary", MediaKind.IMAGE, 1, august30.utcMillis(), 1),
                staged("external_primary", MediaKind.IMAGE, 2, august12.utcMillis(), 2),
                staged("external_primary", MediaKind.IMAGE, 3, august29.utcMillis(), 3)
                    .copy(isPending = true),
                staged("external_primary", MediaKind.IMAGE, 4, august28.utcMillis(), 4)
                    .copy(isTrashed = true),
            ),
        )
        val snapshot = requireNotNull(dao.presentationSnapshot())
        val stops = requireNotNull(
            RoomTimelineReader(database, dao).prepareNavigation(
                TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
            ).getOrNull(),
        )
        assertEquals(
            listOf(august12.toEpochDay(), august30.toEpochDay()),
            (0 until stops.size).map(stops::epochDay),
        )
        assertEquals(
            emptyList<Any>(),
            dao.navigationStart(snapshot.presentationRevision + 1L, TIMELINE_SEEK_STRIDE),
        )
    }

    @Test
    fun presentationChangeAfterStopReadsRejectsTheWholeGeneration() = runTest {
        val epoch = publish(listOf(staged("external_primary", MediaKind.IMAGE, 1, 1, 1)))
        val reader = RoomTimelineReader(
            database,
            dao,
            TimelineSeekRebuildObserver {},
            TimelineGenerationReadObserver { boundary ->
                if (boundary == TimelineGenerationReadBoundary.AFTER_RESOLUTION) {
                    assertTrue(
                        publication.commitExact(
                            expectedEpoch = epoch,
                            expectedScope = FULL_ACCESS,
                            expectedFence = fixture.volume("external_primary", epoch),
                            item = fixture.media(epoch, 2, 2, 2),
                            keyKind = MediaKind.IMAGE,
                            keyId = 2,
                        ),
                    )
                }
            },
        )
        val result = reader.open(
            TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
            TimelineTarget.Start,
        )
        assertEquals(TimelineReaderFailure.STALE_GENERATION, result.leftOrNull())
    }

    @Test
    fun accessScopeChangeDuringResolutionRejectsTheWholeGeneration() = runTest {
        publish(listOf(staged("external_primary", MediaKind.IMAGE, 1, 1, 1)))
        val reader = RoomTimelineReader(
            database,
            dao,
            TimelineSeekRebuildObserver {},
            TimelineGenerationReadObserver { boundary ->
                if (boundary == TimelineGenerationReadBoundary.AFTER_RESOLUTION) {
                    publication.beginScopeReplacement(
                        MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED),
                    )
                }
            },
        )
        val result = reader.open(
            TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
            TimelineTarget.Start,
        )
        assertEquals(TimelineReaderFailure.STALE_GENERATION, result.leftOrNull())
    }

    @Test
    fun revisionRaceInvalidatesThePageAndCancellationPropagates() = runTest {
        val epoch = publish(
            (1L..80L).map { id -> staged("external_primary", MediaKind.IMAGE, id, id, id) },
        )
        val snapshot = requireNotNull(dao.presentationSnapshot())
        val fence = fixture.volume("external_primary", epoch)
        val raceSource = fixture.source(
            query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
            snapshot = snapshot,
            observer = TimelineLoadObserver { boundary ->
                if (boundary == TimelineLoadBoundary.AFTER_ROWS) {
                    assertTrue(
                        publication.commitExact(
                            expectedEpoch = epoch,
                            expectedScope = FULL_ACCESS,
                            expectedFence = fence,
                            item = fixture.media(epoch, 81, 81, 81),
                            keyKind = MediaKind.IMAGE,
                            keyId = 81,
                        ),
                    )
                }
            },
        )
        assertTrue(
            raceSource.load(PagingSource.LoadParams.Refresh(null, 60, false))
                is PagingSource.LoadResult.Invalid,
        )

        val current = requireNotNull(dao.presentationSnapshot())
        val cancelledSource = fixture.source(
            TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
            current,
            TimelineLoadObserver { throw CancellationException("test cancellation") },
        )
        var cancellation: CancellationException? = null
        try {
            cancelledSource.load(PagingSource.LoadParams.Refresh(null, 60, false))
        } catch (failure: CancellationException) {
            cancellation = failure
        }
        assertNotNull(cancellation)
    }

    private suspend fun publish(rows: List<com.mudlej.mjgallery.library.db.ReconcileStagingEntity>) =
        fixture.publish(rows)
    private fun staged(volume: String, kind: MediaKind, id: Long, instant: Long, added: Long) =
        fixture.staged(volume, kind, id, instant, added)
    private fun LocalDate.utcMillis(): Long =
        atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

    private companion object {
        val ControlledRollback = IllegalStateException("controlled day rollback")
    }
}
