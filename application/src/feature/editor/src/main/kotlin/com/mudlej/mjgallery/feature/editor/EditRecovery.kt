package com.mudlej.mjgallery.feature.editor

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.IntentSender
import android.text.BidiFormatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.library.EditCommitFailure
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface RecoveryPhase {
    data object Asking : RecoveryPhase
    data object Working : RecoveryPhase
    class AwaitingConsent(val sender: IntentSender, val launched: Boolean = false) : RecoveryPhase
    data object Unavailable : RecoveryPhase
}

enum class RecoveryMessage { RESTORED, FAILED, DENIED }

data class RecoveryState(
    val entry: EditCommit? = null,
    val phase: RecoveryPhase = RecoveryPhase.Asking,
    val message: RecoveryMessage? = null,
    val retry: OperationId? = null,
)

@HiltViewModel
class EditRecoveryViewModel @Inject constructor(private val coordinator: EditCommitCoordinator) : ViewModel() {
    private class Progress(val id: OperationId?, val phase: RecoveryPhase, val message: RecoveryMessage?, val retry: OperationId?)

    private val declined = MutableStateFlow(emptySet<OperationId>())
    private val progress = MutableStateFlow(Progress(null, RecoveryPhase.Asking, null, null))

    val state: StateFlow<RecoveryState> = combine(coordinator.interrupted(), declined, progress) { entries, declined, progress ->
        val entry = entries.firstOrNull { it.id !in declined }
        RecoveryState(entry, if (entry != null && entry.id == progress.id) progress.phase else RecoveryPhase.Asking,
            progress.message, progress.retry)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, RecoveryState())

    fun restore() {
        val entry = state.value.entry ?: return
        if (state.value.phase != RecoveryPhase.Asking) return
        progress.value = Progress(entry.id, RecoveryPhase.Working, null, null)
        viewModelScope.launch {
            coordinator.writeConsent(entry.source).fold(
                { failure -> failed(entry.id, failure) },
                { sender -> progress.value = Progress(entry.id, RecoveryPhase.AwaitingConsent(sender), null, null) },
            )
        }
    }

    fun takeConsent(): IntentSender? {
        val current = progress.value
        val phase = current.phase as? RecoveryPhase.AwaitingConsent ?: return null
        if (phase.launched || state.value.entry?.id != current.id) return null
        progress.value = Progress(current.id, RecoveryPhase.AwaitingConsent(phase.sender, launched = true), null, null)
        return phase.sender
    }

    fun consentResult(approved: Boolean) {
        val current = progress.value
        val id = current.id ?: return
        if (current.phase !is RecoveryPhase.AwaitingConsent) return
        if (!approved) {
            close(id, RecoveryMessage.DENIED)
            return
        }
        progress.value = Progress(id, RecoveryPhase.Working, null, null)
        viewModelScope.launch {
            coordinator.restore(id).fold({ failure -> failed(id, failure) }, { close(id, RecoveryMessage.RESTORED, retry = false) })
        }
    }

    fun consentLaunchFailed() {
        val current = progress.value
        val id = current.id ?: return
        if (current.phase is RecoveryPhase.AwaitingConsent) close(id, RecoveryMessage.FAILED)
    }

    fun later() {
        val entry = state.value.entry ?: return
        declined.update { it + entry.id }
    }

    fun discardBackup() {
        val entry = state.value.entry ?: return
        if (state.value.phase != RecoveryPhase.Unavailable) return
        progress.value = Progress(entry.id, RecoveryPhase.Working, null, null)
        viewModelScope.launch {
            coordinator.acknowledge(entry.id)
            declined.update { it + entry.id }
        }
    }

    fun retry() {
        val id = progress.value.retry ?: return
        declined.update { it - id }
        progress.value = Progress(null, RecoveryPhase.Asking, null, null)
    }

    fun messageShown() {
        progress.update { Progress(it.id, it.phase, null, null) }
    }

    private fun failed(id: OperationId, failure: EditCommitFailure) {
        if (failure == EditCommitFailure.SOURCE_UNAVAILABLE) progress.value = Progress(id, RecoveryPhase.Unavailable, null, null)
        else close(id, RecoveryMessage.FAILED)
    }

    private fun close(id: OperationId, message: RecoveryMessage, retry: Boolean = true) {
        declined.update { it + id }
        progress.value = Progress(id, RecoveryPhase.Asking, message, id.takeIf { retry })
    }
}

@Composable
fun EditRecoveryHost(model: EditRecoveryViewModel) {
    val state by model.state.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        model.consentResult(it.resultCode == Activity.RESULT_OK)
    }
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(state.phase, lifecycle) {
        if (state.phase !is RecoveryPhase.AwaitingConsent || !lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val sender = model.takeConsent() ?: return@LaunchedEffect
        try { launcher.launch(IntentSenderRequest.Builder(sender).build()) }
        catch (_: ActivityNotFoundException) { model.consentLaunchFailed() }
        catch (_: SecurityException) { model.consentLaunchFailed() }
    }
    val message = state.message
    if (message != null) {
        AlertDialog(onDismissRequest = model::messageShown, modifier = Modifier.testTag("editor-recovery-result"),
            text = { Text(stringResource(when (message) {
                RecoveryMessage.RESTORED -> R.string.editor_restored
                RecoveryMessage.FAILED -> R.string.editor_restore_failed
                RecoveryMessage.DENIED -> R.string.editor_restore_denied
            })) },
            confirmButton = { TextButton(onClick = model::messageShown) { Text(stringResource(R.string.editor_ok)) } },
            dismissButton = { if (state.retry != null) TextButton(onClick = model::retry) { Text(stringResource(R.string.editor_retry)) } })
        return
    }
    val entry = state.entry ?: return
    val working = state.phase == RecoveryPhase.Working || state.phase is RecoveryPhase.AwaitingConsent
    val unavailable = state.phase == RecoveryPhase.Unavailable
    AlertDialog(onDismissRequest = { if (!working) model.later() }, modifier = Modifier.testTag("editor-recovery"),
        properties = DialogProperties(dismissOnBackPress = !working, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.editor_recovery_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(BidiFormatter.getInstance().unicodeWrap(entry.sourceName), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(if (unavailable) R.string.editor_recovery_unavailable else R.string.editor_recovery_message))
                if (working) Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.editor_restoring))
                }
            }
        },
        confirmButton = {
            if (!working) TextButton(onClick = if (unavailable) model::discardBackup else model::restore) {
                Text(stringResource(if (unavailable) R.string.editor_discard_backup else R.string.editor_restore))
            }
        },
        dismissButton = { if (!working) TextButton(onClick = model::later) { Text(stringResource(R.string.editor_later)) } })
}
