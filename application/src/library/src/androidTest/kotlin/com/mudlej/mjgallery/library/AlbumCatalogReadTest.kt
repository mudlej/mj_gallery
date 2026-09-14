package com.mudlej.mjgallery.library

import android.content.Context
import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import java.io.File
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
        val database = Room.inMemoryDatabaseBuilder(context, LibraryDatabase::class.java).build()
        try {
            val projection = database.libraryDao()
            val epoch = projection.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
            for (batch in 0 until 100) {
                projection.insertStaging((1..1_000).map { offset ->
                    val id = batch * 1_000L + offset
                    ReconcileStagingEntity(
                        runId = "catalog-read", volumeName = "external_primary", kind = MediaKind.IMAGE,
                        mediaStoreId = id, relativePath = "Pictures/Album${id % 200}/",
                        displayName = "$id.jpg", mimeType = "image/jpeg", width = 100, height = 100,
                        durationMillis = 0, timelineInstant = id * 1_000, dateAdded = id,
                        generationModified = 1, size = 1_000, candidateAccessEpoch = epoch,
                    )
                })
            }
            assertTrue(projection.publishSnapshot("catalog-read", epoch, listOf(
                VolumeCheckpointEntity("external_primary", "v1", 1, true, ReconcileState.READY, epoch),
            )))
            val dao = database.albumDao()
            val reader = RoomAlbumReader(database, dao, Dispatchers.IO)
            val timings = buildList {
                repeat(4) { iteration ->
                    var start = System.nanoTime()
                    val opened = requireNotNull(reader.openCatalog().getOrNull())
                    val openMillis = (System.nanoTime() - start) / 1_000_000.0
                    start = System.nanoTime()
                    val page = AlbumCatalogPagingSource(dao, requireNotNull(dao.presentationSnapshot()), opened.itemCount, opened.initialItems)
                        .load(PagingSource.LoadParams.Refresh(0, 60, false))
                    val pageMillis = (System.nanoTime() - start) / 1_000_000.0
                    assertEquals(200, opened.itemCount)
                    assertEquals(200, opened.albumIds.size)
                    assertEquals(60, opened.initialItems.size)
                    val values = (page as PagingSource.LoadResult.Page).data
                    assertEquals(60, values.size)
                    assertTrue(values.all { it.summary.itemCount == 500 })
                    assertEquals(100_000L, values.first().summary.cover.key.mediaStoreId)
                    add("iteration=$iteration openMs=$openMillis pageMs=$pageMillis totalMs=${openMillis + pageMillis}")
                }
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
}
