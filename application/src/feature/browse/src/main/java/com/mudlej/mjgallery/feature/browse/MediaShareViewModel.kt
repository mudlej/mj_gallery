package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MediaShareLaunchFailure
import com.mudlej.mjgallery.library.MediaShareValidation
import com.mudlej.mjgallery.library.MediaShareValidator
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal sealed interface MediaShareState {
    data object Idle : MediaShareState
    data class Review(val items: List<MediaTile>) : MediaShareState
    data class Checking(val id: Long) : MediaShareState
    data class Partial(val result: MediaShareValidation) : MediaShareState
    data class Ready(val id: Long, val items: List<MediaTile>) : MediaShareState
    data class LaunchFailed(val items: List<MediaTile>, val reason: MediaShareLaunchFailure) : MediaShareState
}

@HiltViewModel
class MediaShareViewModel @Inject constructor(private val validator: MediaShareValidator) : ViewModel() {
    private val mutableState = MutableStateFlow<MediaShareState>(MediaShareState.Idle)
    internal val state = mutableState.asStateFlow()
    private var nextId = 0L
    private var work: Job? = null
    private var claimingId: Long? = null

    fun review(items: List<MediaTile>) {
        if (state.value != MediaShareState.Idle || items.isEmpty()) return
        mutableState.value = MediaShareState.Review(items.distinctBy { it.key })
    }

    internal fun confirm() {
        val items = when (val current = state.value) {
            is MediaShareState.Review -> current.items
            is MediaShareState.Partial -> current.result.readable
            is MediaShareState.LaunchFailed -> current.items
            else -> return
        }
        if (items.isEmpty()) return
        val id = ++nextId
        mutableState.value = MediaShareState.Checking(id)
        work = viewModelScope.launch {
            val result = validator.validate(items)
            if (state.value != MediaShareState.Checking(id)) return@launch
            mutableState.value = if (result.rejected.isEmpty()) MediaShareState.Ready(id, result.readable)
                else MediaShareState.Partial(result)
        }
    }

    internal suspend fun claim(id: Long): List<MediaTile>? {
        val ready = state.value as? MediaShareState.Ready ?: return null
        if (ready.id != id || claimingId == id) return null
        claimingId = id
        try {
            val result = validator.validate(ready.items)
            if (state.value != ready) return null
            if (result.rejected.isNotEmpty()) {
                mutableState.value = MediaShareState.Partial(result)
                return null
            }
            mutableState.value = MediaShareState.Idle
            return result.readable
        } finally {
            if (claimingId == id) claimingId = null
        }
    }

    internal fun launchFailed(items: List<MediaTile>, reason: MediaShareLaunchFailure) {
        mutableState.value = MediaShareState.LaunchFailed(items, reason)
    }

    fun dismiss() {
        work?.cancel()
        mutableState.value = MediaShareState.Idle
    }
}
