package com.mudlej.mjgallery.library

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.left
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FavoritesStoryReaderTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val fixture = TimelineReaderRoomFixture()
    private val database = fixture.database
    private val reader = RoomFavoritesStoryReader(database)
    private val favorites = RoomFavorites(database, context, IGNORED_DIAGNOSTICS,
        FavoriteStore { keys, _ -> keys.map { StoredFavorite(it.volumeName, it.kind, it.mediaStoreId, 0, 0) } })
    private val rows = (1L..60L).map(::row)

    @After fun close() = fixture.close()

    @Test fun membersAreTheActiveVisibleFavoritesOldestFirst(): Unit = runBlocking {
        fixture.publish(rows + row(61).copy(isTrashed = true) + row(62).copy(isPending = true))
        RoomHiddenMedia(database) {}.hide(listOf(key(3), key(6)))
        RoomHiddenMedia(database) {}.hideAlbum(AlbumId(PRIMARY, PRIVATE))
        val expected = rows.filter { it.isFavorite && it.mediaStoreId != 3L && it.mediaStoreId != 6L &&
            !(it.volumeName == PRIMARY && it.relativePath == PRIVATE) }
            .sortedWith(timelineOrder).reversed().map { key(it.mediaStoreId) }

        val opened = reader.observeStory(null).first().getOrNull()!!
        assertEquals(expected, opened.members!!.keys)
        assertEquals(expected.first(), opened.current?.key)
        assertEquals(expected.drop(1).take(12), opened.after.map { it.key })
        assertEquals(0 to expected.size, opened.ordinal to opened.count)
        assertEquals(expected.first(), reader.first().getOrNull()?.key)

        val anchor = expected[20]
        val middle = reader.observeStory(position(anchor.mediaStoreId), opened.members).first().getOrNull()!!
        assertEquals(expected.subList(8, 20), middle.before.map { it.key })
        assertEquals(anchor, middle.current?.key)
        assertEquals(expected.subList(21, 33), middle.after.map { it.key })
        assertEquals(20 to expected.size, middle.ordinal to middle.count)
    }

    @Test fun membershipIsFixedAndAnUnfavoritedOrTrashedItemLeaves(): Unit = runBlocking {
        fixture.publish(rows)
        val members = reader.observeStory(null).first().getOrNull()!!.members!!
        val anchor = members.keys[10]
        val newcomer = rows.first { !it.isFavorite }.mediaStoreId

        val first = CompletableDeferred<MemoryStoryWindow>()
        val updated = async(Dispatchers.Default) {
            reader.observeStory(position(anchor.mediaStoreId), members).onEach { it.getOrNull()?.let(first::complete) }
                .first { it.getOrNull()?.current == null }.getOrNull()!!
        }
        val opened = withTimeout(10_000) { first.await() }
        assertEquals(10 to members.keys.size, opened.ordinal to opened.count)

        favorites.applied(listOf(key(newcomer)), true)
        val kept = reader.observeStory(position(anchor.mediaStoreId), members).first().getOrNull()!!
        assertEquals(opened.ordinal to opened.count, kept.ordinal to kept.count)
        assertEquals(members, kept.members)
        assertEquals(members.keys.size + 1, reader.observeStory(null).first().getOrNull()!!.count)

        favorites.applied(listOf(anchor), false)
        val removed = withTimeout(10_000) { updated.await() }
        assertNull(removed.current)
        assertEquals(10 to members.keys.size - 1, removed.ordinal to removed.count)
        assertEquals(members.keys.subList(11, 23), removed.after.map { it.key })

        val trashed = members.keys[11].mediaStoreId
        fixture.publish(rows.map {
            when (it.mediaStoreId) {
                trashed -> it.copy(isTrashed = true)
                anchor.mediaStoreId -> it.copy(isFavorite = false)
                newcomer -> it.copy(isFavorite = true)
                else -> it
            }
        })
        val afterTrash = reader.observeStory(position(anchor.mediaStoreId), members).first().getOrNull()!!
        assertEquals(10 to members.keys.size - 2, afterTrash.ordinal to afterTrash.count)
        assertEquals(members.keys[12], afterTrash.after.first().key)
    }

    @Test fun aRestoredStoryWhoseSavedFavoriteLeftStartsFromTheOldest(): Unit = runBlocking {
        fixture.publish(rows)
        val members = reader.observeStory(null).first().getOrNull()!!.members!!
        val anchor = members.keys[10]
        favorites.applied(listOf(anchor), false)
        val expected = members.keys.filterNot { it == anchor }
        val restored = reader.observeStory(position(anchor.mediaStoreId)).first().getOrNull()!!
        assertEquals(expected.first(), restored.current?.key)
        assertTrue(restored.before.isEmpty())
        assertEquals(expected.drop(1).take(12), restored.after.map { it.key })
        assertEquals(0 to expected.size, restored.ordinal to restored.count)
    }

    @Test fun anUnreadyLibraryReadsNothing(): Unit = runBlocking {
        assertEquals(TimelineReaderFailure.NOT_READY.left(), reader.observeStory(null).first())
        assertEquals(TimelineReaderFailure.NOT_READY.left(), reader.first())
    }

    private fun position(id: Long) = row(id).let { TimelinePosition(it.timelineInstant, it.dateAdded, key(id)) }
    private fun key(id: Long) = row(id).let { requireNotNull(MediaKey.create(it.volumeName, it.kind, id).getOrNull()) }

    private fun row(id: Long) = ReconcileStagingEntity(
        runId = "favorites-story", volumeName = if (id % 4 == 0L) CARD else PRIMARY,
        kind = if ((id / 2) % 2 == 0L) MediaKind.IMAGE else MediaKind.VIDEO, mediaStoreId = id,
        relativePath = PATHS[((id / 5) % PATHS.size).toInt()], displayName = "$id.jpg",
        mimeType = "image/jpeg", width = 1, height = 1, durationMillis = 0, timelineInstant = (id / 3) * 3_600_000L,
        dateAdded = (id / 6) * 100L, generationModified = 1, size = id, candidateAccessEpoch = 0,
        isFavorite = id % 5 != 0L,
    )

    private val timelineOrder = compareByDescending<ReconcileStagingEntity> { it.timelineInstant }.thenByDescending { it.dateAdded }
        .thenBy { it.volumeName }.thenBy { it.kind.name }.thenByDescending { it.mediaStoreId }

    private companion object {
        const val PRIMARY = "external_primary"
        const val CARD = "card"
        const val PRIVATE = "Pictures/Private/"
        val PATHS = listOf("DCIM/Camera/", PRIVATE, "Pictures/Trips/")
    }
}
