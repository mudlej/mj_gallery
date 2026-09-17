package com.mudlej.mjgallery.library

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumCatalogReadTest {
    @Test
    fun cachedCatalogReadOnLargeLibrary() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val recording = AtomicBoolean(false)
        val queries = CopyOnWriteArrayList<Pair<Long, String>>()
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK)
            .setQueryCallback(
                RoomDatabase.QueryCallback { sql, _ -> if (recording.get()) queries += System.nanoTime() to sql },
                Executor(Runnable::run),
            )
            .build()
        try {
            val projection = database.libraryDao()
            val epoch = projection.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
            for (batch in 0 until 100) {
                projection.insertStaging((1..1_000).map { offset ->
                    val id = batch * 1_000L + offset
                    ReconcileStagingEntity(
                        runId = "catalog-read", volumeName = "external_primary", kind = MediaKind.IMAGE,
                        mediaStoreId = id, relativePath = "Pictures/Album${id % 2_000}/",
                        displayName = "$id.jpg", mimeType = "image/jpeg", width = 100, height = 100,
                        durationMillis = 0, timelineInstant = id * 1_000, dateAdded = id,
                        generationModified = 1, size = 1_000, candidateAccessEpoch = epoch,
                    )
                })
            }
            queries.clear()
            recording.set(true)
            val publicationStarted = System.nanoTime()
            assertTrue(projection.publishSnapshot("catalog-read", epoch, listOf(
                VolumeCheckpointEntity("external_primary", "v1", 1, true, ReconcileState.READY, epoch),
            )))
            val publicationMillis = (System.nanoTime() - publicationStarted) / 1_000_000.0
            recording.set(false)
            val publicationProfile = queries.zipWithNext { first, second ->
                "${(second.first - first.first) / 1_000_000.0}ms ${first.second.lineSequence().first()}"
            }
            val dao = database.albumDao()
            val reader = RoomAlbumReader(database, dao, Dispatchers.IO)
            val timings = buildList {
                repeat(4) { iteration ->
                    queries.clear()
                    recording.set(true)
                    var start = System.nanoTime()
                    val opened = requireNotNull(reader.openCatalog().getOrNull())
                    val openMillis = (System.nanoTime() - start) / 1_000_000.0
                    start = System.nanoTime()
                    val page = AlbumCatalogPagingSource(dao, requireNotNull(dao.presentationSnapshot()), opened.itemCount, opened.initialItems)
                        .load(PagingSource.LoadParams.Refresh(opened.resolvedTarget, 60, false))
                    val pageMillis = (System.nanoTime() - start) / 1_000_000.0
                    recording.set(false)
                    assertEquals(2_000, opened.itemCount)
                    assertEquals(60, opened.initialItems.size)
                    val values = (page as PagingSource.LoadResult.Page).data
                    assertEquals(60, values.size)
                    assertTrue(values.all { it.summary.itemCount == 50 })
                    assertEquals(100_000L, values.first().summary.cover.key.mediaStoreId)
                    assertTrue("queries=${queries.size}", queries.size <= 10)
                    add(
                        "iteration=$iteration openMs=$openMillis pageMs=$pageMillis " +
                            "totalMs=${openMillis + pageMillis} queryCount=${queries.size} " +
                            "materialized=${opened.initialItems.size}",
                    )
                }
                val revision = requireNotNull(dao.presentationSnapshot()).presentationRevision
                add("publicationMs=$publicationMillis profile=$publicationProfile")
                val plan = queryPlan(database, com.mudlej.mjgallery.library.db.AlbumSql.CATALOG_START, revision)
                assertTrue(plan.toString(), plan.any { it.contains("index_album_aggregate_catalog_order") })
                assertTrue(plan.toString(), plan.none { it.contains("TEMP B-TREE") || it.contains("SCAN c") })
                val exactPlan = queryPlan(database, com.mudlej.mjgallery.library.db.AlbumSql.CATALOG_EXACT, revision)
                assertTrue(exactPlan.toString(), exactPlan.any { it.contains("sqlite_autoindex_album_aggregate_1") })
                add("catalogPagePlan=$plan")
            }
            val output = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            if (output != null) {
                File(output).apply { mkdirs() }.resolve("album-catalog-read.txt")
                    .writeText(timings.joinToString("\n"))
            }
        } finally {
            database.close()
        }
    }

    private fun queryPlan(database: LibraryDatabase, sql: String, revision: Long): List<String> {
        val explained = sql
            .replace(":expectedRevision", revision.toString())
            .replace(":limit", "60")
            .replace(":volumeName", "'external_primary'")
            .replace(":relativePath", "'Pictures/Album0/'")
        return database.query("EXPLAIN QUERY PLAN $explained", emptyArray()).use { cursor ->
            buildList {
                val detail = cursor.getColumnIndexOrThrow("detail")
                while (cursor.moveToNext()) add(cursor.getString(detail))
            }
        }
    }
}
