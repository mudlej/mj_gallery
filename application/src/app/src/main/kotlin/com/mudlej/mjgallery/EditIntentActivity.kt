package com.mudlej.mjgallery

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import android.text.BidiFormatter
import android.text.format.Formatter
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.feature.editor.toEditorResult
import com.mudlej.mjgallery.integration.ExternalEditOutcome
import com.mudlej.mjgallery.integration.ExternalEditRefusal
import com.mudlej.mjgallery.integration.ExternalEditSources
import com.mudlej.mjgallery.feature.editor.R as EditorR
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@AndroidEntryPoint
class EditIntentActivity : AppCompatActivity() {
    private val entry: ExternalEditViewModel by viewModels()
    @Inject lateinit var shareLock: com.mudlej.mjgallery.library.ShareLockStore
    private val editor = registerForActivityResult(ActivityResultContracts.StartActivityForResult(), ::finishWith)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (closedForShareLock(shareLock)) return
        entry.resolve(intent.data)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                entry.state.collect { outcome ->
                    if (outcome is ExternalEditOutcome.Open) entry.takeLaunch()?.let { item ->
                        try {
                            editor.launch(EditorActivity.intent(this@EditIntentActivity, item))
                        } catch (_: ActivityNotFoundException) {
                            entry.discardSlot()
                            setResult(Activity.RESULT_CANCELED)
                            finish()
                        }
                    }
                }
            }
        }
        setContent {
            MjGalleryTheme {
                val outcome by entry.state.collectAsStateWithLifecycle()
                val copying by entry.copying.collectAsStateWithLifecycle()
                copying?.let { EditEntryCopying(it, ::cancel) }
                (outcome as? ExternalEditOutcome.Refused)?.let { EditEntryMessage(it, ::openApp, ::cancel) }
            }
        }
    }

    private fun finishWith(outcome: ActivityResult) {
        val result = outcome.data?.getBundleExtra(EditorActivity.EXTRA_RESULT)?.toEditorResult()
            ?.takeIf { outcome.resultCode == Activity.RESULT_OK }
        val key = result?.key
        when {
            result == null -> setResult(Activity.RESULT_CANCELED)
            key == null -> setResult(Activity.RESULT_OK)
            else -> setResult(Activity.RESULT_OK, Intent().setData(editResultUri(key)))
        }
        finish()
    }

    private fun openApp() {
        packageManager.getLaunchIntentForPackage(packageName)?.let {
            try {
                startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            } catch (_: ActivityNotFoundException) {
            }
        }
        cancel()
    }

    private fun cancel() {
        entry.cancelCopy()
        setResult(Activity.RESULT_CANCELED)
        finish()
    }
}

internal fun editResultUri(key: MediaKey): Uri = when (key.kind) {
    MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(key.volumeName, key.mediaStoreId)
    MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(key.volumeName, key.mediaStoreId)
}

@Composable
private fun EditEntryMessage(refused: ExternalEditOutcome.Refused, openApp: () -> Unit, cancel: () -> Unit) {
    val reason = refused.reason
    val text = if (reason == ExternalEditRefusal.TOO_LARGE) stringResource(R.string.mj_edit_entry_too_large, size(refused.capBytes))
        else stringResource(reason.message())
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.mj_app_name)) },
        text = { Text(text, Modifier.testTag("edit-entry-message")) },
        confirmButton = {
            if (reason.offersApp) TextButton(openApp) { Text(stringResource(R.string.mj_edit_entry_open_app)) }
            else TextButton(cancel) { Text(stringResource(EditorR.string.editor_ok)) }
        },
        dismissButton = if (reason.offersApp) { { TextButton(cancel) { Text(stringResource(EditorR.string.editor_cancel)) } } } else null,
    )
}

@Composable
private fun EditEntryCopying(progress: CopyProgress, cancel: () -> Unit) {
    val total = progress.total?.takeIf { it > 0 }
    val readout = if (total != null) stringResource(R.string.mj_edit_entry_copied, size(progress.copied), size(total))
        else stringResource(R.string.mj_edit_entry_copied_unknown, size(progress.copied))
    AlertDialog(
        onDismissRequest = cancel,
        properties = DialogProperties(dismissOnClickOutside = false),
        modifier = Modifier.testTag("edit-entry-copying"),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.mj_edit_entry_copying))
                if (total != null) LinearProgressIndicator(progress = { (progress.copied.toFloat() / total).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth())
                else LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(readout, style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(cancel, Modifier.testTag("edit-entry-cancel")) { Text(stringResource(EditorR.string.editor_cancel)) } },
    )
}

@Composable
private fun size(bytes: Long): String =
    BidiFormatter.getInstance().unicodeWrap(Formatter.formatShortFileSize(LocalContext.current, bytes))

private fun ExternalEditRefusal.message() = when (this) {
    ExternalEditRefusal.UNSUPPORTED -> R.string.mj_edit_entry_unsupported
    ExternalEditRefusal.UNREADABLE -> R.string.mj_edit_entry_unreadable
    ExternalEditRefusal.TOO_LARGE -> R.string.mj_edit_entry_too_large
    ExternalEditRefusal.NO_SPACE -> R.string.mj_edit_entry_no_space
    ExternalEditRefusal.PROVIDER_FAILED -> R.string.mj_edit_entry_provider_failed
    ExternalEditRefusal.PROVIDER_STALLED -> R.string.mj_edit_entry_provider_stalled
    ExternalEditRefusal.FORMAT -> R.string.mj_edit_entry_format
    ExternalEditRefusal.CANNOT_PLAY -> R.string.mj_edit_entry_cannot_play
    ExternalEditRefusal.NEEDS_ACCESS -> R.string.mj_edit_entry_needs_access
    ExternalEditRefusal.NOT_ALLOWED -> R.string.mj_edit_entry_not_allowed
}

data class CopyProgress(val copied: Long, val total: Long?)

@HiltViewModel
class ExternalEditViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val sources: ExternalEditSources,
) : ViewModel() {
    private val mutableState = MutableStateFlow<ExternalEditOutcome?>(null)
    val state = mutableState.asStateFlow()
    private val mutableCopying = MutableStateFlow<CopyProgress?>(null)
    val copying = mutableCopying.asStateFlow()
    private var resolving: Job? = null

    fun resolve(uri: Uri?) {
        if (resolving != null || saved.get<Boolean>(LAUNCHED) == true) return
        resolving = viewModelScope.launch {
            launch { sources.inbox.sweep(keepSlot = saved.get<String>(SLOT)) }
            val outcome = sources.resolve(uri)
            mutableState.value = if (outcome == ExternalEditOutcome.Foreign && uri != null) import(uri) else outcome
        }
    }

    private suspend fun import(uri: Uri): ExternalEditOutcome {
        saved.get<String>(SLOT)?.let { sources.inbox.discard(it) }
        val slot = sources.inbox.newSlot()
        saved[SLOT] = slot
        mutableCopying.value = CopyProgress(0, null)
        var kept = false
        try {
            val outcome = sources.import(uri, slot) { copied, total -> mutableCopying.value = CopyProgress(copied, total) }
            kept = outcome is ExternalEditOutcome.Open
            return outcome
        } finally {
            mutableCopying.value = null
            if (!kept) withContext(NonCancellable) { sources.inbox.discard(slot) }
        }
    }

    fun cancelCopy() {
        if (mutableCopying.value == null) return
        resolving?.cancel()
        mutableCopying.value = null
    }

    fun takeLaunch(): EditSubject? {
        val open = state.value as? ExternalEditOutcome.Open ?: return null
        if (saved.get<Boolean>(LAUNCHED) == true) return null
        saved[LAUNCHED] = true
        mutableState.value = null
        return open.item
    }

    suspend fun discardSlot() {
        saved.get<String>(SLOT)?.let { sources.inbox.discard(it) }
    }

    private companion object {
        const val LAUNCHED = "edit.entry.launched"
        const val SLOT = "edit.entry.slot"
    }
}
