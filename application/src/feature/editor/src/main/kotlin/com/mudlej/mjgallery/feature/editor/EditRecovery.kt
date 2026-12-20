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
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.library.EditCommit
import com.mudlej.mjgallery.library.EditCommitCoordinator
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.library.EditCommitFailure
import com.mudlej.mjgallery.library.HiddenMedia
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

sealed interface RecoveryPhase {
    data object Asking : RecoveryPhase
    data object Working : RecoveryPhase
    class AwaitingConsent(val sender: IntentSender, val launched: Boolean = false) : RecoveryPhase
    data object ConsentPending : RecoveryPhase
    data object Unavailable : RecoveryPhase
    data object ConfirmingDiscard : RecoveryPhase
}

enum class RecoveryMessage { RESTORED, SAVED_AS_NEW, FAILED, DENIED }

data class RecoveryState(
    val entry: EditCommit? = null,
    val phase: RecoveryPhase = RecoveryPhase.Asking,
    val message: RecoveryMessage? = null,
    val retry: OperationId? = null,
    val sourceHidden: Boolean = false,
) {
    val gone: Boolean get() = entry?.failure == EditCommitFailure.SOURCE_UNAVAILABLE && phase != RecoveryPhase.Unavailable
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class EditRecoveryViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val coordinator: EditCommitCoordinator,
    private val hidden: HiddenMedia,
) : ViewModel() {
    private class Progress(val id: OperationId?, val phase: RecoveryPhase, val message: RecoveryMessage?, val retry: OperationId?,
        val authorized: Boolean = false)

    private val declined = MutableStateFlow(emptySet<OperationId>())
    private val progress = MutableStateFlow(
        saved.get<String>(CONSENT)?.let { OperationId.create(it).getOrNull() }
            ?.let { Progress(it, RecoveryPhase.ConsentPending, null, null) }
            ?: Progress(null, RecoveryPhase.Asking, null, null))
    private val pending = combine(coordinator.interrupted(), declined) { entries, declined ->
        entries.firstOrNull { it.id !in declined }
    }
    private val sourceHidden: Flow<Boolean> = pending.map { it?.source }.distinctUntilChanged().flatMapLatest { source ->
        if (source == null) flowOf(false)
        else hidden.observe().map { read -> read !is Either.Right || read.value.items.any { it.media.key == source } }.onStart { emit(true) }
    }

    val state: StateFlow<RecoveryState> = combine(pending, progress, sourceHidden) { entry, progress, hidden ->
        RecoveryState(entry, if (entry != null && entry.id == progress.id) progress.phase else RecoveryPhase.Asking,
            progress.message, progress.retry, sourceHidden = hidden)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, RecoveryState())

    fun restore() {
        val entry = state.value.entry ?: return
        val phase = phaseOf(entry.id)
        if (phase != RecoveryPhase.Asking && phase != RecoveryPhase.Unavailable) return
        val gone = entry.failure == EditCommitFailure.SOURCE_UNAVAILABLE
        val authorized = progress.value.takeIf { it.id == entry.id }?.authorized == true
        progress.value = Progress(entry.id, RecoveryPhase.Working, null, null, authorized || gone)
        if (gone || phase == RecoveryPhase.Unavailable && authorized) {
            viewModelScope.launch { runRestore(entry.id, entry.source) }
            return
        }
        val source = entry.source ?: return failed(entry.id, EditCommitFailure.SOURCE_UNAVAILABLE, authorized = false)
        viewModelScope.launch {
            coordinator.writeConsent(source).fold(
                { failure -> failed(entry.id, failure, authorized = false) },
                { sender -> progress.value = Progress(entry.id, RecoveryPhase.AwaitingConsent(sender), null, null) },
            )
        }
    }

    fun takeConsent(): IntentSender? {
        val current = progress.value
        val phase = current.phase as? RecoveryPhase.AwaitingConsent ?: return null
        if (phase.launched || state.value.entry?.id != current.id) return null
        progress.value = Progress(current.id, RecoveryPhase.AwaitingConsent(phase.sender, launched = true), null, null)
        current.id?.let { saved[CONSENT] = it.value }
        return phase.sender
    }

    fun consentResult(approved: Boolean) {
        val current = progress.value
        val id = current.id ?: return
        if (current.phase !is RecoveryPhase.AwaitingConsent && current.phase != RecoveryPhase.ConsentPending) return
        saved.remove<String>(CONSENT)
        if (!approved) {
            close(id, RecoveryMessage.DENIED)
            return
        }
        val source = state.value.entry?.takeIf { it.id == id }?.source
        progress.value = Progress(id, RecoveryPhase.Working, null, null, authorized = true)
        viewModelScope.launch { runRestore(id, source) }
    }

    private suspend fun runRestore(id: OperationId, source: MediaKey?) {
        coordinator.restore(id).fold({ failure -> failed(id, failure, authorized = true) }, {
            val result = coordinator.observe(id).first()?.result
            val savedAsNew = result != null && result != source
            close(id, if (savedAsNew) RecoveryMessage.SAVED_AS_NEW else RecoveryMessage.RESTORED, retry = false)
        })
    }

    private fun phaseOf(id: OperationId): RecoveryPhase = progress.value.takeIf { it.id == id }?.phase ?: RecoveryPhase.Asking

    fun consentLaunchFailed() {
        val current = progress.value
        val id = current.id ?: return
        if (current.phase !is RecoveryPhase.AwaitingConsent) return
        saved.remove<String>(CONSENT)
        close(id, RecoveryMessage.FAILED)
    }

    fun later() {
        val entry = state.value.entry ?: return
        declined.update { it + entry.id }
    }

    fun discardBackup() {
        val entry = state.value.entry ?: return
        val phase = phaseOf(entry.id)
        val gone = entry.failure == EditCommitFailure.SOURCE_UNAVAILABLE
        if (!gone || phase != RecoveryPhase.Asking) return
        progress.value = Progress(entry.id, RecoveryPhase.ConfirmingDiscard, null, null)
    }

    fun keepBackup() {
        val entry = state.value.entry ?: return
        if (phaseOf(entry.id) == RecoveryPhase.ConfirmingDiscard) progress.value = Progress(entry.id, RecoveryPhase.Asking, null, null)
    }

    fun confirmDiscard() {
        val entry = state.value.entry ?: return
        if (phaseOf(entry.id) != RecoveryPhase.ConfirmingDiscard) return
        progress.value = Progress(entry.id, RecoveryPhase.Working, null, null)
        viewModelScope.launch {
            coordinator.acknowledge(entry.id)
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

    private fun failed(id: OperationId, failure: EditCommitFailure, authorized: Boolean) {
        if (failure == EditCommitFailure.SOURCE_UNAVAILABLE) {
            progress.value = Progress(id, RecoveryPhase.Unavailable, null, null, authorized)
        } else close(id, RecoveryMessage.FAILED)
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
                RecoveryMessage.SAVED_AS_NEW -> R.string.editor_saved_original_as_new
                RecoveryMessage.FAILED -> R.string.editor_restore_failed
                RecoveryMessage.DENIED -> R.string.editor_restore_denied
            })) },
            confirmButton = { TextButton(onClick = model::messageShown) { Text(stringResource(R.string.editor_ok)) } },
            dismissButton = { if (state.retry != null) TextButton(onClick = model::retry) { Text(stringResource(R.string.editor_retry)) } })
        return
    }
    val entry = state.entry ?: return
    val working = state.phase == RecoveryPhase.Working || state.phase is RecoveryPhase.AwaitingConsent ||
        state.phase == RecoveryPhase.ConsentPending
    val gone = state.gone
    val confirming = state.phase == RecoveryPhase.ConfirmingDiscard
    AlertDialog(onDismissRequest = { if (confirming) model.keepBackup() else if (!working) model.later() },
        modifier = Modifier.testTag("editor-recovery"),
        properties = DialogProperties(dismissOnBackPress = !working, dismissOnClickOutside = false),
        title = { Text(stringResource(R.string.editor_recovery_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!state.sourceHidden) {
                    Text(BidiFormatter.getInstance().unicodeWrap(entry.sourceName), style = MaterialTheme.typography.titleSmall)
                }
                Text(stringResource(when {
                    confirming -> R.string.editor_discard_original_confirm
                    state.phase == RecoveryPhase.Unavailable -> R.string.editor_recovery_unavailable
                    gone -> R.string.editor_recovery_gone
                    else -> R.string.editor_recovery_message
                }))
                if (working) Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.editor_restoring))
                }
            }
        },
        confirmButton = {
            when {
                working -> Unit
                confirming -> TextButton(onClick = model::confirmDiscard, Modifier.testTag("editor-recovery-confirm-discard")) {
                    Text(stringResource(R.string.editor_discard))
                }
                else -> TextButton(onClick = model::restore, Modifier.testTag("editor-recovery-restore")) {
                    Text(stringResource(when {
                        state.phase == RecoveryPhase.Unavailable -> R.string.editor_retry
                        gone -> R.string.editor_save_original_as_new
                        else -> R.string.editor_restore
                    }))
                }
            }
        },
        dismissButton = {
            when {
                working -> Unit
                confirming -> TextButton(onClick = model::keepBackup) { Text(stringResource(R.string.editor_cancel)) }
                else -> Row {
                    TextButton(onClick = model::later) { Text(stringResource(R.string.editor_later)) }
                    if (gone) TextButton(onClick = model::discardBackup, Modifier.testTag("editor-recovery-discard")) {
                        Text(stringResource(R.string.editor_discard))
                    }
                }
            }
        })
}

private const val CONSENT = "recovery.consent"
