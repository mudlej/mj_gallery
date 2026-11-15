package com.mudlej.mjgallery.library

import android.os.SystemClock
import android.util.Log
import com.mudlej.mjgallery.domain.media.MediaKind
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DateWorkScaleTest {
    private val volume = "external_primary"
    private val tenDays = 864_000_000L

    @Test fun applyingTwentyThousandDatesAndLargeSyncBatchesAreShortWrites() = runBlocking {
        val fixture = TimelineReaderRoomFixture()
        try {
            val db = fixture.database.openHelper.writableDatabase
            val publication = fixture.publication
            val epoch = publication.beginScopeReplacement(FULL_ACCESS)
            db.execSQL(staging("seed", epoch, first = 1, count = 50_000, shift = 0))
            assertTrue(publication.publishSnapshot("seed", epoch, listOf(fixture.volume(volume, epoch))))
            val store = RoomCaptureDateStore(fixture.database)

            db.execSQL(
                """
                INSERT INTO pending_date
                SELECT volumeName, kind, mediaStoreId, generationModified, timelineInstant + $tenDays
                FROM media_item WHERE mediaStoreId % 5 < 2
                """.trimIndent(),
            )
            assertEquals(20_000, store.pendingCount(epoch))
            val apply = timed { assertTrue(store.applyPending(epoch)) }
            assertEquals(20_000, fixture.count("media_item WHERE timelineInstant = mediaStoreId * 1000 + $tenDays"))
            assertEquals(50_000, fixture.count("media_item"))
            assertEquals(60, fixture.count("album_aggregate"))
            assertEquals(
                0,
                fixture.count(
                    "folder_membership AS f JOIN media_item AS m ON m.kind = f.kind AND m.mediaStoreId = f.mediaStoreId " +
                        "WHERE f.timelineSortInstant != m.timelineSortInstant",
                ),
            )

            db.execSQL(
                """
                INSERT INTO pending_date
                SELECT volumeName, kind, mediaStoreId, generationModified, timelineInstant + 1
                FROM media_item WHERE mediaStoreId % 50 = 7
                """.trimIndent(),
            )
            assertEquals(1_000, store.pendingCount(epoch))
            val few = timed { assertTrue(store.applyPending(epoch)) }
            assertEquals(1_000, fixture.count("media_item WHERE timelineInstant % 1000 = 1"))
            assertEquals(
                0,
                fixture.count(
                    "folder_membership AS f JOIN media_item AS m ON m.kind = f.kind AND m.mediaStoreId = f.mediaStoreId " +
                        "WHERE f.timelineSortInstant != m.timelineSortInstant",
                ),
            )

            db.execSQL(
                """
                INSERT INTO reconcile_staging (
                    runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                    durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed,
                    candidateAccessEpoch, seenInFinalFence
                )
                SELECT 'same', volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                       durationMillis, timelineInstant + (mediaStoreId <= 10), dateAdded, generationModified, size, 0, 0,
                       $epoch, 0
                FROM media_item
                """.trimIndent(),
            )
            db.execSQL("CREATE TABLE touched (id INTEGER)")
            db.execSQL("CREATE TRIGGER count_touched AFTER UPDATE ON media_item BEGIN INSERT INTO touched VALUES (NEW.mediaStoreId); END")
            val unchanged = timed {
                assertTrue(publication.commitCanonicalDelta(
                    runId = "same", expectedEpoch = epoch, expectedScope = FULL_ACCESS,
                    volumeFence = fixture.volume(volume, epoch), activeIds = mapOf(MediaKind.IMAGE to (1L..50_000L).toSet()),
                ))
            }
            assertEquals(10, fixture.count("touched"))

            db.execSQL(staging("new", epoch, first = 50_001, count = 5_000, shift = 0))
            val added = timed {
                assertTrue(publication.commitCanonicalDelta(
                    runId = "new", expectedEpoch = epoch, expectedScope = FULL_ACCESS,
                    volumeFence = fixture.volume(volume, epoch), activeIds = mapOf(MediaKind.IMAGE to (1L..55_000L).toSet()),
                ))
            }
            assertEquals(55_000, fixture.count("media_item"))
            assertEquals(55_000, fixture.count("folder_membership WHERE direct = 1"))

            db.execSQL(staging("moved", epoch, first = 20_001, count = 2_000, shift = 77))
            val changed = timed {
                assertTrue(publication.commitCanonicalDelta(
                    runId = "moved", expectedEpoch = epoch, expectedScope = FULL_ACCESS,
                    volumeFence = fixture.volume(volume, epoch), activeIds = mapOf(MediaKind.IMAGE to (1L..55_000L).toSet()),
                ))
            }
            assertEquals(2_000, fixture.count("media_item WHERE timelineInstant = mediaStoreId * 1000 + 77"))

            Log.i("MJScale", "apply20k=${apply}ms apply1k=${few}ms unchanged50k=${unchanged}ms new5k=${added}ms changed2k=${changed}ms")
            assertTrue("changed rows took $changed ms", changed < SYNC_LIMIT_MILLIS)
            assertTrue("apply took $apply ms", apply < APPLY_LIMIT_MILLIS)
            assertTrue("small apply took $few ms", few < SYNC_LIMIT_MILLIS)
            assertTrue("unchanged rows took $unchanged ms", unchanged < SYNC_LIMIT_MILLIS)
            assertTrue("new rows took $added ms", added < SYNC_LIMIT_MILLIS)
        } finally { fixture.close() }
    }

    private fun staging(run: String, epoch: Long, first: Int, count: Int, shift: Long) = """
        WITH RECURSIVE n(value) AS (SELECT $first UNION ALL SELECT value + 1 FROM n WHERE value < ${first + count - 1})
        INSERT INTO reconcile_staging (
            runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
            durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed,
            candidateAccessEpoch, seenInFinalFence
        )
        SELECT '$run', '$volume', 'IMAGE', value, 'Pictures/Trips/A' || (value % 60) || '/', CAST(value AS TEXT),
               'image/jpeg', 1, 1, 0, value * 1000 + $shift, value, 1, 1, 0, 0, $epoch, 0
        FROM n
    """.trimIndent()

    private suspend fun timed(block: suspend () -> Unit): Long {
        val start = SystemClock.elapsedRealtime()
        block()
        return SystemClock.elapsedRealtime() - start
    }

    private fun TimelineReaderRoomFixture.count(from: String): Int =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $from").use { it.moveToFirst(); it.getInt(0) }

    private companion object {
        const val APPLY_LIMIT_MILLIS = 20_000L
        const val SYNC_LIMIT_MILLIS = 10_000L
    }
}
