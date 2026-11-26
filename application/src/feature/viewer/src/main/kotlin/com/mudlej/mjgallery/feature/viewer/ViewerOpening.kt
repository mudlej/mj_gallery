package com.mudlej.mjgallery.feature.viewer

import androidx.activity.compose.BackHandler
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.media.PreviewLoader
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ViewerLaunch(val request: MediaViewingRequest, val handoffId: String?)

data class ViewerOpeningState(
    val request: MediaViewingRequest? = null,
    val width: Int = 1,
    val height: Int = 1,
    val ready: Boolean = false,
    val failed: Boolean = false,
)

@HiltViewModel
class ViewerOpeningViewModel @Inject constructor(private val images: PreviewLoader) : ViewModel() {
    private val mutableState = MutableStateFlow(ViewerOpeningState())
    val state = mutableState.asStateFlow()
    private var foreground = false
    private var launched = false
    private var handoffId: String? = null
    private var work: Job? = null
    private var deadline: Job? = null
    private var epoch = 0L

    fun open(request: MediaViewingRequest, width: Int, height: Int): ViewerLaunch? {
        if (!foreground || launched) return null
        cancelPending()
        val generation = epoch
        val pending = ViewerOpeningState(request, width, height)
        mutableState.value = pending
        if (request.item.key.kind != MediaKind.VIDEO && (width <= 0 || height <= 0)) {
            mutableState.value = pending.copy(failed = true)
            return null
        }
        val cached = images.cached(request.item, width.coerceAtLeast(1), height.coerceAtLeast(1))
            ?.takeIf { it.matches(request.item) }
        if (request.item.key.kind == MediaKind.VIDEO || cached != null) {
            handoffId = cached?.let(images::offerOpening)
            mutableState.value = pending.copy(ready = true)
            return takePrepared()
        }
        work = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val frame = images.prepare(request.item, width, height).getOrNull()
            ensureActive()
            if (epoch != generation || !foreground) return@launch
            if (frame == null || !frame.matches(request.item)) {
                fail(generation, pending)
            } else {
                deadline?.cancel()
                handoffId = images.offerOpening(frame)
                mutableState.value = pending.copy(ready = true)
            }
        }
        deadline = viewModelScope.launch { delay(10_000); fail(generation, pending) }
        work?.start()
        return null
    }

    fun takePrepared(): ViewerLaunch? {
        val pending = state.value
        if (!foreground || launched || !pending.ready) return null
        val request = pending.request ?: return null
        launched = true
        mutableState.value = ViewerOpeningState()
        return ViewerLaunch(request, handoffId)
    }

    fun retry(): ViewerLaunch? = state.value.let { pending ->
        pending.request?.let { open(it, pending.width, pending.height) }
    }

    fun setForeground(active: Boolean) {
        foreground = active
        if (!active) cancelPending()
    }

    fun cancelPending() {
        if (launched) return
        epoch++
        work?.cancel()
        deadline?.cancel()
        work = null
        deadline = null
        images.discardOpening(handoffId)
        handoffId = null
        mutableState.value = ViewerOpeningState()
    }

    private fun fail(generation: Long, pending: ViewerOpeningState) {
        if (generation != epoch || !foreground || launched) return
        cancelPending()
        mutableState.value = pending.copy(failed = true)
    }

    fun cancel() { launched = false; cancelPending() }
    override fun onCleared() { cancel() }
}

@Composable
fun ViewerOpening(model: ViewerOpeningViewModel, onLaunch: (ViewerLaunch) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    BackHandler(state.request != null) { model.cancelPending() }
    LaunchedEffect(state.ready) {
        if (state.ready) model.takePrepared()?.let(onLaunch)
    }
    if (state.failed) {
        AlertDialog(
            onDismissRequest = model::cancelPending,
            title = { Text(stringResource(R.string.viewer_load_failed_title), style = MaterialTheme.typography.headlineSmallEmphasized) },
            text = { Text(stringResource(R.string.viewer_load_failed)) },
            confirmButton = {
                TextButton(onClick = { model.retry()?.let(onLaunch) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.viewer_retry))
                }
            },
            dismissButton = {
                TextButton(onClick = model::cancelPending, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.viewer_cancel))
                }
            },
        )
    }
}
