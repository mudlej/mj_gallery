package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.library.CoverCollection
import com.mudlej.mjgallery.library.CoverPosition
import com.mudlej.mjgallery.library.CoverReader
import com.mudlej.mjgallery.library.LibraryVisibility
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
    val exhausted: Boolean = false,
    val retriesLeft: Int = 2,
    val followUp: Boolean = false,
    val initialized: Boolean = false,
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
    private var visibility: LibraryVisibility? = null
    private var preferred: MediaTile? = null
    private var ranks = emptyList<Int>()
    private var step = 0
    private var attempts = 0
    private val tried = linkedSetOf<MediaKey>()
    private var job: Job? = null
    private var verification: Job? = null
    private var epoch = 0L
    private var advancing = false
    private var stalled: MediaTile? = null
    private var resumeOnStart = false

    fun cachedSource(primary: MediaTile) = state.value.shown?.takeIf { preferred?.sameCoverSource(primary) == true }

    fun start() { owners++ }
    fun stop() {
        owners--
        check(owners >= 0)
        if (owners == 0) {
            job?.cancel()
            verification?.cancel()
            epoch++
            resumeOnStart = true
        }
    }

    fun update(revision: Long, count: Int, primary: MediaTile, authority: LibraryVisibility? = null) {
        val authorityChanged = visibility != authority
        val primaryChanged = preferred?.sameCoverSource(primary) != true
        val nextRanks = coverProbeRanks(count)
        val countChanged = ranks != nextRanks
        if (!authorityChanged && !primaryChanged && !countChanged && this.revision == revision) {
            if (resumeOnStart) { resumeOnStart = false; resume() }
            return
        }
        resumeOnStart = false
        val revised = this.revision != revision
        this.revision = revision
        visibility = authority
        preferred = primary
        ranks = nextRanks
        val current = state.value
        when {
            authorityChanged || primaryChanged || !current.initialized || countChanged && current.exhausted -> {
                val keep = current.shown.takeIf { !authorityChanged }
                restartPass(keep)
                keep?.let(::verify)
            }
            current.shown != null -> if (revised) verify(current.shown)
            current.pending == null && !current.exhausted && !advancing -> restartPass(null)
        }
    }

    fun completed(tile: MediaTile, event: PreviewEvent) {
        val current = state.value
        val pending = current.pending?.sameCoverSource(tile) == true
        val shown = current.pending == null && current.shown?.sameCoverSource(tile) == true
        if (owners == 0 || !pending && !shown || event.identity.key != tile.key ||
            event.identity.generationModified != tile.generationModified || event.identity.sourceSize != tile.size) return
        if (shown) {
            if (event.status == PreviewStatus.UNREADABLE) {
                tried += tile.key
                mutableState.value = current.copy(shown = null)
                advance()
            }
            return
        }
        val next = current.copy(retriesLeft = (current.retriesLeft - event.retriesUsed).coerceAtLeast(0))
        when (event.status) {
            PreviewStatus.SUCCESS -> {
                mutableState.value = next.copy(shown = tile, pending = null, exhausted = false)
                verify(tile)
            }
            PreviewStatus.UNREADABLE, PreviewStatus.TEMPORARY -> {
                mutableState.value = next
                tried += tile.key
                advance()
            }
            PreviewStatus.UNAVAILABLE -> {
                stalled = tile
                mutableState.value = next.copy(pending = null)
            }
        }
    }

    private fun resume() {
        val current = state.value
        when {
            current.exhausted || current.pending != null -> Unit
            advancing -> advance()
            stalled != null -> {
                mutableState.value = current.copy(pending = stalled, retriesLeft = 2)
                stalled = null
            }
            current.shown == null -> restartPass(null)
        }
    }

    private fun restartPass(keep: MediaTile?) {
        job?.cancel()
        verification?.cancel()
        epoch++
        advancing = false
        stalled = null
        step = 0
        attempts = 1
        tried.clear()
        val primary = checkNotNull(preferred)
        mutableState.value = CoverSelectionState(shown = keep, pending = primary.takeUnless { keep?.sameCoverSource(it) == true },
            initialized = true)
    }

    private fun verify(tile: MediaTile) {
        if (preferred?.sameCoverSource(tile) == true) return
        val token = epoch
        val expected = revision
        verification?.cancel()
        verification = scope.launch {
            val result = reader.candidate(collection, expected, CoverPosition.Exact(tile.key))
            if (token != epoch || owners == 0) return@launch
            val member = result.getOrNull()
            if (result.isLeft() || member?.sameCoverSource(tile) == true) return@launch
            if (state.value.shown?.sameCoverSource(tile) == true) restartPass(null)
        }
    }

    private fun advance() {
        job?.cancel()
        advancing = true
        val token = ++epoch
        job = scope.launch {
            while (attempts < 12) {
                val rank = ranks.getOrNull(step + 1) ?: break
                val position = if (step + 1 == ranks.lastIndex) CoverPosition.Oldest else CoverPosition.Newest(rank)
                val result = reader.candidate(collection, revision, position)
                if (token != epoch || owners == 0) return@launch
                if (result.isLeft()) {
                    advancing = false
                    mutableState.value = state.value.copy(pending = null)
                    return@launch
                }
                val candidate = result.getOrNull() ?: break
                attempts++
                step++
                if (candidate.key in tried) continue
                advancing = false
                mutableState.value = state.value.copy(pending = candidate, exhausted = false, followUp = true)
                return@launch
            }
            advancing = false
            mutableState.value = state.value.copy(pending = null, exhausted = state.value.shown == null)
        }
    }
}
