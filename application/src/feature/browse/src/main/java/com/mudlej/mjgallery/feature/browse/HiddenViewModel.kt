package com.mudlej.mjgallery.feature.browse

import android.database.sqlite.SQLiteException
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.HiddenMedia
import com.mudlej.mjgallery.library.HiddenMediaItem
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal sealed interface HiddenState {
    data object Loading : HiddenState
    data object Failed : HiddenState
    data class Ready(val items: List<HiddenMediaItem>) : HiddenState
}

@HiltViewModel
class HiddenViewModel @Inject constructor(private val hidden: HiddenMedia) : ViewModel() {
    private val mutableState = MutableStateFlow<HiddenState>(HiddenState.Loading)
    internal val state: StateFlow<HiddenState> = mutableState.asStateFlow()
    private val mutableReceipt = MutableStateFlow<ViewerReturnReceipt?>(null)
    val receipt: StateFlow<ViewerReturnReceipt?> = mutableReceipt.asStateFlow()

    init {
        viewModelScope.launch {
            try { hidden.prune() } catch (_: SQLiteException) {}
            hidden.observe().collect { result ->
                mutableState.value = when (result) {
                    is Either.Left -> HiddenState.Failed
                    is Either.Right -> HiddenState.Ready(result.value)
                }
            }
        }
    }

    fun unhide(items: List<MediaTile>, done: () -> Unit) {
        viewModelScope.launch {
            try {
                hidden.unhide(items.map { it.key })
                done()
            } catch (_: SQLiteException) {}
        }
    }

    internal fun placed(request: ViewerReturnRequest, exact: Boolean) {
        mutableReceipt.value = ViewerReturnReceipt(request.id,
            if (exact) ViewerReturnOutcome.PLACED else ViewerReturnOutcome.TERMINAL_FALLBACK)
    }
}

@HiltViewModel
class MediaHideViewModel @Inject constructor(private val hidden: HiddenMedia) : ViewModel() {
    fun hide(items: List<MediaTile>, done: () -> Unit) {
        viewModelScope.launch {
            try {
                hidden.hide(items.map { it.key })
                done()
            } catch (_: SQLiteException) {}
        }
    }
}
