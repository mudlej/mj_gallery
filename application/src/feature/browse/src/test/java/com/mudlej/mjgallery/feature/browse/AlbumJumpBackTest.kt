package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.AlbumLastVisited
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class AlbumJumpBackTest {
    companion object {
        init {
            System.setProperty("kotlinx.coroutines.fast.service.loader", "false")
        }
    }

    private val album = AlbumId("external_primary", "Pictures/Trip/")
    private val position = TimelinePosition(5_000, 7, key(42), 10, "b")

    @Test fun `an item off screen is offered once`() = runBlocking {
        val store = FakeStore(mapOf(album to position))
        val model = AlbumJumpBackViewModel(store, SavedStateHandle())
        model.attached()
        assertEquals(position, model.offer(album) { false })
        assertNull(model.offer(album) { false })
        assertEquals(1, store.finds)
    }

    @Test fun `a turned-off offer never asks the store or the screen and uses up the open`() = runBlocking {
        val store = FakeStore(mapOf(album to position))
        val model = AlbumJumpBackViewModel(store, SavedStateHandle())
        model.attached()
        assertNull(model.offer(album, enabled = false) { error("not asked") })
        assertNull(model.offer(album, enabled = true) { false })
        assertEquals(0, store.finds)
    }

    @Test fun `a visit recorded while the offer is off is offered once it is on`() = runBlocking {
        val store = FakeStore(emptyMap())
        val off = AlbumJumpBackViewModel(store, SavedStateHandle())
        off.attached()
        assertNull(off.offer(album, enabled = false) { false })
        off.returned(album, request(MediaCollectionMembership.Album(album), position))
        val on = AlbumJumpBackViewModel(FakeStore(store.recorded.toMap()), SavedStateHandle())
        on.attached()
        assertEquals(position, on.offer(album, enabled = true) { false })
    }

    @Test fun `an item already on screen is not offered`() = runBlocking {
        val model = AlbumJumpBackViewModel(FakeStore(mapOf(album to position)), SavedStateHandle())
        model.attached()
        var asked: MediaKey? = null
        assertNull(model.offer(album) { asked = it; true })
        assertEquals(position.key, asked)
    }

    @Test fun `a gone or hidden item is not offered and the screen is never asked`() = runBlocking {
        val model = AlbumJumpBackViewModel(FakeStore(emptyMap()), SavedStateHandle())
        model.attached()
        assertNull(model.offer(album) { error("not asked") })
    }

    @Test fun `an open restored from saved state never asks the store`() = runBlocking {
        val saved = SavedStateHandle()
        AlbumJumpBackViewModel(FakeStore(emptyMap()), saved)
        val store = FakeStore(mapOf(album to position))
        val restored = AlbumJumpBackViewModel(store, saved)
        restored.attached()
        assertNull(restored.offer(album) { false })
        assertEquals(0, store.finds)
    }

    @Test fun `a recreated route before the check never offers`() = runBlocking {
        val store = FakeStore(mapOf(album to position))
        val model = AlbumJumpBackViewModel(store, SavedStateHandle())
        model.attached()
        model.attached()
        assertNull(model.offer(album) { false })
        assertEquals(0, store.finds)
    }

    @Test fun `a return from the viewer records the album item and never offers`() = runBlocking {
        val store = FakeStore(mapOf(album to position))
        val model = AlbumJumpBackViewModel(store, SavedStateHandle())
        model.attached()
        val viewed = TimelinePosition(9_000, 8, key(7))
        model.returned(album, request(MediaCollectionMembership.Album(album), viewed))
        assertNull(model.offer(album) { false })
        assertEquals(listOf(album to viewed), store.recorded)
    }

    @Test fun `a recorded visit completes when the album closes mid-write`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val store = FakeStore(emptyMap(), gate)
        val model = AlbumJumpBackViewModel(store, SavedStateHandle())
        model.attached()
        model.returned(album, request(MediaCollectionMembership.Album(album), position))
        model.viewModelScope.cancel()
        gate.complete(Unit)
        assertEquals(listOf(album to position), store.recorded)
    }

    @Test fun `a return from the viewer while checking the screen cancels the offer`() = runBlocking {
        val store = FakeStore(mapOf(album to position))
        val model = AlbumJumpBackViewModel(store, SavedStateHandle())
        model.attached()
        assertNull(model.offer(album) { model.returned(album, request(MediaCollectionMembership.Album(album), position)); false })
    }

    @Test fun `returns from hidden, another album or another surface record nothing`() = runBlocking {
        val store = FakeStore(emptyMap())
        val model = AlbumJumpBackViewModel(store, SavedStateHandle())
        model.returned(album, request(MediaCollectionMembership.Hidden(album), position))
        model.returned(album, request(MediaCollectionMembership.Hidden(), position))
        model.returned(album, request(MediaCollectionMembership.Album(AlbumId("external_primary", "DCIM/")), position))
        model.returned(album, request(MediaCollectionMembership.Timeline, position))
        assertEquals(emptyList<Pair<AlbumId, TimelinePosition>>(), store.recorded)
    }

    @Test fun `yes opens the album at the item through the viewer return path`() {
        val query = TimelineQuery(TimelineDirection.OLDEST_FIRST, "UTC", MediaSortField.NAME)
        val request = albumJumpBackRequest(album, query, position)
        assertEquals(MediaCollection(MediaCollectionMembership.Album(album), TimelineDirection.OLDEST_FIRST, MediaSortField.NAME),
            request.collection)
        assertEquals(position, request.position)
    }

    private fun request(membership: MediaCollectionMembership, at: TimelinePosition) =
        ViewerReturnRequest("r", MediaCollection(membership), at)

    private fun key(id: Long) = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())

    private class FakeStore(
        private val items: Map<AlbumId, TimelinePosition>,
        private val gate: CompletableDeferred<Unit>? = null,
    ) : AlbumLastVisited {
        val recorded = mutableListOf<Pair<AlbumId, TimelinePosition>>()
        var finds = 0

        override suspend fun record(album: AlbumId, position: TimelinePosition) {
            gate?.await()
            recorded += album to position
        }
        override suspend fun find(album: AlbumId): TimelinePosition? { finds++; return items[album] }
    }
}
