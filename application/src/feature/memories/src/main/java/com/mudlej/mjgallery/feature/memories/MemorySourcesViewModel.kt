package com.mudlej.mjgallery.feature.memories

import android.database.sqlite.SQLiteException
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.library.MemoryAlbumChoice
import com.mudlej.mjgallery.library.MemorySources
import com.mudlej.mjgallery.library.TimelineReaderFailure
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface MemorySourcesState {
    data object Loading : MemorySourcesState

    data object Unavailable : MemorySourcesState

    @Immutable
    data class Ready(val choices: List<MemoryAlbumChoice>) : MemorySourcesState {
        val canReset: Boolean get() = choices.any { it.included != it.suggested }
    }
}

@HiltViewModel
internal class MemorySourcesViewModel @Inject constructor(private val sources: MemorySources) : ViewModel() {
    private val pending = MutableStateFlow<Map<AlbumId, Boolean>>(emptyMap())
    private var shown: MemorySourcesState = MemorySourcesState.Loading

    val state: StateFlow<MemorySourcesState> = combine(
        sources.observeChoices().onEach { result ->
            if (result is Either.Right) settle(result.value)
        },
        pending,
    ) { result, pending ->
        shown = when (result) {
            is Either.Right -> MemorySourcesState.Ready(result.value.map { it.copy(included = pending[it.album] ?: it.included) })
            is Either.Left -> when {
                shown is MemorySourcesState.Ready -> shown
                result.value.isTransient() -> MemorySourcesState.Loading
                else -> MemorySourcesState.Unavailable
            }
        }
        shown
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), MemorySourcesState.Loading)

    fun setIncluded(album: AlbumId, included: Boolean) {
        pending.update { it + (album to included) }
        viewModelScope.launch {
            try {
                sources.setIncluded(album, included)
                withTimeoutOrNull(SETTLE_MILLIS) { pending.first { it[album] != included } }
            } catch (_: SQLiteException) {
            }
            pending.update { if (it[album] == included) it - album else it }
        }
    }

    fun resetToDefault() {
        pending.value = emptyMap()
        viewModelScope.launch {
            try {
                sources.resetToDefault()
            } catch (_: SQLiteException) {
            }
        }
    }

    private fun settle(choices: List<MemoryAlbumChoice>) {
        val stored = choices.associate { it.album to it.included }
        pending.update { wanted -> wanted.filter { (album, included) -> stored[album] != included } }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val SETTLE_MILLIS = 1_000L
    }
}
