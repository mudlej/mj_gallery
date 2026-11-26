package com.mudlej.mjgallery.feature.viewer

import android.icu.text.NumberFormat
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.TimedSnackbarVisuals
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.preferences.HIDDEN_ENTRY_TAP_COUNT
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@Composable
internal fun ViewerMessages(model: ViewerViewModel, snackbar: SnackbarHostState) {
    val hideFailed = stringResource(R.string.viewer_hide_failed)
    val unhideFailed = stringResource(R.string.viewer_unhide_failed)
    val tip = pluralStringResource(
        R.plurals.viewer_hide_tip,
        HIDDEN_ENTRY_TAP_COUNT,
        stringResource(com.mudlej.mjgallery.design.R.string.design_nav_trash),
        NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(HIDDEN_ENTRY_TAP_COUNT),
    )
    val optOut = stringResource(R.string.viewer_hide_tip_opt_out)
    LaunchedEffect(model, snackbar, tip, optOut) {
        model.messages.collect { message ->
            when (message) {
                ViewerMessage.HIDE_FAILED -> snackbar.show(hideFailed, MessageLength.MEDIUM)
                ViewerMessage.UNHIDE_FAILED -> snackbar.show(unhideFailed, MessageLength.MEDIUM)
                ViewerMessage.HIDE_TIP, ViewerMessage.HIDE_TIP_WITH_OPT_OUT -> {
                    val visuals = TipVisuals(tip, optOut.takeIf { message == ViewerMessage.HIDE_TIP_WITH_OPT_OUT })
                    if (snackbar.showCounted(visuals, model::hideTipShown) == SnackbarResult.ActionPerformed) {
                        model.disableHideTip()
                    }
                }
            }
        }
    }
}

@Composable
internal fun ViewerUnhideConfirmation(model: ViewerViewModel) {
    val asking by model.confirmingUnhide.collectAsStateWithLifecycle()
    if (!asking) return
    AlertDialog(
        onDismissRequest = model::cancelUnhide,
        modifier = Modifier.testTag("viewer-unhide-confirmation"),
        title = {
            Text(stringResource(R.string.viewer_unhide_confirm_title), style = MaterialTheme.typography.headlineSmallEmphasized)
        },
        text = { Text(stringResource(R.string.viewer_unhide_confirm_message)) },
        confirmButton = {
            TextButton(onClick = model::unhide, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.viewer_unhide)) }
        },
        dismissButton = {
            TextButton(onClick = model::cancelUnhide, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.viewer_cancel)) }
        },
    )
}

private class TipVisuals(override val message: String, override val actionLabel: String?) : TimedSnackbarVisuals {
    override val withDismissAction = true
    override val length = MessageLength.LONG
}

private suspend fun SnackbarHostState.showCounted(visuals: SnackbarVisuals, onVisible: () -> Unit): SnackbarResult =
    coroutineScope {
        val visible = launch {
            snapshotFlow { currentSnackbarData?.visuals }.first { it === visuals }
            onVisible()
        }
        try {
            showSnackbar(visuals)
        } finally {
            visible.cancel()
        }
    }
