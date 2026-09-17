package com.mudlej.mjgallery.library

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.MediaItemEntity
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.TimelinePresentationSnapshot
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

internal class TimelineReaderRoomFixture {
    val database = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext<Context>(),
        LibraryDatabase::class.java,
    ).addCallback(com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK).build()
    val publication = database.libraryDao()
    val timeline = database.timelineDao()

    fun close() = database.close()

    suspend fun loadEveryPage(
        direction: TimelineDirection,
        loadSize: Int,
    ): List<TimelinePageItem> {
        val snapshot = requireNotNull(timeline.presentationSnapshot())
        val source = source(TimelineQuery(direction, "UTC"), snapshot)
        val result = ArrayList<TimelinePageItem>()
        var load = source.load(PagingSource.LoadParams.Refresh(null, loadSize, false))
        while (true) {
            val page = load as PagingSource.LoadResult.Page
            result += page.data
            val key = page.nextKey ?: return result
            load = source.load(PagingSource.LoadParams.Append(key, loadSize, false))
        }
    }

    fun source(
        query: TimelineQuery,
        snapshot: TimelinePresentationSnapshot,
        observer: TimelineLoadObserver = TimelineLoadObserver {},
    ) = TimelinePagingSource(
        dao = timeline,
        query = query,
        generation = snapshot,
        counters = MutableTimelineReaderCounters(),
        loadObserver = observer,
    )

    suspend fun assertSettled(
        reader: RoomTimelineReader,
        query: TimelineQuery,
        target: TimelineTarget,
        id: Long,
        ordinal: Int,
    ) {
        val generation = requireNotNull(reader.open(query, target).getOrNull())
        val resolved = requireNotNull(generation.resolvedTarget)
        assertEquals(id, resolved.position.key.mediaStoreId)
        assertEquals(ordinal, resolved.globalOrdinal)
        assertEquals(generation.snapshot, resolved.snapshot)
    }

    suspend fun publish(rows: List<ReconcileStagingEntity>): Long {
        val epoch = publication.beginScopeReplacement(FULL_ACCESS)
        val run = "deep-$epoch"
        publication.insertStaging(rows.map { it.copy(runId = run, candidateAccessEpoch = epoch) })
        assertTrue(
            publication.publishSnapshot(
                run,
                epoch,
                rows.map(ReconcileStagingEntity::volumeName).distinct().map { volume(it, epoch) },
            ),
        )
        return epoch
    }

    fun staged(
        volume: String,
        kind: MediaKind,
        id: Long,
        instant: Long,
        added: Long,
    ) = ReconcileStagingEntity(
        runId = "fixture",
        volumeName = volume,
        kind = kind,
        mediaStoreId = id,
        displayName = id.toString(),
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

    fun media(epoch: Long, id: Long, instant: Long, added: Long) = MediaItemEntity(
        volumeName = "external_primary",
        kind = MediaKind.IMAGE,
        mediaStoreId = id,
        displayName = id.toString(),
        mimeType = "image/jpeg",
        width = 1,
        height = 1,
        durationMillis = 0,
        timelineInstant = instant,
        dateAdded = added,
        generationModified = 1,
        size = 1,
        accessEpoch = epoch,
    )

    fun volume(name: String, epoch: Long) = VolumeCheckpointEntity(
        volumeName = name,
        opaqueVersion = "v1",
        durableGeneration = 1,
        mounted = true,
        reconcileState = ReconcileState.READY,
        committedAccessEpoch = epoch,
    )

    fun position(
        volume: String,
        kind: MediaKind,
        id: Long,
        instant: Long,
        added: Long,
    ) = TimelinePosition(instant, added, key(volume, kind, id))

    fun anchorCount(): Int = database.query(
        "SELECT COUNT(*) FROM timeline_seek_anchor",
        emptyArray(),
    ).use { cursor ->
        assertTrue(cursor.moveToFirst())
        cursor.getInt(0)
    }

    fun assertBoundedPlan(sql: String, arguments: Array<Any?>, expectedIndex: String) {
        val plan = queryPlan(sql, arguments)
        assertTrue(plan.toString(), plan.any { it.contains(expectedIndex) })
        assertFalse(plan.toString(), plan.any(::isUnboundedPlan))
        assertFalse(sql.contains("OFFSET", ignoreCase = true))
    }

    private fun queryPlan(sql: String, arguments: Array<Any?>): List<String> =
        database.query("EXPLAIN QUERY PLAN $sql", arguments).use { cursor ->
            buildList {
                val detail = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) add(cursor.getString(detail))
            }
        }

    private fun isUnboundedPlan(detail: String): Boolean =
        detail.contains("SCAN m") || detail.contains("AUTOMATIC") ||
            detail.contains("USE TEMP B-TREE")
}

internal val FULL_ACCESS = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
