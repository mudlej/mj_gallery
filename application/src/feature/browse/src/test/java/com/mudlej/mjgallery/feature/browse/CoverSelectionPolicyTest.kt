package com.mudlej.mjgallery.feature.browse

import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.CoverPosition
import com.mudlej.mjgallery.library.CoverReadFailure
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.media.PreviewEvent
import com.mudlej.mjgallery.media.PreviewStatus
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class CoverSelectionPolicyTest {
    @Test
    fun `replacement keeps displayed cover but authority change removes it and rejects old verification`() {
        val shown = fallback()
        val replacing = shown.updateCover(2, 10, tile(50), null)
        assertEquals(tile(2), replacing.shown)
        assertEquals(tile(50), replacing.pending)
        val previousVerification = checkNotNull(replacing.verification)
        val changed = replacing.updateCover(3, 10, tile(50), LibraryVisibility(2, emptyMap()))
        assertNull(changed.shown)
        assertEquals(tile(50), changed.pending)
        assertEquals(changed, changed.coverVerified(previousVerification, null.right()))
    }

    @Test
    fun `access loss pauses the replacement and resumes with a fresh retry budget`() {
        val replacing = fallback().updateCover(2, 10, tile(50), null)
        val stalled = replacing.coverPreviewCompleted(tile(50), event(tile(50), PreviewStatus.UNAVAILABLE, 2))
        assertEquals(tile(2), stalled.shown)
        assertNull(stalled.pending)
        assertFalse(stalled.exhausted)
        assertEquals(0, stalled.retriesLeft)
        val resumed = stalled.stopCover().updateCover(2, 10, tile(50), null)
        assertEquals(tile(2), resumed.shown)
        assertEquals(tile(50), resumed.pending)
        assertEquals(2, resumed.retriesLeft)
    }

    @Test
    fun `interrupted search resumes the same bounded probe and ignores the retired result`() {
        val searching = initial().coverPreviewCompleted(tile(1), event(tile(1), PreviewStatus.UNREADABLE))
        val oldRead = checkNotNull(searching.candidateRequest)
        val stopped = searching.stopCover()
        assertNull(stopped.candidateRequest)
        assertEquals(stopped, stopped.coverCandidateRead(oldRead, tile(999).right()))
        val resumed = stopped.updateCover(1, 10, tile(1), null)
        val newRead = checkNotNull(resumed.candidateRequest)
        assertEquals(oldRead.position, newRead.position)
        assertEquals(searching.pass, resumed.pass)
        assertEquals(resumed, resumed.coverCandidateRead(oldRead, tile(999).right()))
        assertEquals(tile(2), resumed.coverCandidateRead(newRead, tile(2).right()).pending)
    }

    @Test
    fun `a newer publication fences an in-flight candidate result`() {
        val searching = initial().coverPreviewCompleted(tile(1), event(tile(1), PreviewStatus.UNREADABLE))
        val oldRead = checkNotNull(searching.candidateRequest)
        val revised = searching.updateCover(2, 10, tile(1), null)
        assertEquals(revised, revised.coverCandidateRead(oldRead, tile(2).right()))
        assertEquals(2L, revised.candidateRequest?.revision)
    }

    @Test
    fun `temporary preview failures share two retries and never exceed twelve source attempts`() {
        var state = CoverSelectionState().updateCover(1, 10000, tile(1), null)
        val probes = mutableListOf<Long>()
        while (!state.exhausted) {
            val pending = checkNotNull(state.pending)
            probes += pending.key.mediaStoreId
            state = state.coverPreviewCompleted(pending, event(pending, PreviewStatus.TEMPORARY, 1))
            val read = state.candidateRequest ?: break
            val next = when (val position = read.position) {
                is CoverPosition.Newest -> tile(position.rank.toLong())
                CoverPosition.Oldest -> tile(10000)
                else -> error("Unexpected probe")
            }
            state = state.coverCandidateRead(read, next.right())
        }
        assertEquals(coverProbeRanks(10000).map(Int::toLong), probes)
        assertEquals(12, state.pass.attempts)
        assertEquals(0, state.retriesLeft)
        assertTrue(state.exhausted)
        assertNull(state.candidateRequest)
        assertTrue(state.updateCover(2, 10000, tile(1), null).exhausted)
    }

    @Test
    fun `repeated source identity consumes bounded reads without another preview attempt`() {
        var state = initial().coverPreviewCompleted(tile(1), event(tile(1), PreviewStatus.UNREADABLE))
        var reads = 0
        while (state.candidateRequest != null) {
            val read = checkNotNull(state.candidateRequest)
            state = state.coverCandidateRead(read, tile(1).right())
            reads++
        }
        assertEquals(5, reads)
        assertTrue(state.exhausted)
        assertNull(state.pending)
    }

    @Test
    fun `stale search failure waits for a publication without exhausting the pass`() {
        val searching = initial().coverPreviewCompleted(tile(1), event(tile(1), PreviewStatus.UNREADABLE))
        val waiting = searching.coverCandidateRead(checkNotNull(searching.candidateRequest), CoverReadFailure.STALE.left())
        assertFalse(waiting.exhausted)
        assertNull(waiting.pending)
        assertNull(waiting.candidateRequest)
        assertEquals(waiting, waiting.updateCover(1, 10, tile(1), null))
        val restarted = waiting.updateCover(2, 10, tile(1), null)
        assertEquals(tile(1), restarted.pending)
        assertEquals(2, restarted.retriesLeft)
    }

    @Test
    fun `unknown membership preserves displayed fallback and verified removal restarts from primary`() {
        val shown = fallback()
        val verification = checkNotNull(shown.verification)
        val unknown = shown.coverVerified(verification, CoverReadFailure.STALE.left())
        assertEquals(tile(2), unknown.shown)
        assertNull(unknown.verification)
        val revised = unknown.updateCover(2, 10, tile(1), null)
        val removed = revised.coverVerified(checkNotNull(revised.verification), null.right())
        assertNull(removed.shown)
        assertEquals(tile(1), removed.pending)
    }

    @Test
    fun `preview result for an old source version cannot replace the cover`() {
        val current = initial()
        val stale = tile(1).copy(generationModified = 0)
        assertEquals(current, current.coverPreviewCompleted(stale, event(stale, PreviewStatus.SUCCESS)))
        assertEquals(current, current.coverPreviewCompleted(tile(1), event(stale, PreviewStatus.SUCCESS)))
    }

    private fun initial() = CoverSelectionState().updateCover(1, 10, tile(1), null)
    private fun fallback(): CoverSelectionState {
        val searching = initial().coverPreviewCompleted(tile(1), event(tile(1), PreviewStatus.UNREADABLE))
        return searching.coverCandidateRead(checkNotNull(searching.candidateRequest), tile(2).right())
            .coverPreviewCompleted(tile(2), event(tile(2), PreviewStatus.SUCCESS))
    }
    private fun event(tile: MediaTile, status: PreviewStatus, retries: Int = 0) =
        PreviewEvent(tile.toPreviewSource(64).identity, status, retries)
    private fun tile(id: Long) = MediaTile(
        requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        "$id.jpg", "image/jpeg", 100, 100, 0, 100000 - id, 1, 1, 100,
    )
}
