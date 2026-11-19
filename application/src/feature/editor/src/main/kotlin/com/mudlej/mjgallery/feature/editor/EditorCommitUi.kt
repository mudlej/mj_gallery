package com.mudlej.mjgallery.feature.editor

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.text.BidiFormatter
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditWarning

@Composable
internal fun EditorCommitUi(state: EditorState, actions: EditorViewModel) {
    EditorConsentLauncher(state, actions)
    when (val stage = state.commit) {
        EditorCommitStage.Choosing -> EditorCommitSheet(state, actions)
        EditorCommitStage.RequestingConsent -> EditorProgress(stringResource(R.string.editor_waiting_android), null)
        is EditorCommitStage.Exporting -> EditorProgress(stringResource(R.string.editor_exporting), actions::cancelExport)
        is EditorCommitStage.Committing -> EditorProgress(stringResource(R.string.editor_committing), null)
        is EditorCommitStage.Failed -> EditorFailureDialog(stage, actions::dismissCommit)
        else -> Unit
    }
    if (state.confirmingDiscard) AlertDialog(onDismissRequest = actions::keepEditing,
        title = { Text(stringResource(R.string.editor_discard_title)) },
        text = { Text(stringResource(R.string.editor_discard_message)) },
        confirmButton = { TextButton(onClick = actions::confirmDiscard) { Text(stringResource(R.string.editor_discard)) } },
        dismissButton = { TextButton(onClick = actions::keepEditing) { Text(stringResource(R.string.editor_keep_editing)) } })
}

@Composable
private fun EditorConsentLauncher(state: EditorState, actions: EditorViewModel) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        actions.consentResult(it.resultCode == Activity.RESULT_OK)
    }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val stage = state.commit
    LaunchedEffect(stage, lifecycle) {
        if (stage !is EditorCommitStage.AwaitingConsent || !lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val sender = actions.takeConsent() ?: return@LaunchedEffect
        try { launcher.launch(IntentSenderRequest.Builder(sender).build()) }
        catch (_: ActivityNotFoundException) { actions.consentLaunchFailed() }
        catch (_: SecurityException) { actions.consentLaunchFailed() }
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun EditorCommitSheet(state: EditorState, actions: EditorViewModel) {
    val source = state.source ?: return
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) actions.locationAccessChanged()
    }
    ModalBottomSheet(onDismissRequest = actions::dismissCommit, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("editor-commit-sheet")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
            .padding(horizontal = 24.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.editor_save_title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            EditWarning.entries.filter { it in source.warnings }.forEach { warning ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(warning.text()), Modifier.testTag("editor-warning-${warning.name}"),
                            style = MaterialTheme.typography.bodyMedium)
                        if (warning == EditWarning.LOCATION_NOT_READABLE) {
                            Text(stringResource(R.string.editor_location_message), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { location.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }) {
                                Text(stringResource(R.string.editor_allow))
                            }
                        }
                    }
                }
            }
            CommitChoice(stringResource(R.string.editor_save_copy), stringResource(R.string.editor_save_copy_detail),
                enabled = true, tag = "editor-save-copy", onClick = actions::chooseCopy)
            CommitChoice(stringResource(R.string.editor_replace),
                stringResource(if (source.sameFormat) R.string.editor_replace_detail else R.string.editor_replace_unavailable),
                enabled = source.sameFormat, tag = "editor-replace", onClick = actions::chooseReplace)
            TextButton(onClick = actions::dismissCommit, Modifier.align(Alignment.End).testTag("editor-commit-cancel")) {
                Text(stringResource(R.string.editor_cancel))
            }
        }
    }
}

@Composable
private fun CommitChoice(title: String, detail: String, enabled: Boolean, tag: String, onClick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().testTag(tag)) { Text(title) }
        Text(detail, Modifier.testTag("$tag-detail"), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun EditorProgress(text: String, onCancel: (() -> Unit)?) {
    AlertDialog(onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = onCancel != null, dismissOnClickOutside = false),
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                Text(text)
            }
        },
        confirmButton = {
            if (onCancel != null) TextButton(onClick = onCancel) { Text(stringResource(R.string.editor_cancel)) }
        },
        modifier = Modifier.testTag("editor-progress"))
}

@Composable
private fun EditorFailureDialog(stage: EditorCommitStage.Failed, onDismiss: () -> Unit) {
    val context = LocalContext.current
    fun size(bytes: Long) = BidiFormatter.getInstance().unicodeWrap(Formatter.formatShortFileSize(context, bytes))
    val reason = when (val failure = stage.failure) {
        is EditorFailure.Export -> when (failure.failure) {
            EditFailure.NO_MEMORY -> if (failure.requiredBytes > 0) stringResource(R.string.editor_failure_no_memory,
                size(failure.requiredBytes), size(failure.availableBytes)) else stringResource(R.string.editor_failure_no_memory_plain)
            EditFailure.NO_SPACE -> if (failure.requiredBytes > 0) stringResource(R.string.editor_failure_no_space,
                size(failure.requiredBytes), size(failure.availableBytes)) else stringResource(R.string.editor_failure_no_space_plain)
            else -> stringResource(failure.failure.text())
        }
        is EditorFailure.Commit -> stringResource(failure.failure.text())
        EditorFailure.Lost -> stringResource(R.string.editor_failure_lost)
    }
    val kept = when {
        stage.failure == EditorFailure.Lost -> null
        stage.originalKept -> stringResource(R.string.editor_original_kept)
        else -> stringResource(R.string.editor_original_backup)
    }
    AlertDialog(onDismissRequest = onDismiss, modifier = Modifier.testTag("editor-failure"),
        title = { Text(stringResource(R.string.editor_failure_title)) },
        text = { Text(listOfNotNull(reason, kept).joinToString(" ")) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.editor_ok)) } })
}

internal fun EditWarning.text(): Int = when (this) {
    EditWarning.FORMAT_CONVERSION -> R.string.editor_warning_format
    EditWarning.HDR_NOT_KEPT -> R.string.editor_warning_hdr
    EditWarning.MOTION_NOT_KEPT -> R.string.editor_warning_motion
    EditWarning.DEPTH_REDUCED -> R.string.editor_warning_depth
    EditWarning.EXTRA_METADATA_NOT_KEPT -> R.string.editor_warning_metadata
    EditWarning.LOCATION_NOT_READABLE -> R.string.editor_warning_location
}

private fun EditFailure.text(): Int = when (this) {
    EditFailure.UNSUPPORTED -> R.string.editor_failure_unsupported
    EditFailure.UNREADABLE -> R.string.editor_failure_unreadable
    EditFailure.SOURCE_CHANGED -> R.string.editor_failure_source_changed
    EditFailure.NO_MEMORY -> R.string.editor_failure_no_memory_plain
    EditFailure.NO_SPACE -> R.string.editor_failure_no_space_plain
    EditFailure.ENCODE_FAILED -> R.string.editor_failure_encode
    EditFailure.VERIFY_FAILED -> R.string.editor_failure_verify
}

private fun EditCommitFailure.text(): Int = when (this) {
    EditCommitFailure.SOURCE_CHANGED -> R.string.editor_failure_source_changed
    EditCommitFailure.SOURCE_UNAVAILABLE -> R.string.editor_failure_source_unavailable
    EditCommitFailure.NO_SPACE -> R.string.editor_failure_no_space_plain
    EditCommitFailure.WRITE_DENIED -> R.string.editor_failure_denied
    EditCommitFailure.PROVIDER_FAILED -> R.string.editor_failure_provider
    EditCommitFailure.VERIFY_FAILED -> R.string.editor_failure_verify
    EditCommitFailure.BUSY -> R.string.editor_failure_busy
    EditCommitFailure.INTERRUPTED -> R.string.editor_failure_interrupted
}
