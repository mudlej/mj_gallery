package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.library.CoverCollection
import com.mudlej.mjgallery.library.CoverPosition
import com.mudlej.mjgallery.library.CoverReader
import com.mudlej.mjgallery.media.PreviewEvent
import com.mudlej.mjgallery.media.PreviewStatus
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal fun coverProbeRanks(count: Int): List<Int> {
    if (count <= 0) return emptyList()
    return (listOf(1, 2, 3, 4, 5, 10, 20, 40, 80, 160, 320).map { it.coerceAtMost(count) } + count).distinct()
}

internal fun MediaTile.sameCoverSource(other: MediaTile) = key == other.key &&
    generationModified == other.generationModified && size == other.size

internal data class CoverSelectionState(
    val shown: MediaTile? = null,
    val pending: MediaTile? = null,
    val failed: Boolean = false,
    val retriesLeft: Int = 2,
    val retryToken: Long = 0,
    val followUp: Boolean = false,
)

@HiltViewModel
internal class CollectionCoverViewModel @Inject constructor(private val reader: CoverReader) : ViewModel() {
    private val entries = LinkedHashMap<CoverCollection, CollectionCoverSelection>(128, .75f, true)
    fun selection(collection: CoverCollection): CollectionCoverSelection {
        if (entries.size >= 128) entries.entries.removeAll { it.value.owners == 0 }
        return entries.getOrPut(collection) { CollectionCoverSelection(collection, reader, viewModelScope) }
    }
    fun cachedSource(collection: CoverCollection, primary: MediaTile) = entries[collection]?.cachedSource(primary) ?: primary
}

internal class CollectionCoverSelection(
    private val collection: CoverCollection,
    private val reader: CoverReader,
    private val scope: CoroutineScope,
) {
    private val mutableState = MutableStateFlow(CoverSelectionState())
    val state = mutableState.asStateFlow()
    var owners = 0
        private set
    private var revision = -1L
    private var visibility: com.mudlej.mjgallery.library.LibraryVisibility? = null
    private var preferred: MediaTile? = null
    private var ranks = emptyList<Int>()
    private var step = 0
    private var attempts = 0
    private var manual = false
    private var retryShown = false
    private var exhaustedCursor = false
    private var sequentialTail: TimelinePosition? = null
    private val tried = linkedSetOf<MediaKey>()
    private var job: Job? = null
    private var epoch = 0L
    fun cachedSource(primary: MediaTile) = state.value.shown?.takeIf { preferred?.sameCoverSource(primary) == true }

    fun start() { owners++ }
    fun stop() {
        owners--
        check(owners >= 0)
        if (owners == 0) { job?.cancel(); epoch++ }
    }

    fun update(revision: Long, count: Int, primary: MediaTile, authority: com.mudlej.mjgallery.library.LibraryVisibility? = null) {
        val authorityChanged = visibility != authority
        val changed = authorityChanged || preferred?.sameCoverSource(primary) != true
        if (!changed && this.revision == revision) {
            if (job?.isCancelled != true || state.value.pending != null) {
                if (job?.isCancelled == true && state.value.pending?.key in tried) advance()
                return
            }
        }
        this.revision = revision
        visibility = authority
        preferred = primary
        ranks = coverProbeRanks(count)
        job?.cancel()
        if (authorityChanged) mutableState.value = CoverSelectionState()
        val token = ++epoch
        job = scope.launch {
            val old = state.value.shown
            val valid = old?.let { reader.candidate(collection, revision, CoverPosition.Exact(it.key)).getOrNull() }
                ?.takeIf { old != null && it.sameCoverSource(old) }
            if (token != epoch || owners == 0) return@launch
            if (!changed && old == null && state.value.failed) return@launch
            if (!changed && valid != null) {
                mutableState.value = state.value.copy(shown = valid, pending = null, failed = false)
            } else {
                step = 0; attempts = 1; manual = false; tried.clear()
                retryShown = false
                exhaustedCursor = false
                sequentialTail = TimelinePosition(primary.timelineInstant, primary.dateAdded, primary.key)
                mutableState.value = CoverSelectionState(shown = valid, pending = primary)
            }
        }
    }

    fun completed(tile: MediaTile, event: PreviewEvent) {
        val current = state.value
        val shownFailure = current.pending == null && current.shown?.sameCoverSource(tile) == true && event.status != PreviewStatus.SUCCESS
        if (owners == 0 || current.pending?.sameCoverSource(tile) != true && !shownFailure || event.identity.key != tile.key ||
            event.identity.generationModified != tile.generationModified || event.identity.sourceSize != tile.size) return
        mutableState.value = current.copy(retriesLeft = (current.retriesLeft - event.retriesUsed).coerceAtLeast(0))
        if (event.status == PreviewStatus.SUCCESS) {
            val token = epoch
            job?.cancel()
            job = scope.launch {
                val member = reader.candidate(collection, revision, CoverPosition.Exact(tile.key)).getOrNull()
                if (token != epoch || owners == 0) return@launch
                mutableState.value = if (member?.sameCoverSource(tile) == true) state.value.copy(shown = member, pending = null, failed = false)
                    else state.value.copy(pending = null, failed = true)
            }
        } else if (event.status == PreviewStatus.UNREADABLE) {
            if (!manual) tried += tile.key
            advance()
        } else {
            retryShown = shownFailure
            mutableState.value = state.value.copy(pending = null, failed = true)
        }
    }

    fun retry() {
        if (owners == 0) return
        val current = state.value
        mutableState.value = current.copy(failed = false, retriesLeft = 2, retryToken = current.retryToken + 1)
        attempts = 0
        if (exhaustedCursor) {
            exhaustedCursor = false; manual = false; step = 0; attempts = 1; tried.clear()
            preferred?.let {
                sequentialTail = TimelinePosition(it.timelineInstant, it.dateAdded, it.key)
                mutableState.value = state.value.copy(pending = it, followUp = false)
            }
        } else if (retryShown && current.shown != null) {
            retryShown = false
            mutableState.value = state.value.copy(pending = current.shown)
        } else if (tried.isNotEmpty()) { manual = true; advance() }
        else preferred?.let { mutableState.value = state.value.copy(pending = it) }
    }

    private fun advance() {
        job?.cancel()
        val token = ++epoch
        job = scope.launch {
            while (attempts < 12) {
                val position = if (manual) {
                    sequentialTail?.let(CoverPosition::After) ?: CoverPosition.Newest(1)
                } else {
                    val rank = ranks.getOrNull(step + 1) ?: run {
                        if ((ranks.lastOrNull() ?: 0) <= 5) exhaustedCursor = true
                        null
                    } ?: break
                    if (step + 1 == ranks.lastIndex) CoverPosition.Oldest else CoverPosition.Newest(rank)
                }
                val result = reader.candidate(collection, revision, position)
                if (token != epoch || owners == 0) return@launch
                val candidate = result.getOrNull() ?: run {
                    if (result.isRight()) exhaustedCursor = true
                    null
                } ?: break
                attempts++
                if (!manual) step++
                if (manual || step < 5) sequentialTail = TimelinePosition(candidate.timelineInstant, candidate.dateAdded, candidate.key)
                if (candidate.key in tried) continue
                mutableState.value = state.value.copy(pending = candidate, failed = false, followUp = true)
                return@launch
            }
            mutableState.value = state.value.copy(pending = null, failed = true)
        }
    }
}
