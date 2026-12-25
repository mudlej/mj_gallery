package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaReadContext
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TrashPosition
import com.mudlej.mjgallery.domain.media.TrashSortField
import com.mudlej.mjgallery.domain.media.toTrashPosition
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.MediaSelectionReader
import com.mudlej.mjgallery.library.MediaSelectionScope
import com.mudlej.mjgallery.library.MutationAction
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.TrashDay
import com.mudlej.mjgallery.library.TrashItem
import com.mudlej.mjgallery.library.TrashReader
import com.mudlej.mjgallery.library.TrashSnapshot
import com.mudlej.mjgallery.library.ViewerWindow
import com.mudlej.mjgallery.library.contains
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.PreferenceFailureCode
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.PreferenceUpdateFailure
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrashPageTest {
    companion object { init { System.setProperty("kotlinx.coroutines.fast.service.loader", "false") } }

    @Test fun `date taken groups by local capture day and the other orders show one plain grid`() {
        val day = 86_400_000L
        val rows = listOf(item(1, taken = 3 * day + 5), item(2, taken = 3 * day), item(3, taken = 2 * day + day - 1))
        val taken = trashGridEntries(rows, ZoneId.of("Pacific/Kiritimati"), TrashSortField.DATE_TAKEN)
        assertEquals(listOf(LocalDate.ofEpochDay(3), LocalDate.ofEpochDay(2)), taken.filterIsInstance<TrashGridEntry.Header>().map { it.day })
        for (field in listOf(TrashSortField.EXPIRING, TrashSortField.SIZE, TrashSortField.NAME)) {
            val entries = trashGridEntries(rows, ZoneId.of("UTC"), field)
            assertTrue(entries.none { it is TrashGridEntry.Header }, field.name)
            assertEquals(listOf(0, 1, 2), entries.map { (it as TrashGridEntry.Media).sourceIndex })
        }
    }

    @Test fun `a day toggle covers exactly the rows of its section`() {
        val zone = ZoneId.of("Asia/Riyadh")
        val start = Instant.parse("2026-09-26T21:00:00Z").toEpochMilli()
        val deleted = trashDay(TrashSortField.DATE_DELETED, LocalDate.of(2026, 9, 27), zone)
        assertEquals(TrashDay(TrashSortField.DATE_DELETED, start, start + 86_400_000L), deleted)
        for (millis in listOf(start, start + 86_399_999L, start - 1, start + 86_400_000L)) {
            val position = TrashPosition(millis, key(1))
            assertEquals(trashSectionDay(position, TrashSortField.DATE_DELETED, zone) == LocalDate.of(2026, 9, 27),
                deleted.contains(position), "$millis")
        }
        val unknown = trashDay(TrashSortField.DATE_DELETED, null, zone)
        assertTrue(unknown.contains(TrashPosition(null, key(1))))
        assertFalse(unknown.contains(TrashPosition(5, key(1))))
        val taken = trashDay(TrashSortField.DATE_TAKEN, LocalDate.ofEpochDay(3), zone)
        assertTrue(taken.contains(TrashPosition(null, key(1), timelineInstant = 3 * 86_400_000L)))
        assertFalse(taken.contains(TrashPosition(null, key(1), timelineInstant = 4 * 86_400_000L)))
    }

    @Test fun `retention chips turn urgent at three days or fewer and when expired`() {
        assertFalse(trashRetention(null, 0).urgent)
        assertTrue(trashRetention(0, 0).urgent)
        assertTrue(trashRetention(3_600, 0).urgent)
        assertTrue(trashRetention(3 * 86_400L, 0).urgent)
        assertFalse(trashRetention(3 * 86_400L + 1, 0).urgent)
        assertEquals(TrashRetention(TrashRetention.Unit.DAYS, 29), trashRetention(29 * 86_400L - 10, 0))
        assertEquals(TrashRetention(TrashRetention.Unit.HOURS, 5), trashRetention(5 * 3_600L - 30, 0))
    }

    @Test fun `the trash order opens from the stored choice and a choice is written before it is shown`() = runBlocking {
        val store = TrashStore(TrashSortField.SIZE, TimelineDirection.OLDEST_FIRST)
        val reader = Reader(listOf(item(1), item(2)))
        val model = model(reader, store)
        assertEquals(TrashSortField.SIZE to TimelineDirection.OLDEST_FIRST, model.presentation.value.let { it.field to it.direction })
        assertEquals(listOf(TrashSortField.SIZE to TimelineDirection.OLDEST_FIRST), reader.pagedOrders)

        model.sort(TrashSortField.NAME, TimelineDirection.NEWEST_FIRST)
        assertEquals(listOf(TrashSortField.NAME to TimelineDirection.NEWEST_FIRST), store.writes)
        assertEquals(TrashSortField.NAME to TimelineDirection.NEWEST_FIRST, model.presentation.value.let { it.field to it.direction })
        assertEquals(TrashSortField.NAME to TimelineDirection.NEWEST_FIRST, reader.pagedOrders.last())
        assertNull(model.presentation.value.anchor)

        model.sort(TrashSortField.NAME, TimelineDirection.NEWEST_FIRST)
        assertEquals(1, store.writes.size)
        model.viewModelScope.cancel()
    }

    @Test fun `an order chosen before the field is stored keeps the new field`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val store = TrashStore(gate = gate)
        val model = model(Reader(listOf(item(1))), store)
        model.sort(TrashSortField.NAME, TimelineDirection.NEWEST_FIRST)
        model.sort(null, TimelineDirection.OLDEST_FIRST)
        assertEquals(TrashSortField.DATE_DELETED, model.presentation.value.field)
        gate.complete(Unit)
        assertEquals(listOf(TrashSortField.NAME to TimelineDirection.NEWEST_FIRST, TrashSortField.NAME to TimelineDirection.OLDEST_FIRST),
            store.writes)
        assertEquals(TrashSortField.NAME to TimelineDirection.OLDEST_FIRST, model.presentation.value.let { it.field to it.direction })
        model.viewModelScope.cancel()
    }

    @Test fun `a failed write still changes this screen's order`() = runBlocking {
        val store = TrashStore(failing = true)
        val reader = Reader(listOf(item(1)))
        val model = model(reader, store)
        model.sort(TrashSortField.EXPIRING, TimelineDirection.NEWEST_FIRST)
        assertEquals(TrashSortField.EXPIRING, model.presentation.value.field)
        store.state.value = PreferenceLoadState.Ready(AppPreferences(confirmTrash = false))
        assertEquals(TrashSortField.EXPIRING, model.presentation.value.field)
        model.viewModelScope.cancel()
    }

    @Test fun `the order waits for stored preferences before reading trash`() = runBlocking {
        val store = TrashStore()
        store.state.value = PreferenceLoadState.Loading
        val reader = Reader(listOf(item(1)))
        val model = model(reader, store)
        assertTrue(reader.pagedOrders.isEmpty())
        store.state.value = PreferenceLoadState.Ready(AppPreferences(trashSortField = TrashSortField.DATE_TAKEN))
        assertEquals(listOf(TrashSortField.DATE_TAKEN to TimelineDirection.NEWEST_FIRST), reader.pagedOrders)
        model.viewModelScope.cancel()
    }

    @Test fun `empty trash permanently deletes everything in view or only the search matches`() = runBlocking {
        val reader = Reader(listOf(item(1, name = "beach.jpg"), item(2, name = "cat.jpg"), item(3, name = "beach 2.jpg")))
        val model = model(reader, TrashStore())
        val requests = mutableListOf<Pair<MutationAction, List<Long>>>()
        val record: (MutationAction, List<MediaTile>) -> Unit = { action, tiles -> requests += action to tiles.map { it.key.mediaStoreId } }
        model.emptyTrash(record)
        model.search("beach")
        model.emptyTrash(record)
        model.search("nothing")
        model.emptyTrash(record)
        assertEquals(listOf(MutationAction.PERMANENT_DELETE to listOf(1L, 2L, 3L), MutationAction.PERMANENT_DELETE to listOf(1L, 3L)),
            requests)
        assertEquals("nothing", reader.tileQueries.last().first)
        model.viewModelScope.cancel()
    }

    @Test fun `select all and day toggles add every item and remove only that day`() = runBlocking {
        val tiles = (1L..5L).map { item(it).media }
        val selection = MediaSelectionViewModel(SelectionReader(tiles))
        val scope = MediaSelectionScope.Trash()
        selection.ensureScope(scope)
        selection.select(tiles.take(2), scope)
        assertEquals(setOf(1L, 2L), selection.state.value.items.keys.map { it.mediaStoreId }.toSet())
        selection.select(tiles, scope)
        assertEquals(5, selection.state.value.items.size)
        assertTrue(selection.state.value.verified)
        selection.deselect(tiles.take(3).map { it.key }, scope)
        assertEquals(setOf(4L, 5L), selection.state.value.items.keys.map { it.mediaStoreId }.toSet())
        selection.select(tiles, MediaSelectionScope.Trash("other"))
        assertEquals(2, selection.state.value.items.size)
        selection.deselect(tiles.map { it.key }, scope)
        assertFalse(selection.state.value.active)
        selection.viewModelScope.cancel()
    }

    @Test fun `day reads use the current query`() = runBlocking {
        val reader = Reader(listOf(item(1, name = "a.jpg"), item(2, name = "b.jpg")))
        val model = model(reader, TrashStore())
        model.search("a")
        val day = TrashDay(TrashSortField.DATE_DELETED, null, null)
        assertEquals(listOf(1L), model.tiles(day)!!.map { it.key.mediaStoreId })
        assertEquals("a" to day, reader.tileQueries.last().let { it.first to it.second })
        model.viewModelScope.cancel()
    }

    private fun model(reader: TrashReader, store: PreferenceStore) =
        TrashViewModel(reader, SavedStateHandle(), store, MutableStateFlow<LibraryState>(LibraryState.Bootstrapping), {}, {})

    private fun key(id: Long) = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())

    private fun item(id: Long, taken: Long = 100, name: String = "$id.jpg"): TrashItem {
        val tile = MediaTile(key(id), name, "image/jpeg", 20, 20, 0, taken, 100, 1, 100 * id, readContext = MediaReadContext.TRASH)
        return TrashItem(tile.copy(trashPosition = tile.toTrashPosition(null, null)), null, null)
    }

    private class TrashStore(
        field: TrashSortField = TrashSortField.DATE_DELETED,
        direction: TimelineDirection = TimelineDirection.NEWEST_FIRST,
        private val failing: Boolean = false,
        private val gate: CompletableDeferred<Unit>? = null,
        private val base: ConfirmStore = ConfirmStore(),
    ) : PreferenceStore by base {
        override val state = MutableStateFlow<PreferenceLoadState>(
            PreferenceLoadState.Ready(AppPreferences(trashSortField = field, trashSortDirection = direction)))
        val writes = mutableListOf<Pair<TrashSortField, TimelineDirection>>()
        override suspend fun updateTrashSort(field: TrashSortField, direction: TimelineDirection): Either<PreferenceUpdateFailure, Unit> {
            gate?.await()
            writes += field to direction
            if (failing) return PreferenceUpdateFailure(PreferenceFailureCode.WRITE_REJECTED,
                requireNotNull(com.mudlej.mjgallery.domain.diagnostics.DiagnosticId.create("trash-test").getOrNull())).left()
            state.value = PreferenceLoadState.Ready(AppPreferences(trashSortField = field, trashSortDirection = direction))
            return Unit.right()
        }
    }

    private class Reader(private val items: List<TrashItem>) : TrashReader {
        val pagedOrders = mutableListOf<Pair<TrashSortField, TimelineDirection>>()
        val tileQueries = mutableListOf<Triple<String, TrashDay?, TrashSortField>>()
        private fun matching(query: String) = items.filter { query.isBlank() || it.media.displayName.contains(query) }
        override fun observe(query: String): Flow<Either<TimelineReaderFailure, TrashSnapshot>> =
            flowOf(TrashSnapshot(true, matching(query).size, false).right())
        override fun paging(query: String, field: TrashSortField, direction: TimelineDirection, anchor: TrashPosition?):
            Flow<PagingData<TrashItem>> {
            pagedOrders += field to direction
            return flowOf(PagingData.from(matching(query)))
        }
        override suspend fun window(query: String, field: TrashSortField, direction: TimelineDirection, anchor: TrashPosition) =
            ViewerWindow(emptyList(), null, emptyList(), 0, 0, 0).right()
        override suspend fun exact(key: MediaKey) = items.firstOrNull { it.media.key == key }.right()
        override suspend fun ordinal(query: String, field: TrashSortField, direction: TimelineDirection, anchor: TrashPosition) = 0.right()
        override suspend fun tiles(query: String, field: TrashSortField, direction: TimelineDirection, day: TrashDay?):
            Either<TimelineReaderFailure, List<MediaTile>> {
            tileQueries += Triple(query, day, field)
            return matching(query).map { it.media }.filter { tile -> day == null || day.contains(tile.trashPosition!!) }.right()
        }
        override suspend fun count(query: String, day: TrashDay) = matching(query).count { day.contains(it.media.trashPosition!!) }.right()
    }

    private class SelectionReader(private val tiles: List<MediaTile>) : MediaSelectionReader {
        override fun observe(scope: MediaSelectionScope, keys: Set<MediaKey>) =
            flowOf(tiles.filter { it.key in keys }.right<List<MediaTile>>())
    }
}
