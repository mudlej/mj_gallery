package com.mudlej.mjgallery.library

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TIMELINE_DATE_RULE_VERSION
import com.mudlej.mjgallery.library.db.DateRuleStateEntity
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import com.mudlej.mjgallery.library.db.buildLibraryDatabase
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CaptureDatePassScaleTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "capture-date-pass-scale.db"
    private val volume = "external_primary"
    private val items = 50_000L

    @After fun delete() {
        context.deleteDatabase(name)
    }

    @Test fun aNewProcessOverASettledLibraryDoesNotRedoTheWholePass(): Unit = runBlocking {
        context.deleteDatabase(name)
        val database = buildLibraryDatabase(context, name)
        try {
            val epoch = seed(database)
            val rowsRead = AtomicInteger()
            val first = pass(database, epoch, rowsRead)
            assertEquals(items.toInt(), rowsRead.get())
            val restarts = (1..3).map { pass(database, epoch, rowsRead.also { it.set(0) }) to rowsRead.get() }
            assertEquals(0, database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM pending_date").use { it.moveToFirst(); it.getInt(0) })
            Log.i("MJScale", "datePass50k first=${first}ms newProcess=${restarts.map { it.first }}ms rowsRead=${restarts.map { it.second }}")
            assertTrue(restarts.all { it.first < 60_000L })
            assertEquals(listOf(0, 0, 0), restarts.map { it.second })
        } finally { database.close() }
    }

    private suspend fun pass(database: LibraryDatabase, epoch: Long, rowsRead: AtomicInteger): Long {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val ends = AtomicInteger()
        val room = RoomCaptureDateStore(database)
        val store = object : CaptureDateStore by room {
            override suspend fun hasPending(): Boolean = room.hasPending().also { ends.incrementAndGet() }
        }
        val state = MutableStateFlow<LibraryState>(LibraryState.Bootstrapping)
        val resolver = CaptureDateResolver(
            state = state,
            republish = {},
            permissions = FakePermission(FULL),
            mounts = FakeVolumes(setOf(volume)),
            source = object : CaptureDateSource {
                override fun rows(volumeName: String, kind: MediaKind, generationAfter: Long?) =
                    if (kind != MediaKind.IMAGE || (generationAfter != null && generationAfter >= 1)) emptyList()
                    else (1L..items).map { DateRow(MediaKind.IMAGE, it, "$it.jpg", "image/jpeg", 1, it * 1000, it, it, 1) }
                        .also { rowsRead.addAndGet(it.size) }
                override fun probe(volumeName: String, mediaStoreId: Long) = CaptureProbe.Failed
            },
            store = store,
            worker = Dispatchers.IO,
            nowMillis = { 1_750_000_000_000L },
            zone = { ZoneOffset.UTC },
            settleMillis = 0,
        )
        resolver.start(scope)
        val started = SystemClock.elapsedRealtime()
        state.value = LibraryState.Ready(FULL, items.toInt(), 1, visibility = LibraryVisibility(epoch, mapOf(volume to "v1")))
        withTimeout(120_000) { while (ends.get() < 2) delay(2) }
        val took = SystemClock.elapsedRealtime() - started
        scope.coroutineContext.job.cancelAndJoin()
        return took
    }

    private suspend fun seed(database: LibraryDatabase): Long {
        val publication = database.libraryDao()
        val epoch = publication.beginScopeReplacement(FULL_ACCESS)
        val db = database.openHelper.writableDatabase
        db.execSQL("""
            WITH RECURSIVE n(value) AS (SELECT 1 UNION ALL SELECT value + 1 FROM n WHERE value < $items)
            INSERT INTO reconcile_staging (runId, volumeName, kind, mediaStoreId, relativePath, displayName, mimeType, width, height,
                durationMillis, timelineInstant, dateAdded, generationModified, size, isPending, isTrashed, candidateAccessEpoch, seenInFinalFence)
            SELECT 'seed', '$volume', 'IMAGE', value, 'DCIM/Camera/', value || '.jpg', 'image/jpeg', 1, 1, 0, value * 1000, value, 1, 1, 0, 0, $epoch, 0
            FROM n
        """.trimIndent())
        assertTrue(publication.publishSnapshot("seed", epoch, listOf(VolumeCheckpointEntity(volume, "v1", 1, true, ReconcileState.READY, epoch))))
        db.execSQL("""
            WITH RECURSIVE n(value) AS (SELECT 1 UNION ALL SELECT value + 1 FROM n WHERE value < $items)
            INSERT INTO capture_date (volumeName, kind, mediaStoreId, dateModifiedSeconds, size, localMillis, weak)
            SELECT '$volume', 'IMAGE', value, value, 1, value * 1000, 0 FROM n
        """.trimIndent())
        RoomCaptureDateStore(database).markRuleCurrentForScale(volume)
        return epoch
    }
}

private suspend fun RoomCaptureDateStore.markRuleCurrentForScale(volume: String) =
    savePass(DateRuleStateEntity(volume, TIMELINE_DATE_RULE_VERSION))
