package com.mudlej.mjgallery.media

import androidx.annotation.MainThread
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

data class ViewerPreviewState(
    val frame: ViewerFrame? = null,
    val loading: Boolean = false,
    val failed: Boolean = false,
)

class ViewerPreviewSession(private val images: PreviewLoader, private val scope: CoroutineScope) {
    private val mutableState = MutableStateFlow(ViewerPreviewState())
    val state = mutableState.asStateFlow()
    private var work: Job? = null
    private var epoch = 0L

    @MainThread
    fun load(source: MediaTile, width: Int, height: Int, initial: ViewerFrame? = null) {
        cancel()
        val generation = epoch
        val retained = initial?.takeIf { it.matches(source) }
            ?: images.cached(source, width, height)?.takeIf { it.matches(source) }
        mutableState.value = ViewerPreviewState(retained, loading = retained == null)
        if (retained != null) return
        work = scope.launch {
            val frame = withTimeoutOrNull(10_000) { images.prepare(source, width, height).getOrNull() }
            ensureActive()
            if (generation != epoch) return@launch
            val current = frame?.takeIf { it.matches(source) }
            mutableState.value = ViewerPreviewState(current, failed = current == null)
        }
    }

    @MainThread
    fun cancel() {
        epoch++
        work?.cancel()
        work = null
    }
}
