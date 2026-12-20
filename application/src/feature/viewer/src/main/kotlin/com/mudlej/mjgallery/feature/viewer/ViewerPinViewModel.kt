package com.mudlej.mjgallery.feature.viewer

import android.database.sqlite.SQLiteException
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.PinScope
import com.mudlej.mjgallery.library.Pins
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class ViewerPinViewModel @Inject constructor(private val pins: Pins) : ViewModel() {
    private val failures = Channel<Unit>(Channel.CONFLATED)
    internal val writeFailed: Flow<Unit> = failures.receiveAsFlow()

    fun pinned(scope: PinScope, key: MediaKey): Flow<Boolean?> = pins.mediaPinChanges().map {
        try { key in pins.pinnedIn(scope, listOf(key)) } catch (_: SQLiteException) { null }
    }

    fun setPinned(scope: PinScope, key: MediaKey, pinned: Boolean) {
        viewModelScope.launch {
            try {
                withContext(NonCancellable) {
                    if (pinned) pins.pin(scope, listOf(key)) else pins.unpin(scope, listOf(key))
                }
            } catch (_: SQLiteException) {
                failures.trySend(Unit)
            }
        }
    }
}

@Composable
fun ViewerPinMessages(model: ViewerPinViewModel, snackbar: SnackbarHostState) {
    val failed = stringResource(R.string.viewer_pin_failed)
    LaunchedEffect(model, snackbar, failed) { model.writeFailed.collect { snackbar.show(failed, MessageLength.MEDIUM) } }
}
