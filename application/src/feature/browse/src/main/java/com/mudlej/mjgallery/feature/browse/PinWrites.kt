package com.mudlej.mjgallery.feature.browse

import android.database.sqlite.SQLiteException
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.stringResource
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.show
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class PinWrites(private val scope: CoroutineScope) {
    private val failures = Channel<Unit>(Channel.CONFLATED)
    val failed: Flow<Unit> = failures.receiveAsFlow()

    fun launch(write: suspend () -> Unit) {
        scope.launch {
            try {
                withContext(NonCancellable) { write() }
            } catch (_: SQLiteException) {
                failures.trySend(Unit)
            }
        }
    }
}

@Composable
internal fun PinWriteFeedback(failed: Flow<Unit>?, snackbar: SnackbarHostState) {
    val message = stringResource(R.string.browse_pin_write_failed)
    LaunchedEffect(failed, snackbar, message) { failed?.collect { snackbar.show(message, MessageLength.MEDIUM) } }
}
