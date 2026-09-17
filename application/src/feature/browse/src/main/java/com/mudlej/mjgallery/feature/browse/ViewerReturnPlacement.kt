package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal data class ViewerReturnPlacementState(
    val request: ViewerReturnRequest,
    val generation: Long? = null,
    val key: MediaKey? = null,
    val receipt: ViewerReturnReceipt? = null,
)

internal class ViewerReturnPlacement {
    private val mutableState = MutableStateFlow<ViewerReturnPlacementState?>(null)
    val state = mutableState.asStateFlow()
    val pending get() = state.value?.takeIf { it.receipt == null }?.request

    fun begin(request: ViewerReturnRequest): Boolean {
        if (state.value?.request == request) return false
        mutableState.value = ViewerReturnPlacementState(request)
        return true
    }

    fun resolving() {
        val current = state.value?.takeIf { it.receipt == null } ?: return
        mutableState.value = current.copy(generation = null, key = null)
    }

    fun resolved(generation: Long, key: MediaKey?) {
        val current = state.value?.takeIf { it.receipt == null } ?: return
        mutableState.value = current.copy(generation = generation, key = key)
    }

    fun fallback() = finish(ViewerReturnOutcome.TERMINAL_FALLBACK)
    fun cancel() = finish(ViewerReturnOutcome.CANCELLED)

    fun placed(requestId: String, generation: Long, key: MediaKey?) {
        val current = state.value ?: return
        if (current.request.id != requestId || current.generation != generation || current.key != key) return
        finish(if (key == current.request.position.key) ViewerReturnOutcome.PLACED else ViewerReturnOutcome.TERMINAL_FALLBACK)
    }

    private fun finish(outcome: ViewerReturnOutcome) {
        val current = state.value?.takeIf { it.receipt == null } ?: return
        mutableState.value = current.copy(receipt = ViewerReturnReceipt(current.request.id, outcome))
    }
}
