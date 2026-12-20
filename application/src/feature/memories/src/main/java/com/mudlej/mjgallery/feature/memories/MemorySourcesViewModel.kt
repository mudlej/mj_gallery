package com.mudlej.mjgallery.feature.memories

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.library.MemoryAlbumChoice
import com.mudlej.mjgallery.library.MemorySources
import com.mudlej.mjgallery.library.StorageVolumeLabels
import com.mudlej.mjgallery.library.TimelineReaderFailure
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface MemorySourcesState {
    data object Loading : MemorySourcesState

    data object Unavailable : MemorySourcesState

    @Immutable
    data class Ready(
        val choices: List<MemoryAlbumChoice>,
        val volumeLabels: Map<String, String> = emptyMap(),
    ) : MemorySourcesState {
        val canReset: Boolean get() = choices.any { it.included != it.suggested }
    }
}

@HiltViewModel
internal class MemorySourcesViewModel @Inject constructor(
    private val sources: MemorySources,
    private val volumes: StorageVolumeLabels,
) : ViewModel() {
    private val pending = MutableStateFlow<Map<AlbumId, Boolean>>(emptyMap())
    private val resolvedVolumes = mutableMapOf<String, String?>()
    private val failures = Channel<Unit>(Channel.CONFLATED)
    private var shown: MemorySourcesState = MemorySourcesState.Loading

    val writeFailed: Flow<Unit> = failures.receiveAsFlow()

    val state: StateFlow<MemorySourcesState> = combine(
        sources.observeChoices()
            .onEach { result -> if (result is Either.Right) settle(result.value) }
            .map(::load),
        pending,
    ) { result, pending ->
        shown = when (result) {
            is Either.Right -> MemorySourcesState.Ready(
                result.value.choices.map { it.copy(included = pending[it.album] ?: it.included) },
                result.value.volumeLabels,
            )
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
            if (sources.setIncluded(album, included) is Either.Left) {
                pending.update { if (it[album] == included) it - album else it }
                failures.trySend(Unit)
            }
        }
    }

    fun resetToDefault() {
        pending.value = emptyMap()
        viewModelScope.launch {
            if (sources.resetToDefault() is Either.Left) failures.trySend(Unit)
        }
    }

    private suspend fun load(
        result: Either<TimelineReaderFailure, List<MemoryAlbumChoice>>,
    ): Either<TimelineReaderFailure, LoadedChoices> = result.map { LoadedChoices(it, labelsFor(it)) }

    private suspend fun labelsFor(choices: List<MemoryAlbumChoice>): Map<String, String> {
        val names = choices.map { it.album.volumeName }.distinct()
        for (name in names) {
            if (name !in resolvedVolumes) resolvedVolumes[name] = volumes.describe(name)
        }
        return names.mapNotNull { name -> resolvedVolumes[name]?.let { name to it } }.toMap()
    }

    private fun settle(choices: List<MemoryAlbumChoice>) {
        val stored = choices.associate { it.album to it.included }
        pending.update { wanted -> wanted.filter { (album, included) -> stored[album] != included } }
    }

    private data class LoadedChoices(val choices: List<MemoryAlbumChoice>, val volumeLabels: Map<String, String>)

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
