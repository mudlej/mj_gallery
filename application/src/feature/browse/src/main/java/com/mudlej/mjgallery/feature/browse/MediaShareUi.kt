package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalConfiguration
import java.text.NumberFormat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.mudlej.mjgallery.library.MediaShareLaunchFailure
import com.mudlej.mjgallery.library.launchMediaShare

@Composable
fun MediaShareDialogs(model: MediaShareViewModel) {
    val state by model.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val title = stringResource(R.string.browse_share)
    val numbers = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0])
    val ready = state as? MediaShareState.Ready
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(ready?.id, lifecycle) {
        val id = ready?.id ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val claim = model.claim(id) ?: return@repeatOnLifecycle
            launchMediaShare(context, claim.payload(), title)?.let { model.launchFailed(claim, it) }
        }
    }
    if (state == MediaShareState.Idle) return
    AlertDialog(
        onDismissRequest = model::dismiss,
        title = { Text((state as? MediaShareState.Review)?.let {
            pluralStringResource(R.plurals.browse_share_choice_count, it.items.size, numbers.format(it.items.size))
        } ?: title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (val current = state) {
                    is MediaShareState.Review -> {
                        Text(stringResource(R.string.browse_share_choice_notice))
                        Spacer(Modifier.height(16.dp))
                        OutlinedButton(onClick = { model.confirm(MediaShareMode.ORIGINAL) }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.browse_share_original))
                        }
                        OutlinedButton(onClick = { model.confirm(MediaShareMode.PRIVATE) }, modifier = Modifier.fillMaxWidth()) {
                            Text(stringResource(R.string.browse_share_without_metadata))
                        }
                    }
                    is MediaShareState.Checking, is MediaShareState.Ready -> {
                        Text(stringResource(R.string.browse_share_checking))
                        CircularProgressIndicator()
                    }
                    is MediaShareState.Stripping -> {
                        Text(stringResource(R.string.browse_share_stripping, numbers.format(current.done), numbers.format(current.total)),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(progress = { current.done.toFloat() / current.total.coerceAtLeast(1) },
                            modifier = Modifier.fillMaxWidth())
                    }
                    is MediaShareState.Partial -> if (current.mode == MediaShareMode.PRIVATE && current.copies.isNotEmpty()) {
                        Text(stringResource(R.string.browse_share_private_partial,
                            pluralStringResource(R.plurals.browse_share_cleaned_count, current.result.readable.size, numbers.format(current.result.readable.size)),
                            pluralStringResource(R.plurals.browse_share_not_cleaned_count, current.result.rejected.size, numbers.format(current.result.rejected.size))))
                    } else Text(stringResource(R.string.browse_share_partial,
                        pluralStringResource(R.plurals.browse_share_available_count, current.result.readable.size, numbers.format(current.result.readable.size)),
                        pluralStringResource(R.plurals.browse_share_unavailable_count, current.result.rejected.size, numbers.format(current.result.rejected.size))))
                    is MediaShareState.LaunchFailed -> Text(stringResource(when (current.reason) {
                        MediaShareLaunchFailure.NO_HANDLER -> R.string.browse_share_no_handler
                        MediaShareLaunchFailure.ACCESS_DENIED -> R.string.browse_share_access_denied
                        MediaShareLaunchFailure.TOO_LARGE -> R.string.browse_share_too_large
                    }))
                    else -> Unit
                }
            }
        },
        confirmButton = {
            when (val current = state) {
                is MediaShareState.Partial -> if (current.result.readable.isNotEmpty()) {
                    TextButton(onClick = { model.confirm() }) { Text(stringResource(
                        if (current.copies.isNotEmpty()) R.string.browse_share_cleaned else R.string.browse_share_available)) }
                }
                is MediaShareState.LaunchFailed -> if (current.reason != MediaShareLaunchFailure.TOO_LARGE) {
                    TextButton(onClick = { model.confirm() }) { Text(stringResource(R.string.browse_timeline_retry)) }
                }
                else -> Unit
            }
        },
        dismissButton = { TextButton(onClick = model::dismiss) { Text(stringResource(R.string.browse_share_cancel)) } },
    )
}
