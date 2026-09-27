package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.CoverCollection
import com.mudlej.mjgallery.library.CoverPosition
import com.mudlej.mjgallery.library.CoverReader
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.media.PreviewEvent
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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
    private var search: Job? = null
    private var verification: Job? = null

    fun cachedSource(primary: MediaTile) = state.value.shown?.takeIf {
        state.value.input?.primary?.sameCoverSource(primary) == true
    }

    fun start() { owners++ }

    fun stop() {
        check(owners > 0)
        owners--
        if (owners == 0) apply(state.value.stopCover())
    }

    fun update(revision: Long, count: Int, primary: MediaTile, authority: LibraryVisibility? = null) {
        val next = state.value.updateCover(revision, count, primary, authority)
        apply(if (owners > 0) next else next.stopCover())
    }

    fun completed(tile: MediaTile, event: PreviewEvent) {
        if (owners > 0) apply(state.value.coverPreviewCompleted(tile, event))
    }

    private fun apply(next: CoverSelectionState) {
        val previous = state.value
        mutableState.value = next
        var startSearch: Job? = null
        var startVerification: Job? = null
        val candidate = next.candidateRequest.takeIf { owners > 0 }
        if (candidate != previous.candidateRequest || candidate == null || search?.isActive != true) {
            search?.cancel()
            search = candidate?.let { request ->
                scope.launch(start = CoroutineStart.LAZY) {
                    val result = reader.candidate(collection, request.revision, request.position)
                    if (owners > 0) apply(state.value.coverCandidateRead(request, result))
                }
            }
            startSearch = search
        }
        val validation = next.verification.takeIf { owners > 0 && !next.suspended }
        if (validation != previous.verification || validation == null || verification?.isActive != true) {
            verification?.cancel()
            verification = validation?.let { request ->
                scope.launch(start = CoroutineStart.LAZY) {
                    val result = reader.candidate(collection, request.revision, CoverPosition.Exact(request.tile.key))
                    if (owners > 0) apply(state.value.coverVerified(request, result))
                }
            }
            startVerification = verification
        }
        startSearch?.start()
        startVerification?.start()
    }
}
