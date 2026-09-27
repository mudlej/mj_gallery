package com.mudlej.mjgallery.feature.browse

import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.CoverPosition
import com.mudlej.mjgallery.library.CoverReadFailure
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.media.PreviewEvent
import com.mudlej.mjgallery.media.PreviewStatus

internal fun coverProbeRanks(count: Int): List<Int> {
    if (count <= 0) return emptyList()
    return (listOf(1, 2, 3, 4, 5, 10, 20, 40, 80, 160, 320).map { it.coerceAtMost(count) } + count).distinct()
}

internal fun MediaTile.sameCoverSource(other: MediaTile) = key == other.key &&
    generationModified == other.generationModified && size == other.size

internal data class CoverInput(
    val revision: Long,
    val ranks: List<Int>,
    val primary: MediaTile,
    val authority: LibraryVisibility?,
)

internal data class CoverPass(
    val step: Int = 0,
    val attempts: Int = 1,
    val tried: Set<MediaKey> = emptySet(),
    val retriesLeft: Int = 2,
)

internal sealed interface CoverPhase {
    data object Uninitialized : CoverPhase
    data object Displayed : CoverPhase
    data class Loading(val tile: MediaTile, val followUp: Boolean = false) : CoverPhase
    data class Searching(val previous: Loading?) : CoverPhase
    data class Stalled(val loading: Loading) : CoverPhase
    data object WaitingForRevision : CoverPhase
    data object Exhausted : CoverPhase
}

internal data class CoverCandidateRequest(val epoch: Long, val revision: Long, val step: Int, val position: CoverPosition)
internal data class CoverVerificationRequest(val epoch: Long, val revision: Long, val tile: MediaTile)

internal data class CoverSelectionState(
    val shown: MediaTile? = null,
    val input: CoverInput? = null,
    val pass: CoverPass = CoverPass(),
    val phase: CoverPhase = CoverPhase.Uninitialized,
    val suspended: Boolean = false,
    val epoch: Long = 0,
    val verification: CoverVerificationRequest? = null,
) {
    private val loading get() = when (val current = phase) {
        is CoverPhase.Loading -> current
        is CoverPhase.Searching -> current.previous
        else -> null
    }
    val pending get() = loading?.tile
    val followUp get() = loading?.followUp == true
    val exhausted get() = phase == CoverPhase.Exhausted
    val initialized get() = phase != CoverPhase.Uninitialized
    val retriesLeft get() = pass.retriesLeft

    val candidateRequest: CoverCandidateRequest? get() {
        if (suspended || phase !is CoverPhase.Searching) return null
        val current = checkNotNull(input)
        val step = pass.step + 1
        val rank = current.ranks.getOrNull(step) ?: return null
        val position = if (step == current.ranks.lastIndex) CoverPosition.Oldest else CoverPosition.Newest(rank)
        return CoverCandidateRequest(epoch, current.revision, step, position)
    }
}

internal fun CoverSelectionState.updateCover(
    revision: Long,
    count: Int,
    primary: MediaTile,
    authority: LibraryVisibility?,
): CoverSelectionState {
    val nextInput = CoverInput(revision, coverProbeRanks(count), primary, authority)
    val authorityChanged = input?.authority != authority
    val primaryChanged = input?.primary?.sameCoverSource(primary) != true
    val ranksChanged = input?.ranks != nextInput.ranks
    val revised = input?.revision != revision
    val updated = copy(input = nextInput, suspended = false)
    if (!authorityChanged && !primaryChanged && !ranksChanged && !revised) {
        return if (suspended) updated.resumeCover() else updated
    }
    return when {
        authorityChanged || primaryChanged || !initialized || ranksChanged && exhausted ->
            updated.restartCover(shown.takeUnless { authorityChanged }).verifyShownCover()
        shown != null -> if (revised) updated.verifyShownCover() else updated
        pending == null && !exhausted && phase !is CoverPhase.Searching -> updated.restartCover(null)
        else -> updated
    }
}

internal fun CoverSelectionState.stopCover(): CoverSelectionState =
    copy(suspended = true, epoch = epoch + 1, verification = null)

private fun CoverSelectionState.resumeCover(): CoverSelectionState = when (val current = phase) {
    is CoverPhase.Stalled -> copy(phase = current.loading, pass = pass.copy(retriesLeft = 2))
    CoverPhase.WaitingForRevision -> if (shown == null) restartCover(null) else this
    else -> this
}

private fun CoverSelectionState.restartCover(keep: MediaTile?): CoverSelectionState {
    val primary = checkNotNull(input).primary
    return copy(shown = keep, pass = CoverPass(), epoch = epoch + 1, verification = null,
        phase = if (keep?.sameCoverSource(primary) == true) CoverPhase.Displayed else CoverPhase.Loading(primary))
}

private fun CoverSelectionState.verifyShownCover(): CoverSelectionState {
    val tile = shown ?: return this
    val current = checkNotNull(input)
    if (current.primary.sameCoverSource(tile)) return this
    return copy(verification = CoverVerificationRequest(epoch, current.revision, tile))
}

private fun CoverSelectionState.searchCover(previous: CoverPhase.Loading?): CoverSelectionState =
    copy(epoch = epoch + 1, verification = null, phase = if (pass.attempts >= 12 ||
        pass.step + 1 >= checkNotNull(input).ranks.size) terminalCoverPhase() else CoverPhase.Searching(previous))

private fun CoverSelectionState.terminalCoverPhase(): CoverPhase =
    if (shown == null) CoverPhase.Exhausted else CoverPhase.Displayed

internal fun CoverSelectionState.coverPreviewCompleted(tile: MediaTile, event: PreviewEvent): CoverSelectionState {
    if (suspended || event.identity.key != tile.key || event.identity.generationModified != tile.generationModified ||
        event.identity.sourceSize != tile.size) return this
    val loading = phase as? CoverPhase.Loading
    if (loading?.tile?.sameCoverSource(tile) != true) {
        if (pending == null && shown?.sameCoverSource(tile) == true && event.status == PreviewStatus.UNREADABLE) {
            return copy(shown = null, pass = pass.copy(tried = pass.tried + tile.key)).searchCover(null)
        }
        return this
    }
    val next = copy(pass = pass.copy(retriesLeft = (pass.retriesLeft - event.retriesUsed).coerceAtLeast(0)))
    return when (event.status) {
        PreviewStatus.SUCCESS -> next.copy(shown = tile, phase = CoverPhase.Displayed).verifyShownCover()
        PreviewStatus.UNREADABLE, PreviewStatus.TEMPORARY ->
            next.copy(pass = next.pass.copy(tried = next.pass.tried + tile.key)).searchCover(loading)
        PreviewStatus.UNAVAILABLE -> next.copy(phase = CoverPhase.Stalled(loading))
    }
}

internal fun CoverSelectionState.coverCandidateRead(
    request: CoverCandidateRequest,
    result: Either<CoverReadFailure, MediaTile?>,
): CoverSelectionState {
    if (request != candidateRequest) return this
    if (result is Either.Left) return copy(phase = CoverPhase.WaitingForRevision)
    val tile = result.getOrNull() ?: return copy(phase = terminalCoverPhase())
    val next = copy(pass = pass.copy(step = request.step, attempts = pass.attempts + 1))
    return if (tile.key in pass.tried) next.searchCover((phase as CoverPhase.Searching).previous)
    else next.copy(phase = CoverPhase.Loading(tile, followUp = true))
}

internal fun CoverSelectionState.coverVerified(
    request: CoverVerificationRequest,
    result: Either<CoverReadFailure, MediaTile?>,
): CoverSelectionState {
    if (suspended || verification != request) return this
    val next = copy(verification = null)
    if (result is Either.Left || result.getOrNull()?.sameCoverSource(request.tile) == true) return next
    return if (shown?.sameCoverSource(request.tile) == true) next.restartCover(null) else next
}
