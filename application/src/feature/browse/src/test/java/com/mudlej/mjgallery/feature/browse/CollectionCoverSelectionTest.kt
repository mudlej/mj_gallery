package com.mudlej.mjgallery.feature.browse

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.library.*
import com.mudlej.mjgallery.media.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CollectionCoverSelectionTest {
    @Test fun `retired reader callback cannot replace a new primary after stop and resume`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val returned = CompletableDeferred<Unit>()
        val delayed = object : CoverReader {
            override suspend fun candidate(collection: CoverCollection, revision: Long, position: CoverPosition):
                Either<CoverReadFailure, MediaTile?> {
                started.complete(Unit)
                try {
                    release.await()
                } catch (_: CancellationException) {
                    withContext(NonCancellable) { release.await() }
                }
                returned.complete(Unit)
                return tile(2).right()
            }
        }
        val choice = CollectionCoverSelection(album, delayed, this)
        choice.start(); choice.update(1, 10, tile(1))
        choice.completed(tile(1), event(tile(1), PreviewStatus.UNREADABLE))
        withTimeout(2000) { started.await() }
        choice.stop()
        choice.start(); choice.update(2, 10, tile(50), LibraryVisibility(2, emptyMap()))
        release.complete(Unit)
        withTimeout(2000) { returned.await() }
        assertEquals(tile(50), choice.state.value.pending)
        assertNull(choice.state.value.shown)
        choice.stop()
    }

    @Test fun `sampling tries five newest then exponential jumps and an indexed tail`() {
        assertEquals(listOf(1, 2, 3, 4, 5, 10, 20, 40, 80, 160, 320, 10000), coverProbeRanks(10000))
        assertEquals(listOf(1, 2, 3, 4, 5, 6), coverProbeRanks(6))
        assertEquals(listOf(1), coverProbeRanks(1))
        assertTrue(coverProbeRanks(0).isEmpty())
    }

    @Test fun `bounded unreadable sampling ends with the collection glyph until the primary changes`() = runBlocking {
        val seen = mutableListOf<Long>()
        val choice = CollectionCoverSelection(album, reader(), this)
        choice.start(); choice.update(1, 10000, tile(1))
        for (rank in coverProbeRanks(10000)) {
            val source = awaitState(choice) { it.pending?.key?.mediaStoreId == rank.toLong() }.pending!!
            seen += source.key.mediaStoreId
            choice.completed(source, event(source, PreviewStatus.UNREADABLE))
        }
        awaitState(choice) { it.exhausted && it.pending == null && it.shown == null }
        assertEquals(12, seen.size)
        choice.update(2, 10000, tile(1))
        settle()
        assertTrue(choice.state.value.exhausted, "An unrelated publication does not repeat a failed pass")
        choice.stop(); choice.start(); choice.update(2, 10000, tile(1))
        settle()
        assertTrue(choice.state.value.exhausted)
        choice.update(3, 10001, tile(20000))
        val restarted = choice.state.value
        assertFalse(restarted.exhausted)
        assertEquals(tile(20000).key, restarted.pending?.key)
        choice.stop()
    }

    @Test fun `a publication during loading never turns a decoded cover into a failure`() = runBlocking {
        val choice = CollectionCoverSelection(album, reader(exact = { CoverReadFailure.STALE.left() }), this)
        choice.start(); choice.update(1, 10, tile(1))
        assertTrue(choice.state.value.initialized)
        assertEquals(tile(1).key, choice.state.value.pending?.key)
        choice.update(2, 10, tile(1))
        choice.completed(tile(1), event(tile(1), PreviewStatus.UNREADABLE))
        val fallback = awaitState(choice) { it.pending?.key?.mediaStoreId == 2L }.pending!!
        choice.update(3, 10, tile(1))
        settle()
        choice.completed(fallback, event(fallback, PreviewStatus.SUCCESS))
        assertEquals(fallback.key, choice.state.value.shown?.key, "Success is shown without another membership read")
        settle()
        choice.update(4, 10, tile(1))
        settle()
        val state = choice.state.value
        assertEquals(fallback.key, state.shown?.key, "A stale revalidation keeps the displayed cover")
        assertFalse(state.exhausted)
        choice.stop()
    }

    @Test fun `a definite non-member cover is replaced from the collection primary`() = runBlocking {
        var member = true
        val choice = CollectionCoverSelection(album, reader(exact = { (if (member) tile(it) else null).right() }), this)
        choice.start(); choice.update(1, 10, tile(1))
        choice.completed(tile(1), event(tile(1), PreviewStatus.UNREADABLE))
        val fallback = awaitState(choice) { it.pending?.key?.mediaStoreId == 2L }.pending!!
        choice.completed(fallback, event(fallback, PreviewStatus.SUCCESS))
        settle()
        assertEquals(fallback.key, choice.state.value.shown?.key)
        member = false
        choice.update(2, 10, tile(1))
        val replaced = awaitState(choice) { it.shown == null }
        assertEquals(tile(1).key, replaced.pending?.key)
        choice.stop()
    }

    @Test fun `a temporarily unreadable cover falls back and access loss recovers on restart or publication`() = runBlocking {
        val choice = CollectionCoverSelection(album, reader(), this)
        choice.start(); choice.update(1, 10, tile(1))
        choice.completed(tile(1), event(tile(1), PreviewStatus.TEMPORARY))
        val fallback = awaitState(choice) { it.pending?.key?.mediaStoreId == 2L }.pending!!
        choice.completed(fallback, event(fallback, PreviewStatus.SUCCESS))
        assertEquals(fallback.key, choice.state.value.shown?.key)
        choice.update(2, 10, tile(20000))
        choice.completed(tile(20000), event(tile(20000), PreviewStatus.UNAVAILABLE))
        assertEquals(fallback.key, choice.state.value.shown?.key, "Access failure of a replacement keeps the drawn cover")
        choice.update(3, 10, tile(1))
        assertEquals(tile(1).key, choice.state.value.pending?.key)
        choice.completed(tile(1), event(tile(1), PreviewStatus.SUCCESS))
        choice.update(4, 10, tile(1), LibraryVisibility(2, emptyMap()))
        choice.completed(tile(1), event(tile(1), PreviewStatus.UNAVAILABLE))
        choice.state.value.let { assertTrue(it.pending == null && it.shown == null && !it.exhausted) }
        choice.stop(); choice.start(); choice.update(4, 10, tile(1), LibraryVisibility(2, emptyMap()))
        assertEquals(tile(1).key, choice.state.value.pending?.key)
        choice.completed(tile(1), event(tile(1), PreviewStatus.UNAVAILABLE))
        assertNull(choice.state.value.pending)
        choice.update(5, 10, tile(1), LibraryVisibility(2, emptyMap()))
        assertEquals(tile(1).key, choice.state.value.pending?.key)
        choice.stop()
    }

    @Test fun `a stale read during fallback search waits for the next revision instead of exhausting`() = runBlocking {
        val choice = CollectionCoverSelection(album, reader(newest = { CoverReadFailure.STALE.left() }), this)
        choice.start(); choice.update(1, 10, tile(1))
        choice.completed(tile(1), event(tile(1), PreviewStatus.UNREADABLE))
        settle()
        choice.state.value.let { assertTrue(it.pending == null && !it.exhausted) }
        choice.update(2, 10, tile(1))
        assertEquals(tile(1).key, choice.state.value.pending?.key)
        choice.stop()
    }

    @Test fun `nearby rows preserve mixed sizes and warm farther loaded items only at small size`() {
        val cells = (1..30).map { PreviewCell("$it", tile(it.toLong()).toPreviewSource(if (it == 2) 64 else 384), it == 2) }
        val forward = selectViewportPrefetchSources(nearbyViewportCandidates(cells, 0..0, 3, true), nearUnits = 9)
        assertEquals((2L..30L).toList(), forward.map { it.key.mediaStoreId })
        assertEquals(listOf(64) + List(6) { 384 }, forward.take(7).map { it.actualEdgePx })
        assertTrue(forward.drop(7).all { it.actualEdgePx == FAR_PREVIEW_EDGE_PX })
        val backward = selectViewportPrefetchSources(nearbyViewportCandidates(cells, 29..29, 3, false), nearUnits = 9)
        assertEquals((29L downTo 1L).toList(), backward.map { it.key.mediaStoreId })
        assertTrue(backward.take(9).all { it.actualEdgePx == 384 })
        assertTrue(backward.drop(9).all { it.actualEdgePx <= FAR_PREVIEW_EDGE_PX })
        assertTrue(nearbyViewportCandidates(cells, 29..29, 3, true).isEmpty())
    }

    @Test fun `covers keep their grid size beyond the first page`() {
        val covers = (1..6).map { ViewportPrefetchCandidate(tile(it.toLong()).toPreviewSource(384, cover = true)) }
        assertTrue(selectViewportPrefetchSources(covers, nearUnits = 2).all { it.actualEdgePx == 384 })
    }

    @Test fun `startup warm-up runs albums then folders then the Timeline, each from its far end`() {
        val albums = (1L..3L).map { tile(it).toPreviewSource(384, cover = true) }
        val folders = (11L..12L).map { tile(it).toPreviewSource(168, cover = true) }
        val timeline = (21L..22L).map { tile(it).toPreviewSource(256) }
        assertEquals(listOf(3L, 2L, 1L, 12L, 11L, 22L, 21L),
            startupWarmupOrder(albums, folders, timeline).map { it.key.mediaStoreId })
        val many = (1L..PREVIEW_VIEWPORT_MAX_CANDIDATES.toLong()).map { tile(it).toPreviewSource(384, cover = true) }
        val capped = startupWarmupOrder(many, folders, timeline)
        assertEquals(PREVIEW_VIEWPORT_MAX_CANDIDATES, capped.size)
        assertEquals((PREVIEW_VIEWPORT_MAX_CANDIDATES - 4).toLong(), capped.first().key.mediaStoreId)
        assertEquals(listOf(12L, 11L, 22L, 21L), capped.takeLast(4).map { it.key.mediaStoreId })
    }

    @Test fun `indexed neighbors use the remaining full-page space after collection headers`() {
        val candidates = listOf(
            ViewportPrefetchCandidate(null, units = 3),
            ViewportPrefetchCandidate(tile(1).toPreviewSource(384)),
            ViewportPrefetchCandidate(tile(2).toPreviewSource(384)),
            ViewportPrefetchCandidate(null, units = 3),
            ViewportPrefetchCandidate(tile(3).toPreviewSource(384)),
            ViewportPrefetchCandidate(tile(4).toPreviewSource(384)),
        )
        val selected = selectViewportPrefetchSources(candidates, nearUnits = 7)
        assertEquals(listOf(384, 384, FAR_PREVIEW_EDGE_PX, FAR_PREVIEW_EDGE_PX), selected.map { it.actualEdgePx })
        assertEquals(PREVIEW_VIEWPORT_MAX_CANDIDATES, selectViewportPrefetchSources(
            List(PREVIEW_VIEWPORT_MAX_CANDIDATES + 1) { ViewportPrefetchCandidate(tile((it + 1).toLong()).toPreviewSource(384)) },
            nearUnits = 0).size)
    }

    private val album = CoverCollection.Album(AlbumId("external_primary", "Pictures/"))

    private fun reader(
        newest: (Int) -> Either<CoverReadFailure, MediaTile?> = { tile(it.toLong()).right() },
        exact: (Long) -> Either<CoverReadFailure, MediaTile?> = { tile(it).right() },
    ) = object : CoverReader {
        override suspend fun candidate(collection: CoverCollection, revision: Long, position: CoverPosition) = when (position) {
            is CoverPosition.Newest -> newest(position.rank)
            CoverPosition.Oldest -> tile(10000).right()
            is CoverPosition.After -> tile(position.position.key.mediaStoreId + 1).right()
            is CoverPosition.Exact -> exact(position.key.mediaStoreId)
        }
    }

    private suspend fun awaitState(choice: CollectionCoverSelection, predicate: (CoverSelectionState) -> Boolean) =
        withTimeout(2000) { choice.state.first(predicate) }

    private suspend fun settle() = repeat(5) { yield() }

    private fun event(tile: MediaTile, status: PreviewStatus) = PreviewEvent(tile.toPreviewSource(64).identity, status, 0)

    private fun tile(id: Long) = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!,
        "$id.jpg", "image/jpeg", 100, 100, 0, 100000 - id, 1, 1, 100)
}
