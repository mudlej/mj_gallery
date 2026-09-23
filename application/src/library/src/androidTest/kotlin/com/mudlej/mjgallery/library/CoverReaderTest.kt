package com.mudlej.mjgallery.library

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.library.db.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CopyOnWriteArrayList

class CoverReaderTest {
    @Test fun candidateSamplingUsesExactMembershipOrderedIndexesAndRevisionFences() = runBlocking {
        val queries = CopyOnWriteArrayList<Pair<String, List<Any?>>>()
        val database = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK)
            .setQueryCallback({ sql, args -> if (sql.trimStart().startsWith("SELECT m.* FROM")) queries += sql to args }, { it.run() })
            .build()
        try {
            val dao = database.libraryDao()
            val scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
            val epoch = dao.beginScopeReplacement(scope)
            fun row(id: Long, path: String, instant: Long) = ReconcileStagingEntity(
                runId = "cover-reader", volumeName = "external_primary", kind = MediaKind.IMAGE, mediaStoreId = id,
                relativePath = path, displayName = "$id.png", mimeType = "image/png", width = 1, height = 1,
                durationMillis = 0, timelineInstant = instant, dateAdded = 1, generationModified = 1, size = 1,
                candidateAccessEpoch = epoch)
            dao.insertStaging((1L..400L).map { row(it, "Pictures/Root/", 10000 - it) } + listOf(
                row(5000, "Pictures/Root/Child/", 20000), row(6000, "Pictures/Rootish/", 30000)))
            assertTrue(dao.publishSnapshot("cover-reader", epoch, listOf(VolumeCheckpointEntity("external_primary", "v1", 1, true, ReconcileState.READY, epoch))))
            val revision = database.timelineDao().presentationSnapshot()!!.presentationRevision
            val reader = RoomCoverReader(database.timelineDao())
            val album = CoverCollection.Album(AlbumId("external_primary", "Pictures/Root/"))
            val folder = CoverCollection.Folder(FolderId("external_primary", "Pictures/Root/"))
            assertEquals(1L, reader.candidate(album, revision, CoverPosition.Newest(1)).getOrNull()!!.key.mediaStoreId)
            assertEquals(320L, reader.candidate(album, revision, CoverPosition.Newest(320)).getOrNull()!!.key.mediaStoreId)
            assertEquals(5000L, reader.candidate(folder, revision, CoverPosition.Newest(1)).getOrNull()!!.key.mediaStoreId)
            assertEquals(400L, reader.candidate(folder, revision, CoverPosition.Oldest).getOrNull()!!.key.mediaStoreId)
            val child = MediaKey.create("external_primary", MediaKind.IMAGE, 5000).getOrNull()!!
            assertNull(reader.candidate(album, revision, CoverPosition.Exact(child)).getOrNull())
            assertEquals(child, reader.candidate(folder, revision, CoverPosition.Exact(child)).getOrNull()!!.key)
            for ((sql, args) in queries.toList()) {
                val plan = database.query("EXPLAIN QUERY PLAN $sql", args.toTypedArray()).use { cursor ->
                    buildList { while (cursor.moveToNext()) add(cursor.getString(3)) }.joinToString("\n")
                }
                assertFalse(plan, plan.contains("SCAN m"))
                assertFalse(plan, plan.contains("SCAN f"))
                assertFalse(plan, plan.contains("USE TEMP B-TREE FOR ORDER BY"))
            }
            assertEquals(CoverReadFailure.STALE, reader.candidate(album, revision + 1, CoverPosition.Newest(1)).leftOrNull())
            dao.gateAccess(MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED), false)
            assertEquals(CoverReadFailure.NOT_READY, reader.candidate(folder, revision, CoverPosition.Oldest).leftOrNull())
        } finally { database.close() }
    }
}
