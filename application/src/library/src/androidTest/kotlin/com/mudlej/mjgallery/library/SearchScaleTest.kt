package com.mudlej.mjgallery.library

import android.content.Context
import android.util.Log
import androidx.paging.PagingSource
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.searchFold
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import com.mudlej.mjgallery.library.db.ReconcileState
import com.mudlej.mjgallery.library.db.VolumeCheckpointEntity
import com.mudlej.mjgallery.library.db.buildLibraryDatabase
import com.mudlej.mjgallery.library.db.publishMissingFolderSortKeys
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SearchScaleTest {
    private val context get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "search-scale.db"

    @After fun delete() { context.deleteDatabase(name) }

    @Test fun everySearchReadStaysFastAtAHundredThousandItems(): Unit = runBlocking {
        context.deleteDatabase(name)
        val database = buildLibraryDatabase(context, name)
        try {
            val rows = seed(database)
            val reader = RoomSearchReader(database)
            val report = StringBuilder()
            val medians = LinkedHashMap<String, Long>()
            for ((label, query) in QUERIES) {
                val folded = searchFold(query)
                val expected = rows.count { searchFold(it.displayName).contains(folded) && it.shown }
                val revision = database.timelineDao().presentationSnapshot()!!.presentationRevision
                val all = SearchRows(database.searchDao(), revision, folded)
                assertEquals(label, expected, all.count())
                val middle = if (expected == 0) rows[rows.size / 2].position
                    else all.start(expected / 2 + 1).last().position
                medians += time("$label count", report) { assertEquals(label, expected, reader.observe(query).first().getOrNull()!!.count) }
                medians += time("$label firstPage", report) {
                    val page = SearchPagingSource(database, query).load(PagingSource.LoadParams.Refresh(null, 60, false))
                    assertEquals(label, minOf(60, expected), (page as PagingSource.LoadResult.Page).data.size)
                }
                medians += time("$label continuation", report) {
                    val page = SearchPagingSource(database, query).load(PagingSource.LoadParams.Append(middle, 60, false))
                    assertTrue(label, (page as PagingSource.LoadResult.Page).data.size <= 60)
                }
                medians += time("$label window", report) {
                    val window = reader.window(query, middle).getOrNull()!!
                    assertEquals(label, expected, window.count)
                }
            }
            val collections = reader.collections().first().getOrNull()!!
            assertEquals(ALBUMS - HIDDEN_ALBUMS.size, collections.albums.size)
            medians += time("collections", report) { reader.collections().first().getOrNull()!! }
            Log.i(TAG, "rows=${rows.size} albums=${collections.albums.size} folders=${collections.folders.size}\n$report")
            for ((label, median) in medians) assertTrue("$label median $median ms\n$report", median < LIMIT_MILLIS)
        } finally { database.close() }
    }

    private suspend fun time(label: String, report: StringBuilder, block: suspend () -> Unit): Pair<String, Long> {
        block()
        val runs = (1..RUNS).map {
            val start = System.nanoTime()
            block()
            (System.nanoTime() - start) / 1_000_000.0
        }.sorted()
        report.append("%-22s median %6.1f ms  max %6.1f ms%n".format(label, runs[RUNS / 2], runs.last()))
        return label to runs[RUNS / 2].toLong()
    }

    private suspend fun seed(database: LibraryDatabase): List<SeededRow> {
        val publication = database.libraryDao()
        val epoch = publication.beginScopeReplacement(FULL_ACCESS)
        val rows = (1..ITEMS).map(::seeded)
        rows.chunked(5_000).forEach { chunk -> publication.insertStaging(chunk.map { it.staged.copy(candidateAccessEpoch = epoch) }) }
        assertTrue(publication.publishSnapshot("scale", epoch,
            listOf(VolumeCheckpointEntity(VOLUME, "v1", 1, true, ReconcileState.READY, epoch))))
        publication.publishMissingFolderSortKeys()
        val hidden = RoomHiddenMedia(database) {}
        HIDDEN_ALBUMS.forEach { assertTrue(hidden.hideAlbum(AlbumId(VOLUME, it)) > 0) }
        val loose = rows.filter { it.staged.relativePath !in HIDDEN_ALBUMS }.filterIndexed { index, _ -> index % 450 == 7 }.take(200)
        assertEquals(200, hidden.hide(loose.map { it.key }))
        val hiddenIds = loose.mapTo(HashSet()) { it.key.mediaStoreId }
        return rows.map { it.copy(shown = it.key.mediaStoreId !in hiddenIds && it.staged.relativePath !in HIDDEN_ALBUMS) }
    }

    private fun seeded(index: Int): SeededRow {
        val instant = START + index * (TEN_YEARS / ITEMS) + (index * 7_919L) % 3_600_000L
        val stamp = Instant.ofEpochMilli(instant).atOffset(ZoneOffset.UTC)
        val (name, path) = when (index % 20) {
            in 0..7 -> "IMG_${stamp.format(COMPACT)}.jpg" to "DCIM/Camera/"
            8, 9, 10 -> "Screenshot_${stamp.format(DASHED)}.png" to "Pictures/Screenshots/"
            11, 12, 13, 14 -> "IMG-${stamp.format(DAY)}-WA${"%04d".format(index % 10_000)}.jpg" to WHATSAPP
            15, 16 -> "VID_${stamp.format(COMPACT)}.mp4" to "DCIM/Camera/"
            17 -> listOf("صورة العائلة $index.jpg", "رحلة إلى مكة $index.jpg", "عيد ميلاد $index.jpg")[index % 3] to trip(index)
            18 -> listOf("Été à Nice $index.jpg", "café crème $index.jpg", "Ölüdeniz $index.jpg")[index % 3] to trip(index)
            else -> "DSC_${"%05d".format(index)}.JPG" to trip(index)
        }
        val video = name.endsWith(".mp4")
        val kind = if (video) MediaKind.VIDEO else MediaKind.IMAGE
        val staged = ReconcileStagingEntity(runId = "scale", volumeName = VOLUME, kind = kind, mediaStoreId = index.toLong(),
            relativePath = path, displayName = name, mimeType = if (video) "video/mp4" else "image/jpeg", width = 4_000,
            height = 3_000, durationMillis = if (video) 12_000 else 0, timelineInstant = instant, dateAdded = instant / 1_000 + 60,
            generationModified = 1, size = 2_000_000L + index, candidateAccessEpoch = 0)
        val key = requireNotNull(MediaKey.create(VOLUME, kind, index.toLong()).getOrNull())
        return SeededRow(staged, key, TimelinePosition(instant, staged.dateAdded, key), true)
    }

    private fun trip(index: Int) = "Pictures/Trips/Trip ${index % (ALBUMS - 3)}/"

    private data class SeededRow(val staged: ReconcileStagingEntity, val key: MediaKey, val position: TimelinePosition,
        val shown: Boolean) {
        val displayName get() = staged.displayName
    }

    private companion object {
        const val TAG = "MJSearchScale"
        const val VOLUME = "external_primary"
        const val WHATSAPP = "Android/media/com.whatsapp/WhatsApp/Media/WhatsApp Images/"
        const val ITEMS = 100_000
        const val ALBUMS = 2_000
        const val RUNS = 9
        const val LIMIT_MILLIS = 100L
        const val START = 1_420_070_400_000L
        const val TEN_YEARS = 315_576_000_000L
        val HIDDEN_ALBUMS = listOf("Pictures/Trips/Trip 12/", "Pictures/Trips/Trip 345/")
        val COMPACT: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
        val DASHED: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd-HH-mm-ss")
        val DAY: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")
        val QUERIES = listOf("dense" to ".jpg", "medium" to "2023", "sparse" to "20190214", "none" to "zqxj", "arabic" to "رحلة")
    }
}
