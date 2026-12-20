package com.mudlej.mjgallery.library

import androidx.paging.PagingSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TrashSortField
import com.mudlej.mjgallery.domain.media.localCaptureEpochDay
import com.mudlej.mjgallery.domain.media.mediaNameSortKey
import com.mudlej.mjgallery.domain.media.searchFold
import com.mudlej.mjgallery.domain.media.trashPositionComparator
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import java.time.Instant
import java.time.ZoneId
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TrashOrderTest {
    private val fixture = TimelineReaderRoomFixture()
    private val reader = RoomTrashReader(fixture.database)
    @After fun close() = fixture.close()

    @Test fun everyOrderPagesCountsAndOpensTheViewerExactlyLikeItsComparator() = runBlocking {
        fixture.publish((1L..45L).map(::row))
        for (query in listOf("", "img")) for (field in TrashSortField.entries) for (direction in TimelineDirection.entries) {
            val label = "$field $direction '$query'"
            val shown = pages(query, field, direction)
            val expected = shown.sortedWith(compareBy(trashPositionComparator(field, direction)) { it.media.trashPosition!! })
            assertEquals(label, expected.map { it.media.key }, shown.map { it.media.key })
            assertEquals(label, reader.observe(query).first().getOrNull()!!.count, shown.size)
            shown.forEachIndexed { index, item ->
                assertEquals("$label at $index", index, reader.ordinal(query, field, direction, item.media.trashPosition!!).getOrNull())
            }
            val middle = shown[shown.size / 2]
            val window = reader.window(query, field, direction, middle.media.trashPosition!!).getOrNull()!!
            assertEquals(label, shown.size / 2, window.ordinal)
            assertEquals(label, middle.media.key, window.current!!.key)
            assertEquals(label, shown.drop(shown.size / 2 + 1).take(12).map { it.media.key }, window.after.map { it.key })
            assertEquals(label, shown.map { it.media.key }, reader.tiles(query, field, direction).getOrNull()!!.map { it.key })
        }
    }

    @Test fun dayReadsReturnEveryRowOfTheirSection() = runBlocking {
        fixture.publish((1L..45L).map(::row))
        val zone = ZoneId.of("Asia/Riyadh")
        val all = pages("", TrashSortField.DATE_DELETED, TimelineDirection.NEWEST_FIRST)
        val deletedDays = all.map { item -> item.trashedAtMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } }.distinct()
        assertTrue(deletedDays.contains(null) && deletedDays.size > 2)
        for (day in deletedDays) {
            val span = if (day == null) TrashDay(TrashSortField.DATE_DELETED, null, null) else TrashDay(TrashSortField.DATE_DELETED,
                day.atStartOfDay(zone).toInstant().toEpochMilli(), day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli())
            val expected = all.filter { item -> item.trashedAtMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } == day }
            assertEquals("$day", expected.map { it.media.key }.toSet(),
                reader.tiles("", TrashSortField.DATE_DELETED, TimelineDirection.NEWEST_FIRST, span).getOrNull()!!.map { it.key }.toSet())
            assertEquals("$day", expected.size, reader.count("", span).getOrNull())
            assertTrue(expected.all { span.contains(it.media.trashPosition!!) })
        }
        for (epochDay in all.map { localCaptureEpochDay(it.media.timelineInstant) }.distinct()) {
            val span = TrashDay(TrashSortField.DATE_TAKEN, epochDay * DAY, (epochDay + 1) * DAY)
            val expected = all.filter { localCaptureEpochDay(it.media.timelineInstant) == epochDay }.map { it.media.key }.toSet()
            assertEquals(expected, reader.tiles("", TrashSortField.DATE_TAKEN, TimelineDirection.OLDEST_FIRST, span).getOrNull()!!
                .map { it.key }.toSet())
            assertEquals(expected.size, reader.count("", span).getOrNull())
        }
    }

    @Test fun summaryCountsSizeAndSoonestExpiryOfTheShownRowsOnly() = runBlocking {
        val rows = (1L..45L).map(::row)
        fixture.publish(rows)
        val all = reader.observe().first().getOrNull()!!
        assertEquals(45, all.count)
        assertEquals(rows.sumOf { it.size }, all.totalSize)
        assertEquals(rows.mapNotNull { it.expiresAtSeconds }.min(), all.soonestExpirySeconds)
        val matches = rows.filter { it.displayName.lowercase().contains("img") }
        val searched = reader.observe("img").first().getOrNull()!!
        assertEquals(matches.size, searched.count)
        assertEquals(matches.sumOf { it.size }, searched.totalSize)
        assertEquals(matches.mapNotNull { it.expiresAtSeconds }.minOrNull(), searched.soonestExpirySeconds)
    }

    @Test fun selectionReadsThousandsOfTrashKeysInBatchesAndKeepsTheSearch() = runBlocking {
        val rows = (1L..2_100L).map { id -> row(id).copy(kind = if (id % 2 == 0L) MediaKind.VIDEO else MediaKind.IMAGE) }
        fixture.publish(rows)
        val keys = rows.map { requireNotNull(MediaKey.create(it.volumeName, it.kind, it.mediaStoreId).getOrNull()) }.toSet() +
            requireNotNull(MediaKey.create(PRIMARY, MediaKind.IMAGE, 99_999).getOrNull())
        val selection = RoomMediaSelectionReader(fixture.database)
        val read = selection.observe(MediaSelectionScope.Trash(), keys).first().getOrNull()!!
        assertEquals(2_100, read.size)
        val searched = selection.observe(MediaSelectionScope.Trash("b.jpg"), keys).first().getOrNull()!!
        assertEquals(read.filter { it.displayName == "b.jpg" }.map { it.key }.toSet(), searched.map { it.key }.toSet())
        assertTrue(searched.isNotEmpty())
    }

    @Test fun aPageLoadedAfterTheTrashShrankAsksForANewGenerationInsteadOfRepeatingRows() = runBlocking {
        fixture.publish((1L..45L).map(::row))
        val source = TrashPagingSource(fixture.database, "", TrashSortField.DATE_DELETED, TimelineDirection.NEWEST_FIRST)
        val first = source.load(PagingSource.LoadParams.Refresh(30, 10, false)) as PagingSource.LoadResult.Page
        assertEquals(30, first.itemsBefore)
        fixture.publish((1L..20L).map(::row))
        assertTrue(source.load(PagingSource.LoadParams.Append(first.nextKey!!, 10, false)) is PagingSource.LoadResult.Invalid)
        assertTrue(source.load(PagingSource.LoadParams.Prepend(first.prevKey!!, 10, false)) is PagingSource.LoadResult.Invalid)
        val fresh = TrashPagingSource(fixture.database, "", TrashSortField.DATE_DELETED, TimelineDirection.NEWEST_FIRST)
        val refreshed = fresh.load(PagingSource.LoadParams.Refresh(30, 10, false)) as PagingSource.LoadResult.Page
        assertEquals(19, refreshed.itemsBefore)
        assertEquals(null, refreshed.nextKey)
    }

    private suspend fun pages(query: String, field: TrashSortField, direction: TimelineDirection): List<TrashItem> {
        val shown = mutableListOf<TrashItem>()
        var key: Int? = null
        do {
            val source = TrashPagingSource(fixture.database, query, field, direction)
            val params: PagingSource.LoadParams<Int> = if (key == null) PagingSource.LoadParams.Refresh(null, 7, false)
                else PagingSource.LoadParams.Append(key, 7, false)
            val page = source.load(params) as PagingSource.LoadResult.Page
            source.invalidate()
            shown += page.data
            key = page.nextKey
        } while (key != null)
        return shown
    }

    private fun row(id: Long): ReconcileStagingEntity {
        val name = NAMES[(id % NAMES.size).toInt()]
        return fixture.staged(if (id % 7 == 0L) CARD else PRIMARY, if (id % 3 == 0L) MediaKind.VIDEO else MediaKind.IMAGE, id,
            (id % 5) * DAY + 1_000 + (if (id % 11 == 0L) DAY * 3 else 0), id).copy(
            isTrashed = true,
            trashedAtMillis = if (id % 5 == 0L) null else 1_700_000_000_000L + (id % 4) * DAY + (id % 2) * 79_200_000L,
            expiresAtSeconds = if (id % 6 == 0L) null else 1_800_000_000L + (id % 3) * 3_600L,
            size = (id % 4) * 1_000L,
            displayName = name,
            displayNameSearch = searchFold(name),
            nameSortKey = mediaNameSortKey(name),
        )
    }

    private companion object {
        const val PRIMARY = "external_primary"
        const val CARD = "1234-5678"
        const val DAY = 86_400_000L
        val NAMES = listOf("img10.jpg", "IMG2.jpg", "b.jpg", "Ärger.jpg", "img2.jpg", "صورة 3.jpg")
    }
}
