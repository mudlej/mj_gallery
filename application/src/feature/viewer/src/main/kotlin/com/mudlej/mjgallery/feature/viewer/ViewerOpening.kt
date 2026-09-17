package com.mudlej.mjgallery.feature.viewer

import androidx.compose.material3.AlertDialog
import androidx.activity.compose.BackHandler
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.library.ViewerReader
import com.mudlej.mjgallery.domain.media.TimelinePosition
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

data class ViewerOpeningState(
    val request: MediaViewingRequest? = null,
    val frame: ViewerFrame? = null,
    val failed: Boolean = false,
    val slow: Boolean = false,
    val launched: Boolean = false,
    val handoffId: String? = null,
)

@HiltViewModel
class ViewerOpeningViewModel @Inject constructor(private val images: PreviewLoader, private val reader: ViewerReader) : ViewModel() {
    private val mutableState = MutableStateFlow(ViewerOpeningState())
    val state = mutableState.asStateFlow()
    private var work: Job? = null
    private var dimensions = 1 to 1

    fun open(request: MediaViewingRequest, width: Int, height: Int) {
        if (state.value.launched) return
        cancel()
        dimensions = width.coerceAtLeast(1) to height.coerceAtLeast(1)
        mutableState.value = ViewerOpeningState(request)
        work = viewModelScope.launch {
            val slow = launch {
                delay(300)
                mutableState.value = mutableState.value.copy(slow = true)
            }
            val current = reader.observe(request.collection, TimelinePosition(request.item.timelineInstant,
                request.item.dateAdded, request.item.key)).first().getOrNull()?.current
            if (current == null) {
                slow.cancel()
                mutableState.value = ViewerOpeningState(request, failed = true)
                return@launch
            }
            val updated = request.copy(item = current)
            val result = images.prepare(current, dimensions.first, dimensions.second)
            slow.cancel()
            mutableState.value = when (result) {
                is Either.Left -> ViewerOpeningState(request, failed = true)
                is Either.Right -> ViewerOpeningState(updated, frame = result.value,
                    handoffId = images.offerOpening(result.value))
            }
        }
    }

    fun cancel() {
        work?.cancel()
        images.discardOpening(state.value.handoffId)
        mutableState.value = ViewerOpeningState()
    }

    fun retry() { state.value.request?.let { open(it, dimensions.first, dimensions.second) } }
    fun launched() { mutableState.value = state.value.copy(launched = true, frame = null) }
    override fun onCleared() { images.discardOpening(state.value.handoffId) }
}

@Composable
fun ViewerOpening(model: ViewerOpeningViewModel, onPrepared: (MediaViewingRequest, String) -> Unit) {
    val state by model.state.collectAsStateWithLifecycle()
    BackHandler(state.request != null && !state.launched) { model.cancel() }
    LaunchedEffect(state.frame, state.launched) {
        if (state.frame != null && !state.launched) state.request?.let {
            onPrepared(it, checkNotNull(state.handoffId))
            model.launched()
        }
    }
    if (state.failed || state.slow) {
        AlertDialog(
            onDismissRequest = model::cancel,
            title = { Text(stringResource(if (state.failed) R.string.viewer_unavailable else R.string.viewer_preparing)) },
            confirmButton = {
                if (state.failed) TextButton(onClick = model::retry) { Text(stringResource(R.string.viewer_retry)) }
            },
            dismissButton = { TextButton(onClick = model::cancel) { Text(stringResource(R.string.viewer_cancel)) } },
        )
    }
}
