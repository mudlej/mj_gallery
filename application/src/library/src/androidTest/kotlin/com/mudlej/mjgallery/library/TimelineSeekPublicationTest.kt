package com.mudlej.mjgallery.library

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.TimelineSeekStatus
import com.mudlej.mjgallery.library.db.TIMELINE_SEEK_STRIDE
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineSeekPublicationTest {
    private lateinit var fixture: TimelineReaderRoomFixture
    private val database get() = fixture.database
    private val publication get() = fixture.publication
    private val dao get() = fixture.timeline

    @Before fun createDatabase() { fixture = TimelineReaderRoomFixture() }
    @After fun closeDatabase() = fixture.close()

    @Test
    fun cancelledSeekRebuildLeavesStateDirtyAndPublishesNoPartialAnchors() = runTest {
        publish((1L..600L).map { id -> staged(id) })
        val reader = RoomTimelineReader(
            database,
            dao,
            TimelineSeekRebuildObserver { count ->
                if (count == TIMELINE_SEEK_STRIDE) throw CancellationException("stop rebuild")
            },
        )
        var cancellation: CancellationException? = null
        try {
            reader.open(
                TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
                TimelineTarget.Fraction(0.5),
            )
        } catch (failure: CancellationException) {
            cancellation = failure
        }
        assertNotNull(cancellation)
        assertEquals(TimelineSeekStatus.DIRTY, dao.seekState()?.status)
        assertEquals(0, fixture.anchorCount())
    }

    @Test
    fun staleSeekRebuildCannotPublishAnchorsForTheAdvancedRevision() = runTest {
        val epoch = publish((1L..600L).map { id -> staged(id) })
        val reader = RoomTimelineReader(
            database,
            dao,
            TimelineSeekRebuildObserver { count ->
                if (count == TIMELINE_SEEK_STRIDE) {
                    assertTrue(
                        publication.commitExact(
                            expectedEpoch = epoch,
                            expectedScope = FULL_ACCESS,
                            expectedFence = fixture.volume("external_primary", epoch),
                            item = fixture.media(epoch, 601, 601, 601),
                            keyKind = MediaKind.IMAGE,
                            keyId = 601,
                        ),
                    )
                }
            },
        )
        val result = reader.open(
            TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
            TimelineTarget.Fraction(0.5),
        )
        assertEquals(TimelineReaderFailure.STALE_GENERATION, result.leftOrNull())
        assertEquals(TimelineSeekStatus.DIRTY, dao.seekState()?.status)
        assertEquals(0, fixture.anchorCount())
    }

    @Test
    fun readyAnchorsAreDirtiedAtomicallyByTheNextPresentationRevision() = runTest {
        val epoch = publish((1L..600L).map { id -> staged(id) })
        val reader = RoomTimelineReader(database, dao)
        assertTrue(
            reader.open(
                TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
                TimelineTarget.Fraction(0.75),
            ).isRight(),
        )
        assertEquals(TimelineSeekStatus.READY, dao.seekState()?.status)
        assertEquals(2, fixture.anchorCount())

        assertTrue(
            publication.commitExact(
                expectedEpoch = epoch,
                expectedScope = FULL_ACCESS,
                expectedFence = fixture.volume("external_primary", epoch),
                item = fixture.media(epoch, 601, 601, 601),
                keyKind = MediaKind.IMAGE,
                keyId = 601,
            ),
        )
        val presentation = requireNotNull(dao.presentationSnapshot())
        val seek = requireNotNull(dao.seekState())
        assertEquals(TimelineSeekStatus.DIRTY, seek.status)
        assertEquals(presentation.presentationRevision, seek.presentationRevision)
        assertEquals(presentation.itemCount, seek.itemCount)
    }

    @Test
    fun replacedSparseAnchorsRejectPausedOrdinalReadsAsStale() = runTest {
        withContext(Dispatchers.Default) {
            withTimeout(30_000) {
                for (direction in TimelineDirection.entries) {
                    val epoch = publish((1L..600L).map { staged(it) })
                    val query = TimelineQuery(direction, "UTC")
                    val snapshot = requireNotNull(dao.presentationSnapshot())
                    val paused = CompletableDeferred<Unit>()
                    val resume = CompletableDeferred<Unit>()
                    val reader = RoomTimelineReader(
                        database,
                        dao,
                        TimelineSeekRebuildObserver {},
                        TimelineGenerationReadObserver {
                            if (it == TimelineGenerationReadBoundary.BEFORE_ORDINAL_ANCHOR &&
                                paused.complete(Unit)
                            ) {
                                resume.await()
                            }
                        },
                    )
                    val target = TimelineTarget.Ordinal(
                        300,
                        TimelineReaderSnapshot(
                            query,
                            snapshot.presentationRevision,
                            snapshot.itemCount,
                        ),
                    )
                    val oldRead = async { reader.open(query, target) }
                    try {
                        paused.await()
                        assertEquals(TimelineSeekStatus.READY, dao.seekState()?.status)
                        assertTrue(
                            publication.commitExact(
                                epoch,
                                FULL_ACCESS,
                                fixture.volume("external_primary", epoch),
                                fixture.media(epoch, 601, 601, 601),
                                MediaKind.IMAGE,
                                601,
                            ),
                        )
                        val current = requireNotNull(dao.presentationSnapshot())
                        val fresh = requireNotNull(
                            reader.open(
                                query,
                                TimelineTarget.Ordinal(
                                    300,
                                    TimelineReaderSnapshot(
                                        query,
                                        current.presentationRevision,
                                        current.itemCount,
                                    ),
                                ),
                            ).getOrNull(),
                        )
                        assertEquals(snapshot.presentationRevision + 1, fresh.presentationRevision)
                        assertEquals(TimelineSeekStatus.READY, dao.seekState()?.status)
                        assertEquals(
                            null,
                            dao.seekAnchorAtOrBeforeOrdinal(snapshot.presentationRevision, epoch, 300),
                        )
                    } finally {
                        resume.complete(Unit)
                    }
                    assertEquals(TimelineReaderFailure.STALE_GENERATION, oldRead.await().leftOrNull())
                }
            }
        }
    }

    @Test
    fun missingSparseAnchorsWithAnUnchangedSnapshotRemainInvariantFailures() = runTest {
        publish(listOf(staged(1)))
        val snapshot = requireNotNull(dao.presentationSnapshot())
        val reader = RoomTimelineReader(
            database,
            dao,
            TimelineSeekRebuildObserver {},
            TimelineGenerationReadObserver {
                if (it == TimelineGenerationReadBoundary.BEFORE_ORDINAL_ANCHOR) {
                    withContext(Dispatchers.IO) {
                        database.openHelper.writableDatabase.execSQL("DELETE FROM timeline_seek_anchor")
                    }
                }
            },
        )
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC")
        val target = TimelineTarget.Ordinal(
            0,
            TimelineReaderSnapshot(query, snapshot.presentationRevision, snapshot.itemCount),
        )
        var failure: IllegalStateException? = null
        try {
            reader.open(query, target)
        } catch (expected: IllegalStateException) {
            failure = expected
        }
        assertEquals(snapshot, dao.presentationSnapshot())
        assertEquals(TimelineSeekStatus.READY, dao.seekState()?.status)
        assertEquals("Ready Timeline seek projection has no ordinal anchor", failure?.message)
    }

    private suspend fun publish(rows: List<com.mudlej.mjgallery.library.db.ReconcileStagingEntity>) =
        fixture.publish(rows)
    private fun staged(id: Long) =
        fixture.staged("external_primary", MediaKind.IMAGE, id, id, id)
}
