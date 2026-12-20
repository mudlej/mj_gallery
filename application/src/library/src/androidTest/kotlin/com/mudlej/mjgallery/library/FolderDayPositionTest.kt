package com.mudlej.mjgallery.library

import androidx.paging.PagingSource
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.library.db.COLLECTION_PROJECTION_CALLBACK
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FolderDayPositionTest {
    @Test fun pagesOpenedInsideALongDayKnowWhereEachPhotoSitsInItsDay() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), LibraryDatabase::class.java)
            .addCallback(COLLECTION_PROJECTION_CALLBACK).build()
        try {
            publish(db)
            for (field in MediaSortField.entries) for (direction in TimelineDirection.entries) {
                val query = FolderQuery(FolderId("external_primary", "Pictures/"), "en", "UTC", direction = direction, field = field)
                val listing = FolderListing(db, db.albumDao().presentationSnapshot()!!, query).apply { prepare() }
                val source = FolderPagingSource(listing, emptyList(), Dispatchers.IO)
                val all = walk(source, null)
                val expected = expectedPositions(all, field.grouped)
                assertEquals(DAYS.sum(), all.size)
                for (start in listOf(45, 200, 289, 330)) {
                    val pages = walk(source, all[start])
                    assertEquals("$field $direction from $start", expected, pages.map { (it.entry as FolderEntry.Media).dayPosition })
                }
            }
        } finally { db.close() }
    }

    private fun expectedPositions(all: List<FolderPageItem>, grouped: Boolean): List<Int> {
        val items = all.map { (it.entry as FolderEntry.Media).item }
        if (!grouped) return items.indices.toList()
        var position = 0
        return items.mapIndexed { index, item ->
            position = if (index > 0 && items[index - 1].epochDay == item.epochDay) position + 1 else 0
            position
        }
    }

    private suspend fun walk(source: FolderPagingSource, anchor: FolderPageItem?): List<FolderPageItem> {
        val window = source.load(PagingSource.LoadParams.Refresh(anchor, 60, false)) as PagingSource.LoadResult.Page
        val items = window.data.toMutableList()
        var next = window.nextKey
        while (next != null) {
            val page = source.load(PagingSource.LoadParams.Append(next, 60, false)) as PagingSource.LoadResult.Page
            items += page.data
            next = page.nextKey
        }
        var previous = window.prevKey
        while (previous != null) {
            val page = source.load(PagingSource.LoadParams.Prepend(previous, 60, false)) as PagingSource.LoadResult.Page
            items.addAll(0, page.data)
            previous = page.prevKey
        }
        return items
    }

    private suspend fun publish(db: LibraryDatabase) {
        val dao = db.libraryDao()
        val epoch = dao.beginScopeReplacement(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL))
        var id = 0L
        val rows = DAYS.flatMapIndexed { day, size ->
            List(size) { index ->
                id++
                ReconcileStagingEntity(
                    runId = "days", volumeName = "external_primary", kind = MediaKind.IMAGE, mediaStoreId = id,
                    relativePath = "Pictures/", displayName = "${(id * 7_919) % 1_000}-$id.jpg", mimeType = "image/jpeg",
                    width = 32, height = 32, durationMillis = 0,
                    timelineInstant = FIRST_DAY_MILLIS + day * DAY_MILLIS + index * 1_000L + index % 3,
                    dateAdded = (FIRST_DAY_MILLIS + day * DAY_MILLIS) / 1_000 + index * 2L, generationModified = 1,
                    size = 128 + (id * 31) % 97, candidateAccessEpoch = epoch,
                )
            }
        }
        dao.insertStaging(rows)
        assertTrue(dao.publishSnapshot("days", epoch,
            listOf(VolumeCheckpointEntity("external_primary", "v1", 1, true, ReconcileState.READY, epoch))))
    }

    private companion object {
        val DAYS = listOf(37, 301, 3, 59)
        const val DAY_MILLIS = 86_400_000L
        const val FIRST_DAY_MILLIS = 1_700_000_000_000L / DAY_MILLIS * DAY_MILLIS
    }
}
