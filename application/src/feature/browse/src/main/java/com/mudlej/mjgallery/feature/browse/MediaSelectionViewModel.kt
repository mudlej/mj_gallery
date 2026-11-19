package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MediaSelectionReader
import com.mudlej.mjgallery.library.MediaSelectionScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class MediaSelectionState(
    val items: Map<MediaKey, MediaTile> = emptyMap(),
    val verified: Boolean = false,
    val failed: Boolean = false,
) {
    val active get() = items.isNotEmpty()
}

@HiltViewModel
internal class MediaSelectionViewModel @Inject constructor(private val reader: MediaSelectionReader) : ViewModel() {
    private val mutableState = MutableStateFlow(MediaSelectionState())
    val state = mutableState.asStateFlow()
    private var observation: Job? = null
    private var revision = 0L
    private var scope: MediaSelectionScope? = null

    fun toggle(tile: MediaTile, scope: MediaSelectionScope) {
        val items = state.value.items.toMutableMap()
        if (items.remove(tile.key) == null) items[tile.key] = tile
        observe(items, scope)
    }

    fun select(tiles: Collection<MediaTile>, scope: MediaSelectionScope) {
        if (tiles.isEmpty() || this.scope != null && this.scope != scope) return
        val items = state.value.items.toMutableMap()
        tiles.forEach { items.putIfAbsent(it.key, it) }
        if (items.size != state.value.items.size) observe(items, scope)
    }

    fun deselect(keys: Collection<MediaKey>, scope: MediaSelectionScope) {
        if (this.scope != scope) return
        val items = state.value.items - keys.toSet()
        if (items.size == state.value.items.size) return
        if (items.isEmpty()) clear() else observe(items, scope)
    }

    private fun observe(items: Map<MediaKey, MediaTile>, scope: MediaSelectionScope) {
        this.scope = scope
        observation?.cancel()
        val current = ++revision
        mutableState.value = MediaSelectionState(items)
        if (items.isEmpty()) return
        observation = viewModelScope.launch {
            reader.observe(scope, items.keys).collect { result ->
                if (revision != current) return@collect
                when (result) {
                    is Either.Left -> mutableState.value = state.value.copy(verified = false, failed = true)
                    is Either.Right -> {
                        val remaining = state.value.items.keys
                        val retained = result.value.filter { it.key in remaining }.associateBy { it.key }
                        if (retained.isEmpty()) clear() else mutableState.value = MediaSelectionState(retained, true)
                    }
                }
            }
        }
    }

    fun ensureScope(scope: MediaSelectionScope) {
        if (this.scope != null && this.scope != scope) clear()
        this.scope = scope
    }

    fun retry() { scope?.let { observe(state.value.items, it) } }

    fun clear() {
        revision++
        observation?.cancel()
        observation = null
        mutableState.value = MediaSelectionState()
    }
}
