package com.mudlej.mjgallery.feature.editor

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.IntentSender
import android.content.pm.PackageManager
import android.text.BidiFormatter
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalContext
import java.text.NumberFormat
import java.util.Locale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.EditCommitMode
import com.mudlej.mjgallery.media.edit.EditFailure
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.HideStyle
import com.mudlej.mjgallery.media.edit.VideoSavePlan
import com.mudlej.mjgallery.media.edit.videoFormatName

interface CommitActions {
    fun chooseCopy()
    fun chooseReplace(locationGranted: Boolean = true)
    fun takeLocationRequest(): Boolean
    fun locationResult(granted: Boolean)
    fun takeConsent(): IntentSender?
    fun consentResult(approved: Boolean)
    fun consentLaunchFailed()
    fun cancelExport()
    fun dismissCommit()
    fun locationAccessChanged()
    fun confirmDiscard()
    fun keepEditing()
    fun setMetadata(policy: EditMetadataPolicy)
    fun takeTrashConsent(): IntentSender?
    fun trashResult(approved: Boolean)
    fun trashLaunchFailed()
    fun trashOriginal()
    fun saveAsJpeg() = Unit
}

internal class SaveFacts(
    val warnings: Set<EditWarning>,
    val replace: ReplaceOffer,
    val video: Boolean,
    val location: ReplaceLocation = ReplaceLocation.NONE,
    val metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP,
    val output: VideoSavePlan? = null,
    val hidden: Set<HideStyle> = emptySet(),
) {
    val visibleWarnings: Set<EditWarning>
        get() = if (metadata == EditMetadataPolicy.REMOVE) warnings - EditWarning.LOCATION_NOT_READABLE else warnings
}

@Composable
internal fun EditorCommitUi(stage: EditorCommitStage, facts: SaveFacts?, confirmingDiscard: Boolean, actions: CommitActions) {
    val video = facts?.video == true
    EditorConsentLauncher(stage, actions)
    EditorTrashLauncher(stage, actions)
    when (stage) {
        EditorCommitStage.Choosing -> if (facts != null) EditorCommitSheet(facts, actions)
        EditorCommitStage.RequestingConsent, EditorCommitStage.ConsentPending ->
            EditorProgress(stringResource(R.string.editor_waiting_android), null, null)
        is EditorCommitStage.Exporting -> EditorProgress(stringResource(if (video) R.string.editor_video_exporting
            else R.string.editor_exporting), stage.percent, actions::cancelExport)
        is EditorCommitStage.Saving, is EditorCommitStage.Committing -> EditorProgress(stringResource(if (video) R.string.editor_video_committing
            else R.string.editor_committing), null, null)
        is EditorCommitStage.Failed -> EditorFailureDialog(stage, video, actions::dismissCommit, actions::saveAsJpeg)
        EditorCommitStage.Removing, is EditorCommitStage.AwaitingTrash -> EditorProgress(stringResource(R.string.editor_removing_original), null, null)
        is EditorCommitStage.Kept -> EditorKeptDialog(stage, actions)
        else -> Unit
    }
    if (confirmingDiscard) AlertDialog(onDismissRequest = actions::keepEditing,
        title = { Text(stringResource(R.string.editor_discard_title)) },
        text = { Text(stringResource(if (video) R.string.editor_video_discard_message else R.string.editor_discard_message)) },
        confirmButton = { TextButton(onClick = actions::confirmDiscard) { Text(stringResource(R.string.editor_discard)) } },
        dismissButton = { TextButton(onClick = actions::keepEditing) { Text(stringResource(R.string.editor_keep_editing)) } })
}

@Composable
private fun EditorConsentLauncher(stage: EditorCommitStage, actions: CommitActions) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        actions.consentResult(it.resultCode == Activity.RESULT_OK)
    }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(stage, lifecycle) {
        if (stage !is EditorCommitStage.AwaitingConsent || !lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val sender = actions.takeConsent() ?: return@LaunchedEffect
        try { launcher.launch(IntentSenderRequest.Builder(sender).build()) }
        catch (_: ActivityNotFoundException) { actions.consentLaunchFailed() }
        catch (_: SecurityException) { actions.consentLaunchFailed() }
    }
}

@Composable
private fun EditorTrashLauncher(stage: EditorCommitStage, actions: CommitActions) {
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        actions.trashResult(it.resultCode == Activity.RESULT_OK)
    }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(stage, lifecycle) {
        if (stage !is EditorCommitStage.AwaitingTrash || !lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val sender = actions.takeTrashConsent() ?: return@LaunchedEffect
        try { launcher.launch(IntentSenderRequest.Builder(sender).build()) }
        catch (_: ActivityNotFoundException) { actions.trashLaunchFailed() }
        catch (_: SecurityException) { actions.trashLaunchFailed() }
    }
}

@Composable
private fun EditorKeptDialog(stage: EditorCommitStage.Kept, actions: CommitActions) {
    AlertDialog(onDismissRequest = actions::dismissCommit, modifier = Modifier.testTag("editor-kept"),
        title = { Text(stringResource(R.string.editor_kept_title)) },
        text = { Text(stringResource(when (stage.notice) {
            KeptNotice.NOT_MOVED -> R.string.editor_kept_message
            KeptNotice.CHANGED -> R.string.editor_kept_changed
            KeptNotice.UNRESOLVED -> R.string.editor_kept_unresolved
        })) },
        confirmButton = { TextButton(onClick = actions::dismissCommit, Modifier.testTag("editor-kept-ok")) { Text(stringResource(R.string.editor_ok)) } },
        dismissButton = {
            if (stage.canTrash) TextButton(onClick = actions::trashOriginal, Modifier.testTag("editor-trash-original")) {
                Text(stringResource(R.string.editor_trash_original))
            }
        })
}

@Composable
private fun MetadataSwitch(policy: EditMetadataPolicy, onChange: (EditMetadataPolicy) -> Unit) {
    val removing = policy == EditMetadataPolicy.REMOVE
    val state = stringResource(if (removing) R.string.editor_metadata_removed else R.string.editor_metadata_kept)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("editor-remove-metadata")
        .toggleable(removing, role = Role.Switch) { onChange(if (it) EditMetadataPolicy.REMOVE else EditMetadataPolicy.KEEP) }
        .semantics { stateDescription = state },
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.editor_remove_metadata), style = MaterialTheme.typography.bodyLarge)
            Text(stringResource(R.string.editor_remove_metadata_detail), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = removing, onCheckedChange = null)
    }
}

private fun SaveFacts.replaceDetail(denied: Boolean, granted: Boolean): Int? = when (val offer = replace) {
    ReplaceOffer.Checking -> R.string.editor_replace_checking
    ReplaceOffer.CopyOnly -> R.string.editor_copy_only
    is ReplaceOffer.Unavailable ->
        if (offer.reason == EditCommitFailure.FOLDER_LOCKED) R.string.editor_replace_folder_locked else R.string.editor_replace_unavailable_now
    is ReplaceOffer.Available -> if (offer.mode == EditCommitMode.CONVERT) when {
        denied -> R.string.editor_replace_convert_location_denied
        !granted -> R.string.editor_replace_convert_location_needed
        video -> R.string.editor_video_replace_convert_detail
        else -> R.string.editor_replace_convert_detail
    } else when {
        denied -> R.string.editor_replace_location_denied
        !granted -> R.string.editor_replace_location_needed
        else -> null
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun EditorCommitSheet(facts: SaveFacts, actions: CommitActions) {
    val context = LocalContext.current
    val location = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) actions.locationAccessChanged()
        actions.locationResult(granted)
    }
    val granted = context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED
    LaunchedEffect(facts.location) {
        if (facts.location == ReplaceLocation.REQUESTED && actions.takeLocationRequest()) {
            location.launch(Manifest.permission.ACCESS_MEDIA_LOCATION)
        }
    }
    ModalBottomSheet(onDismissRequest = actions::dismissCommit, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = Modifier.testTag("editor-commit-sheet")) {
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding()
            .padding(horizontal = 24.dp).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(stringResource(R.string.editor_save_title), Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge)
            EditWarning.entries.filter { it in facts.visibleWarnings }.forEach { warning ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    Column(Modifier.weight(1f)) {
                        Text(stringResource(warning.text(facts.video), facts.named(warning, LocalResources.current.configuration.locales[0])),
                            Modifier.testTag("editor-warning-${warning.name}"),
                            style = MaterialTheme.typography.bodyMedium)
                        if (warning == EditWarning.LOCATION_NOT_READABLE) {
                            Text(stringResource(if (facts.video) R.string.editor_video_location_message
                                else R.string.editor_location_message), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            TextButton(onClick = { location.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }) {
                                Text(stringResource(R.string.editor_allow))
                            }
                        }
                    }
                }
            }
            HideSaveNote(facts)
            MetadataSwitch(facts.metadata, actions::setMetadata)
            val copyOnly = facts.replace == ReplaceOffer.CopyOnly
            CommitButtons(Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = actions::chooseCopy, modifier = Modifier.testTag("editor-save-copy")) {
                    Text(stringResource(R.string.editor_save_copy))
                }
                if (!copyOnly) {
                    OutlinedButton(onClick = { actions.chooseReplace(granted) }, enabled = facts.replace is ReplaceOffer.Available,
                        modifier = Modifier.testTag("editor-replace")) { Text(stringResource(R.string.editor_replace)) }
                }
            }
            val note = if (copyOnly) stringResource(R.string.editor_copy_only) else facts.replaceDetail(facts.location == ReplaceLocation.DENIED,
                granted)?.let { stringResource(it, facts.formatName()) }
            if (note != null) {
                Text(note, Modifier.testTag(if (copyOnly) "editor-copy-only" else "editor-replace-detail"),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = actions::dismissCommit, Modifier.align(Alignment.End).testTag("editor-commit-cancel")) {
                Text(stringResource(R.string.editor_cancel))
            }
        }
    }
}

@Composable
private fun EditorProgress(text: String, percent: Int?, onCancel: (() -> Unit)?) {
    val readout = percent?.let { percentText(it) }
    AlertDialog(onDismissRequest = onCancel ?: {},
        properties = DialogProperties(dismissOnBackPress = onCancel != null, dismissOnClickOutside = false),
        text = {
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (percent == null) CircularProgressIndicator()
                else CircularProgressIndicator(progress = { percent / 100f }, modifier = Modifier.testTag("editor-progress-value"))
                Column {
                    Text(text)
                    if (readout != null) Text(readout, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            if (onCancel != null) TextButton(onClick = onCancel) { Text(stringResource(R.string.editor_cancel)) }
        },
        modifier = Modifier.testTag("editor-progress"))
}

@Composable
private fun EditorFailureDialog(stage: EditorCommitStage.Failed, video: Boolean, onDismiss: () -> Unit, onJpeg: () -> Unit) {
    val context = LocalContext.current
    fun size(bytes: Long) = BidiFormatter.getInstance().unicodeWrap(Formatter.formatShortFileSize(context, bytes))
    val reason = when (val failure = stage.failure) {
        is EditorFailure.Export -> when (failure.failure) {
            EditFailure.NO_MEMORY -> if (failure.requiredBytes > 0) stringResource(R.string.editor_failure_no_memory,
                size(failure.requiredBytes), size(failure.availableBytes)) else stringResource(R.string.editor_failure_no_memory_plain)
            EditFailure.NO_SPACE -> if (failure.requiredBytes > 0) stringResource(R.string.editor_failure_no_space,
                size(failure.requiredBytes), size(failure.availableBytes)) else stringResource(R.string.editor_failure_no_space_plain)
            else -> stringResource(failure.failure.text(video))
        }
        is EditorFailure.Commit -> stringResource(failure.failure.text(video))
        EditorFailure.Lost -> stringResource(if (video) R.string.editor_video_failure_lost else R.string.editor_failure_lost)
    }
    val kept = when {
        stage.failure == EditorFailure.Lost -> null
        stage.originalKept -> stringResource(R.string.editor_original_kept)
        else -> stringResource(R.string.editor_original_backup)
    }
    val jpeg = (stage.failure as? EditorFailure.Export)?.jpeg == true
    val offer = if (jpeg) stringResource(R.string.editor_failure_jpeg_offer) else null
    AlertDialog(onDismissRequest = onDismiss, modifier = Modifier.testTag("editor-failure"),
        title = { Text(stringResource(R.string.editor_failure_title)) },
        text = { Text(listOfNotNull(reason, kept, offer).joinToString(" ")) },
        confirmButton = {
            if (jpeg) TextButton(onClick = onJpeg, Modifier.testTag("editor-save-jpeg")) { Text(stringResource(R.string.editor_save_as_jpeg)) }
            else TextButton(onClick = onDismiss) { Text(stringResource(R.string.editor_ok)) }
        },
        dismissButton = {
            if (jpeg) TextButton(onClick = onDismiss, Modifier.testTag("editor-failure-close")) { Text(stringResource(R.string.editor_cancel)) }
        })
}

private fun SaveFacts.named(warning: EditWarning, locale: Locale): String {
    if (warning == EditWarning.FRAMES_DROPPED) return ltrIsolated(NumberFormat.getIntegerInstance(locale).format(output?.frameRate ?: 0))
    if (warning == EditWarning.DEPTH_REDUCED) return NumberFormat.getIntegerInstance(locale).format(8)
    val mimeType = when (warning) {
        EditWarning.FORMAT_CONVERSION -> output?.mimeType
        EditWarning.VIDEO_REENCODED -> output?.videoMimeType
        EditWarning.AUDIO_REENCODED -> output?.audioMimeType
        else -> null
    }
    return ltrIsolated(videoFormatName(mimeType ?: "video/mp4"))
}

private fun SaveFacts.formatName(): String = ltrIsolated(videoFormatName(output?.mimeType ?: "video/mp4"))

internal fun EditWarning.text(video: Boolean = false): Int = when (this) {
    EditWarning.FORMAT_CONVERSION -> if (video) R.string.editor_video_warning_format else R.string.editor_warning_format
    EditWarning.HDR_NOT_KEPT -> if (video) R.string.editor_video_warning_hdr else R.string.editor_warning_hdr
    EditWarning.MOTION_NOT_KEPT -> R.string.editor_warning_motion
    EditWarning.DEPTH_REDUCED -> R.string.editor_warning_depth
    EditWarning.EXTRA_METADATA_NOT_KEPT -> R.string.editor_warning_metadata
    EditWarning.LOCATION_NOT_READABLE -> if (video) R.string.editor_video_warning_location else R.string.editor_warning_location
    EditWarning.COLOURS_REDUCED -> R.string.editor_animated_warning_colours
    EditWarning.EXTRA_BLOCKS_NOT_KEPT -> R.string.editor_animated_warning_blocks
    EditWarning.VIDEO_REENCODED -> R.string.editor_video_warning_video_codec
    EditWarning.AUDIO_REENCODED -> R.string.editor_video_warning_audio_codec
    EditWarning.DATE_NOT_KEPT -> R.string.editor_video_warning_date_lost
    EditWarning.LOCATION_NOT_KEPT -> R.string.editor_video_warning_location_lost
    EditWarning.TRANSPARENCY_AS_PNG -> R.string.editor_warning_transparency_png
    EditWarning.TRANSPARENCY_NOT_KEPT -> R.string.editor_warning_transparency_lost
    EditWarning.SPEED_REENCODED -> R.string.editor_video_warning_speed
    EditWarning.FRAMES_DROPPED -> R.string.editor_video_warning_frames
}

private fun EditFailure.text(video: Boolean): Int = when (this) {
    EditFailure.UNSUPPORTED -> if (video) R.string.editor_video_failure_unsupported else R.string.editor_failure_unsupported
    EditFailure.UNREADABLE -> if (video) R.string.editor_video_failure_unreadable else R.string.editor_failure_unreadable
    EditFailure.SOURCE_CHANGED -> if (video) R.string.editor_video_failure_source_changed else R.string.editor_failure_source_changed
    EditFailure.NO_MEMORY -> R.string.editor_failure_no_memory_plain
    EditFailure.NO_SPACE -> R.string.editor_failure_no_space_plain
    EditFailure.ENCODE_FAILED -> if (video) R.string.editor_video_failure_encode else R.string.editor_failure_encode
    EditFailure.VERIFY_FAILED -> if (video) R.string.editor_video_failure_verify else R.string.editor_failure_verify
    EditFailure.UNDECODABLE -> R.string.editor_video_failure_undecodable
    EditFailure.AUDIO_UNDECODABLE -> R.string.editor_video_failure_audio_undecodable
}

private fun EditCommitFailure.text(video: Boolean): Int = when (this) {
    EditCommitFailure.SOURCE_CHANGED -> if (video) R.string.editor_video_failure_source_changed else R.string.editor_failure_source_changed
    EditCommitFailure.SOURCE_UNAVAILABLE ->
        if (video) R.string.editor_video_failure_source_unavailable else R.string.editor_failure_source_unavailable
    EditCommitFailure.NO_SPACE -> R.string.editor_failure_no_space_plain
    EditCommitFailure.WRITE_DENIED -> R.string.editor_failure_denied
    EditCommitFailure.PROVIDER_FAILED -> R.string.editor_failure_provider
    EditCommitFailure.VERIFY_FAILED -> if (video) R.string.editor_video_failure_verify else R.string.editor_failure_verify
    EditCommitFailure.BUSY -> if (video) R.string.editor_video_failure_busy else R.string.editor_failure_busy
    EditCommitFailure.INTERRUPTED -> R.string.editor_failure_interrupted
    EditCommitFailure.FOLDER_LOCKED -> R.string.editor_failure_folder_locked
}
