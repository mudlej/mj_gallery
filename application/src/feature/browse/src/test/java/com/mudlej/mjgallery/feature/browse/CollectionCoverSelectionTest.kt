package com.mudlej.mjgallery.feature.browse

import arrow.core.right
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.library.*
import com.mudlej.mjgallery.media.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CollectionCoverSelectionTest {
    @Test fun `sampling tries five newest then exponential jumps and an indexed tail`() {
        assertEquals(listOf(1, 2, 3, 4, 5, 10, 20, 40, 80, 160, 320, 10000), coverProbeRanks(10000))
        assertEquals(listOf(1, 2, 3, 4, 5, 6), coverProbeRanks(6))
        assertEquals(listOf(1), coverProbeRanks(1))
        assertTrue(coverProbeRanks(0).isEmpty())
    }

    @Test fun `bounded failures stop and explicit retry visits skipped gaps without restarting`() = runBlocking {
        val seen = mutableListOf<Long>()
        val reader = object : CoverReader {
            override suspend fun candidate(collection: CoverCollection, revision: Long, position: CoverPosition) = when (position) {
                is CoverPosition.Newest -> tile(position.rank.toLong())
                CoverPosition.Oldest -> tile(10000)
                is CoverPosition.After -> tile(position.position.key.mediaStoreId + 1)
                is CoverPosition.Exact -> tile(position.key.mediaStoreId)
            }.right()
        }
        val choice = CollectionCoverSelection(CoverCollection.Album(AlbumId("external_primary", "Pictures/")), reader, this)
        choice.start(); choice.update(1, 10000, tile(1))
        for (rank in coverProbeRanks(10000)) {
            val state = withTimeout(2000) { choice.state.first { it.pending?.key?.mediaStoreId == rank.toLong() } }
            val source = state.pending!!
            seen += source.key.mediaStoreId
            choice.completed(source, PreviewEvent(source.toPreviewSource(64).identity, PreviewStatus.UNREADABLE, 0))
        }
        withTimeout(2000) { choice.state.first { it.failed } }
        choice.stop(); choice.start(); choice.update(2, 10000, tile(1))
        assertTrue(choice.state.value.failed)
        choice.retry()
        val next = withTimeout(2000) { choice.state.first { it.pending?.key?.mediaStoreId == 6L } }.pending!!
        choice.completed(next, PreviewEvent(next.toPreviewSource(64).identity, PreviewStatus.SUCCESS, 0))
        withTimeout(2000) { choice.state.first { it.shown?.key == next.key && it.pending == null } }
        choice.update(3, 10000, tile(1))
        assertEquals(next.key, choice.state.value.shown?.key)
        choice.stop()
        assertEquals(12, seen.size)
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

    private fun tile(id: Long) = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!,
        "$id.jpg", "image/jpeg", 100, 100, 0, 100000 - id, 1, 1, 100)
}
