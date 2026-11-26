package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Surface
import androidx.compose.ui.window.Dialog
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.Dp
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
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
import com.mudlej.mjgallery.library.MediaShareFailure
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
    (state as? MediaShareState.Review)?.let { review ->
        val notice = if (review.unsupported == 0) stringResource(R.string.browse_share_choice_notice)
            else pluralStringResource(R.plurals.browse_share_unsupported, review.unsupported, numbers.format(review.unsupported)) +
                " " + stringResource(R.string.browse_share_original_notice)
        val videos = if (review.videosKeepMetadata) " " + stringResource(R.string.browse_share_videos_keep_metadata) else ""
        ShareChoiceDialog(review, pluralStringResource(R.plurals.browse_share_choice_count, review.items.size,
            numbers.format(review.items.size)), notice + videos, model)
        return
    }
    AlertDialog(
        onDismissRequest = model::dismiss,
        title = { Text(title, Modifier.semantics { heading() }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (val current = state) {
                    is MediaShareState.Checking, is MediaShareState.Ready -> {
                        Text(stringResource(R.string.browse_share_checking))
                        CircularProgressIndicator()
                    }
                    is MediaShareState.Stripping -> {
                        Text(stringResource(R.string.browse_share_stripping, numbers.format(current.done), numbers.format(current.total)))
                        Spacer(Modifier.height(12.dp))
                        LinearProgressIndicator(progress = { current.done.toFloat() / current.total.coerceAtLeast(1) },
                            modifier = Modifier.fillMaxWidth())
                    }
                    is MediaShareState.Partial -> if (current.notCleaned) {
                        val notCleaned = pluralStringResource(R.plurals.browse_share_not_cleaned_count, current.result.rejected.size,
                            numbers.format(current.result.rejected.size))
                        val originals = current.result.readable.count { it.key in current.originals }
                        val cleaned = current.result.readable.size - originals
                        Text(if (cleaned == 0) stringResource(R.string.browse_share_private_none, notCleaned)
                            else stringResource(R.string.browse_share_private_partial, pluralStringResource(R.plurals.browse_share_cleaned_count,
                                cleaned, numbers.format(cleaned)), notCleaned))
                        if (originals > 0) Text(pluralStringResource(R.plurals.browse_share_videos_original_count, originals,
                            numbers.format(originals)))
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
                        if (current.notCleaned && current.copies.isNotEmpty()) R.string.browse_share_cleaned else R.string.browse_share_available)) }
                }
                is MediaShareState.Stripping -> if (current.videos != StripVideos.NONE) {
                    TextButton(onClick = model::shareVideosAsOriginal, modifier = Modifier.testTag("share-videos-original")) {
                        Text(stringResource(if (current.videos == StripVideos.ONLY) R.string.browse_share_as_original
                            else R.string.browse_share_videos_as_original), textAlign = TextAlign.Center)
                    }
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

@Composable
private fun RememberShareChoice(checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.heightIn(min = 48.dp).testTag("share-remember")
        .toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
            Checkbox(checked = checked, onCheckedChange = null)
        }
        Text(stringResource(R.string.browse_share_remember), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun ShareChoiceDialog(review: MediaShareState.Review, title: String, notice: String, model: MediaShareViewModel) {
    Dialog(onDismissRequest = model::dismiss) {
        Surface(Modifier.semantics { paneTitle = title }, shape = MaterialTheme.shapes.extraLarge,
            color = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = 12.dp)) {
                Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall,
                    color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(16.dp))
                Text(notice, style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(20.dp))
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ShareModeButton(stringResource(R.string.browse_share_original), Modifier.weight(1f)) {
                        model.confirm(MediaShareMode.ORIGINAL)
                    }
                    ShareModeButton(stringResource(R.string.browse_share_without_metadata), Modifier.weight(1f),
                        enabled = review.unsupported == 0 || review.stripped != null) {
                        model.confirm(MediaShareMode.PRIVATE)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        if (review.offerRemember) RememberShareChoice(review.remember, model::setRemember)
                    }
                    TextButton(onClick = model::dismiss) { Text(stringResource(R.string.browse_share_cancel)) }
                }
            }
        }
    }
}

@Composable
private fun ShareModeButton(label: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    OutlinedButton(onClick = onClick, modifier = modifier.fillMaxHeight().heightIn(min = 48.dp), enabled = enabled,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)) {
        Text(label, textAlign = TextAlign.Center)
    }
}

private val MediaShareState.Partial.notCleaned get() = result.rejected.any { it.reason == MediaShareFailure.METADATA_NOT_REMOVED }
