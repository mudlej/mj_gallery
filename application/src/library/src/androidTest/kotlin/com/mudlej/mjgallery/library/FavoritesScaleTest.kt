package com.mudlej.mjgallery.library

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import com.mudlej.mjgallery.library.db.buildLibraryDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoritesScaleTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "favorites-scale.db"
    private val volume = "external_primary"

    @After fun delete() { context.deleteDatabase(name) }

    @Test fun backfillDeltaAndReadsStayShortOnFiftyThousandItems(): Unit = runBlocking {
        context.deleteDatabase(name)
        val database = buildLibraryDatabase(context, name)
        try {
            val epoch = publish(database)
            val dao = database.libraryDao()
            val sql = database.openHelper.writableDatabase
            sql.execSQL("UPDATE volume_checkpoint SET favoritesPending = 1")
            val backfilled = (1..BACKFILLED).map { it * (COUNT / BACKFILLED).toLong() - 3 }
            val favorites = backfilled.groupBy { kind(it) }
            val checkpoint = requireNotNull(dao.checkpoint(volume))
            val backfillMillis = timed {
                assertTrue(dao.commitCanonicalDelta("none", epoch, FULL_ACCESS, false, checkpoint, emptyMap(), favorites))
            }
            assertEquals(BACKFILLED, count(database, "SELECT COUNT(*) FROM media_item WHERE isFavorite = 1"))
            assertFalse(requireNotNull(dao.checkpoint(volume)).favoritesPending)

            val touched = (1..TOGGLED).map { it * 211L }
            val touchMillis = timed { delta(database, epoch, touched, COUNT + 1L, flip = false) }
            val toggleMillis = timed { delta(database, epoch, touched, COUNT + 2L, flip = true) }
            assertEquals(BACKFILLED + TOGGLED - touched.count { it in backfilled } * 2,
                count(database, "SELECT COUNT(*) FROM media_item WHERE isFavorite = 1"))

            val reader = RoomFavorites(database, context, IGNORED_DIAGNOSTICS,
                FavoriteStore { keys, _ -> keys.map { StoredFavorite(it.volumeName, it.kind, it.mediaStoreId, 0, 0) } })
            val shown = count(database, "SELECT COUNT(*) FROM media_item WHERE isFavorite = 1")
            val countMillis = median { assertEquals(shown, reader.observeCount().first()) }
            val newestMillis = median { assertEquals(4, reader.observeNewest(4).first().size) }
            val pageMillis = median { assertEquals(60, FavoriteRows(database.favoritesDao(), revision(database)).start(60).size) }
            val selection = (1L..SELECTION).map { key(volume, kind(it), it) }
            val amongMillis = median { reader.favoritesAmong(selection) }
            val applied = (1L..APPLIED).map { it * 97 + 1 }.map { key(volume, kind(it), it) }
            val appliedMillis = timed { reader.applied(applied, true) }
            val triggeredMillis = timed {
                sql.execSQL("UPDATE media_item SET isFavorite = 0, accessEpoch = accessEpoch WHERE mediaStoreId IN " +
                    applied.joinToString(",", "(", ")") { it.mediaStoreId.toString() })
            }
            Log.i(TAG, "items=$COUNT backfill$BACKFILLED=${backfillMillis}ms delta$TOGGLED touch=${touchMillis}ms " +
                "favoriteToggle=${toggleMillis}ms count=${countMillis}ms newest4=${newestMillis}ms page60=${pageMillis}ms " +
                "among$SELECTION=${amongMillis}ms applied$APPLIED=${appliedMillis}ms sameRowsWithCollectionTrigger=${triggeredMillis}ms")
            assertTrue("backfill $backfillMillis", backfillMillis < WRITE_LIMIT_MILLIS)
            assertTrue("toggle $toggleMillis", toggleMillis < WRITE_LIMIT_MILLIS)
            assertTrue("count $countMillis", countMillis < READ_LIMIT_MILLIS)
            assertTrue("newest $newestMillis", newestMillis < READ_LIMIT_MILLIS)
            assertTrue("page $pageMillis", pageMillis < READ_LIMIT_MILLIS)
            assertTrue("applied $appliedMillis", appliedMillis < WRITE_LIMIT_MILLIS)
        } finally { database.close() }
    }

    private suspend fun delta(database: LibraryDatabase, epoch: Long, ids: List<Long>, generation: Long, flip: Boolean) {
        val run = "delta-$generation"
        database.openHelper.writableDatabase.execSQL("""
            INSERT INTO reconcile_staging (runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width,
                height, durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed,
                candidateAccessEpoch, seenInFinalFence, nameSortKey, displayNameSearch, dateTakenMillis, isFavorite)
            SELECT '$run', volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height, durationMillis,
                timelineInstant, dateAdded, $generation, size, 0, 0, accessEpoch, 1, nameSortKey, displayNameSearch,
                dateTakenMillis, CASE WHEN ${if (flip) 1 else 0} = 1 THEN 1 - isFavorite ELSE isFavorite END
            FROM media_item WHERE mediaStoreId IN ${ids.joinToString(",", "(", ")")}
        """.trimIndent())
        val dao = database.libraryDao()
        val checkpoint = requireNotNull(dao.checkpoint(volume)).copy(durableGeneration = generation)
        assertTrue(dao.commitCanonicalDelta(run, epoch, FULL_ACCESS, false, checkpoint, emptyMap()))
    }

    private suspend fun publish(database: LibraryDatabase): Long {
        val dao = database.libraryDao()
        val epoch = dao.beginScopeReplacement(FULL_ACCESS)
        database.openHelper.writableDatabase.execSQL("""
            WITH RECURSIVE n(value) AS (SELECT 1 UNION ALL SELECT value + 1 FROM n WHERE value < $COUNT)
            INSERT INTO reconcile_staging (runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width,
                height, durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed,
                candidateAccessEpoch, seenInFinalFence, nameSortKey, displayNameSearch, dateTakenMillis)
            SELECT 'seed', '$volume', CASE WHEN value % 7 = 0 THEN 'VIDEO' ELSE 'IMAGE' END, value,
                CASE WHEN value % 3 = 0 THEN 'DCIM/Camera/' ELSE 'Pictures/A' || (value % $FOLDERS) || '/' END,
                'IMG_' || value || '.jpg', 'image/jpeg', 4000, 3000, 0,
                $START_MILLIS + value * $STEP_MILLIS + (value * 7919) % 600000,
                ($START_MILLIS + value * $STEP_MILLIS) / 1000 + (value % 13) * 86400, value, 2000000 + value, 0, 0, $epoch, 0,
                '1img_0' || length(value) || value || '.jpg', 'img_' || value || '.jpg',
                CASE WHEN value % 5 = 0 THEN NULL ELSE $START_MILLIS + value * $STEP_MILLIS END
            FROM n
        """.trimIndent())
        assertTrue(dao.publishSnapshot("seed", epoch,
            listOf(VolumeCheckpointEntity(volume, "v1", COUNT.toLong(), true, ReconcileState.READY, epoch))))
        return epoch
    }

    private fun kind(id: Long) = if (id % 7 == 0L) MediaKind.VIDEO else MediaKind.IMAGE

    private suspend fun revision(database: LibraryDatabase) =
        requireNotNull(database.timelineDao().presentationSnapshot()).presentationRevision

    private fun count(database: LibraryDatabase, query: String) =
        database.openHelper.readableDatabase.query(query).use { it.moveToFirst(); it.getInt(0) }

    private suspend fun median(block: suspend () -> Unit): Double {
        repeat(2) { block() }
        val samples = (1..RUNS).map { timed { block() } }
        return samples.sorted()[samples.size / 2]
    }

    private inline fun timed(block: () -> Unit): Double {
        val start = SystemClock.elapsedRealtimeNanos()
        block()
        return (SystemClock.elapsedRealtimeNanos() - start) / 1e6
    }

    private companion object {
        const val TAG = "MJFavoritesScale"
        const val COUNT = 50_000
        const val FOLDERS = 200
        const val BACKFILLED = 500
        const val TOGGLED = 200
        const val SELECTION = 2_000L
        const val APPLIED = 500L
        const val RUNS = 9
        const val START_MILLIS = 1_577_836_800_000L
        const val STEP_MILLIS = 3_153_600L
        const val READ_LIMIT_MILLIS = 50.0
        const val WRITE_LIMIT_MILLIS = 1_000.0
    }
}
