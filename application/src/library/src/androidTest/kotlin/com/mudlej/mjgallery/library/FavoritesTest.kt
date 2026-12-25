package com.mudlej.mjgallery.library

import android.content.Context
import androidx.paging.PagingSource
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.PinScope
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.db.ReconcileStagingEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FavoritesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val fixture = TimelineReaderRoomFixture()
    private val database = fixture.database
    private val favorites = RoomFavorites(database, context, IGNORED_DIAGNOSTICS,
        FavoriteStore { keys, _ -> keys.map { StoredFavorite(it.volumeName, it.kind, it.mediaStoreId, 0, 0) } })
    private val rows = (1L..150L).map(::row)
    private val inactive = listOf(row(151).copy(isTrashed = true), row(152).copy(isPending = true))
    private var hiddenIds = emptySet<Long>()
    private var hiddenAlbum = false
    private var videos = true
    private var cardMounted = true

    @After fun close() = fixture.close()

    @Test fun everyReadShowsOnlyActiveVisibleFavoritesInTimelineOrder(): Unit = runBlocking {
        fixture.publish(rows + inactive)
        assertEquals(rows.filter { it.isFavorite }.map { it.mediaStoreId }.toSet(), favoriteIds())
        assertEveryRead("all shown")
        hiddenIds = setOf(3L, 30L, 33L, 90L)
        assertEquals(hiddenIds.size, RoomHiddenMedia(database) {}.hide(hiddenIds.map(::key)))
        assertEveryRead("hidden items")
        assertTrue(RoomHiddenMedia(database) {}.hideAlbum(AlbumId(PRIMARY, PRIVATE)) > 0)
        hiddenAlbum = true
        assertEveryRead("hidden album")
        database.openHelper.writableDatabase.execSQL("UPDATE access_state SET videoGrant = 'DENIED'")
        videos = false
        assertEveryRead("videos denied")
        fixture.publication.gateMountedVolumes(setOf(PRIMARY))
        cardMounted = false
        assertEveryRead("card unmounted")
    }

    @Test fun keysetPagesFromAnyAnchorReproduceTheWholeOrder(): Unit = runBlocking {
        fixture.publish(rows)
        val expected = expected()
        assertTrue(expected.size > 20)
        for (size in listOf(1, 2, 7, 60)) {
            assertEquals("$size from start", expected, pages(null, size))
            for (anchor in listOf(expected[expected.size / 2], expected.first(), expected.last())) {
                assertEquals("$size from $anchor", expected, pages(position(anchor.mediaStoreId), size))
            }
            assertEquals("$size from a non-favorite", expected, pages(position(1), size))
        }
    }

    @Test fun appliedChangesAreObservedAndAmongReportsTheFlag(): Unit = runBlocking {
        fixture.publish(rows)
        val keys = rows.map { key(it.mediaStoreId) }
        assertEquals(expected().toSet(), favorites.favoritesAmong(keys))
        assertTrue(favorites.observeFavorite(key(3)).first())
        assertFalse(favorites.observeFavorite(key(1)).first())
        val count = favorites.observeCount().first()

        favorites.applied(listOf(key(1), key(2)), true)
        assertTrue(favorites.observeFavorite(key(1)).first())
        assertEquals(count + 2, favorites.observeCount().first())
        assertEquals(expected().toSet() + key(1) + key(2), favorites.favoritesAmong(keys))

        favorites.applied(listOf(key(1), key(2), key(3)), false)
        assertFalse(favorites.observeFavorite(key(3)).first())
        assertEquals(count - 1, favorites.observeCount().first())
        assertFalse(favorites.observeFavorite(key(9_999)).first())
        assertEquals(emptySet<MediaKey>(), favorites.favoritesAmong(emptyList()))
        favorites.applied(emptyList(), true)
    }

    @Test fun pinsDoNotReEmitButFavoriteChangesDo(): Unit = runBlocking {
        fixture.publish(rows)
        assertFalse(FAVORITE_TABLES.any { it.contains("pin") || it.contains("memory") || it.contains("album_") })
        val counts = mutableListOf<Int>()
        val newest = mutableListOf<List<MediaKey>>()
        val jobs = listOf(launch(Dispatchers.IO) { favorites.observeCount().collect { counts += it } },
            launch(Dispatchers.IO) { favorites.observeNewest(4).collect { newest += it.map { tile -> tile.key } } })
        try {
            awaitTrue { counts.size == 1 && newest.size == 1 }
            assertEquals(expected().take(4), newest.single())
            RoomPins(database).pin(PinScope.Timeline, listOf(key(3)))
            RoomPins(database).pinAlbum(AlbumId(PRIMARY, PRIVATE))
            withContext(Dispatchers.IO) { delay(300) }
            assertEquals(1, counts.size)
            assertEquals(1, newest.size)
            val first = rows.filter { it.mediaStoreId !in expected().map(MediaKey::mediaStoreId) }
                .sortedWith(timelineOrder).first()
            favorites.applied(listOf(key(first.mediaStoreId)), true)
            awaitTrue { counts.size == 2 && newest.size == 2 }
            assertEquals(counts[0] + 1, counts[1])
            assertEquals(expected().take(4), newest[1])
        } finally {
            jobs.forEach { it.cancel() }
        }
    }

    @Test fun aStaleRevisionReadsNothingAndAnEmptyRequestIsRefused(): Unit = runBlocking {
        fixture.publish(rows)
        val revision = fixture.timeline.presentationSnapshot()!!.presentationRevision
        assertTrue(FavoriteRows(database.favoritesDao(), revision).count() > 0)
        val stale = FavoriteRows(database.favoritesDao(), revision - 1)
        assertEquals(0, stale.count())
        assertTrue(stale.start(100).isEmpty())
        assertNull(stale.exact(key(3)))
        assertEquals(Either.Left(MutationFailure.EMPTY), favorites.request(emptyList(), true))
    }

    @Test fun theViewerAndTheSelectionReadTheSameFavorites(): Unit = runBlocking {
        fixture.publish(rows + inactive)
        val expected = expected()
        val anchor = position(expected[expected.size / 2].mediaStoreId)
        val reader = RoomViewerReader(database)
        val collection = MediaCollection(MediaCollectionMembership.Favorites)
        assertEquals(favorites.window(anchor).getOrNull(), reader.observe(collection, anchor).first().getOrNull())
        val all = rows.map { key(it.mediaStoreId) }.toSet()
        val selected = RoomMediaSelectionReader(database).observe(MediaSelectionScope.Favorites, all).first().getOrNull()!!
        assertEquals(expected.toSet(), selected.map { it.key }.toSet())

        favorites.applied(listOf(anchor.key), false)
        val after = reader.observe(collection, anchor).first().getOrNull()!!
        assertNull(after.current)
        assertEquals(anchor.key, after.left?.key)
        assertEquals(expected.size - 1, after.count)
        assertFalse(anchor.key in RoomMediaSelectionReader(database).observe(MediaSelectionScope.Favorites, all).first()
            .getOrNull()!!.map { it.key })

        RoomHiddenMedia(database) {}.hide(listOf(anchor.key))
        assertNull(reader.observe(collection, anchor).first().getOrNull()!!.left)
        for (row in inactive) assertNull(reader.observe(collection, position(row.mediaStoreId)).first().getOrNull()!!.left)
    }

    private suspend fun assertEveryRead(state: String) {
        val expected = expected()
        assertEquals(state, expected.size, favorites.observeCount().first())
        assertEquals(state, expected.take(5), favorites.observeNewest(5).first().map { it.key })
        assertEquals(state, expected, pages(null, 9))
        for (row in rows) {
            assertEquals("$state ${row.mediaStoreId}", key(row.mediaStoreId).takeIf { it in expected },
                favorites.exact(key(row.mediaStoreId)).getOrNull()?.key)
        }
        if (expected.isEmpty()) return
        val index = expected.size / 2
        val window = favorites.window(position(expected[index].mediaStoreId)).getOrNull()!!
        assertEquals(state, index, window.ordinal)
        assertEquals(state, expected.size, window.count)
        assertEquals(state, expected[index], window.current?.key)
        assertEquals(state, expected.subList((index - 12).coerceAtLeast(0), index), window.before.map { it.key })
        assertEquals(state, expected.drop(index + 1).take(12), window.after.map { it.key })
    }

    private suspend fun pages(anchor: TimelinePosition?, size: Int): List<MediaKey> {
        val source = FavoritesPagingSource(database)
        val first = source.load(PagingSource.LoadParams.Refresh(anchor, size, false)) as PagingSource.LoadResult.Page
        val result = ArrayList(first.data)
        var previous = first.prevKey
        while (previous != null) {
            val page = source.load(PagingSource.LoadParams.Prepend(previous, size, false)) as PagingSource.LoadResult.Page
            result.addAll(0, page.data)
            previous = page.prevKey
        }
        var next = first.nextKey
        while (next != null) {
            val page = source.load(PagingSource.LoadParams.Append(next, size, false)) as PagingSource.LoadResult.Page
            result.addAll(page.data)
            next = page.nextKey
        }
        return result.map { it.key }
    }

    private suspend fun awaitTrue(condition: () -> Boolean) = withContext(Dispatchers.IO) {
        withTimeout(5_000) { while (!condition()) delay(10) }
    }

    private fun expected(): List<MediaKey> {
        val favorite = favoriteIds()
        return rows.filter {
            it.mediaStoreId in favorite && it.mediaStoreId !in hiddenIds &&
                !(hiddenAlbum && it.volumeName == PRIMARY && it.relativePath == PRIVATE) &&
                (videos || it.kind == MediaKind.IMAGE) && (cardMounted || it.volumeName != CARD)
        }.sortedWith(timelineOrder).map { key(it.mediaStoreId) }
    }

    private fun favoriteIds(): Set<Long> =
        database.openHelper.readableDatabase.query("SELECT mediaStoreId FROM media_item WHERE isFavorite = 1").use {
            buildSet { while (it.moveToNext()) add(it.getLong(0)) }
        }

    private fun position(id: Long) = row(id).let { TimelinePosition(it.timelineInstant, it.dateAdded, key(id)) }
    private fun key(id: Long) = row(id).let { requireNotNull(MediaKey.create(it.volumeName, it.kind, id).getOrNull()) }

    private fun row(id: Long) = ReconcileStagingEntity(
        runId = "favorites", volumeName = if (id % 4 == 0L) CARD else PRIMARY,
        kind = if ((id / 2) % 2 == 0L) MediaKind.IMAGE else MediaKind.VIDEO, mediaStoreId = id,
        relativePath = PATHS[((id / 5) % PATHS.size).toInt()], displayName = "$id.jpg",
        mimeType = "image/jpeg", width = 1, height = 1, durationMillis = 0, timelineInstant = (id / 6) * 3_600_000L,
        dateAdded = (id / 12) * 100L, generationModified = 1, size = id, candidateAccessEpoch = 0,
        isFavorite = id % 3 == 0L || id > 150L,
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
