package com.mudlej.mjgallery

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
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
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.feature.editor.toEditorResult
import com.mudlej.mjgallery.integration.ExternalEditOutcome
import com.mudlej.mjgallery.integration.ExternalEditRefusal
import com.mudlej.mjgallery.integration.ExternalEditSources
import com.mudlej.mjgallery.feature.editor.R as EditorR
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

@AndroidEntryPoint
class EditIntentActivity : AppCompatActivity() {
    private val entry: ExternalEditViewModel by viewModels()
    private val editor = registerForActivityResult(ActivityResultContracts.StartActivityForResult(), ::finishWith)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        entry.resolve(intent.data)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                entry.state.collect { outcome ->
                    if (outcome is ExternalEditOutcome.Open) entry.takeLaunch()?.let { editor.launch(EditorActivity.intent(this@EditIntentActivity, it)) }
                }
            }
        }
        setContent {
            MjGalleryTheme {
                val outcome by entry.state.collectAsStateWithLifecycle()
                (outcome as? ExternalEditOutcome.Refused)?.let { EditEntryMessage(it.reason, ::openApp, ::cancel) }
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
        setResult(Activity.RESULT_CANCELED)
        finish()
    }
}

internal fun editResultUri(key: MediaKey): Uri = when (key.kind) {
    MediaKind.IMAGE -> MediaStore.Images.Media.getContentUri(key.volumeName, key.mediaStoreId)
    MediaKind.VIDEO -> MediaStore.Video.Media.getContentUri(key.volumeName, key.mediaStoreId)
}

@Composable
private fun EditEntryMessage(reason: ExternalEditRefusal, openApp: () -> Unit, cancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text(stringResource(R.string.mj_app_name)) },
        text = { Text(stringResource(reason.message()), Modifier.testTag("edit-entry-message")) },
        confirmButton = {
            if (reason.offersApp) TextButton(openApp) { Text(stringResource(R.string.mj_edit_entry_open_app)) }
            else TextButton(cancel) { Text(stringResource(EditorR.string.editor_ok)) }
        },
        dismissButton = if (reason.offersApp) { { TextButton(cancel) { Text(stringResource(EditorR.string.editor_cancel)) } } } else null,
    )
}

private fun ExternalEditRefusal.message() = when (this) {
    ExternalEditRefusal.UNSUPPORTED -> R.string.mj_edit_entry_unsupported
    ExternalEditRefusal.NOT_IN_LIBRARY -> R.string.mj_edit_entry_not_in_library
    ExternalEditRefusal.UNREADABLE -> R.string.mj_edit_entry_unreadable
    ExternalEditRefusal.FORMAT -> R.string.mj_edit_entry_format
    ExternalEditRefusal.CANNOT_PLAY -> R.string.mj_edit_entry_cannot_play
    ExternalEditRefusal.NEEDS_ACCESS -> R.string.mj_edit_entry_needs_access
    ExternalEditRefusal.NOT_ALLOWED -> R.string.mj_edit_entry_not_allowed
}

@HiltViewModel
class ExternalEditViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val sources: ExternalEditSources,
) : ViewModel() {
    private val mutableState = MutableStateFlow<ExternalEditOutcome?>(null)
    val state = mutableState.asStateFlow()
    private var resolving = false

    fun resolve(uri: Uri?) {
        if (resolving || saved.get<Boolean>(LAUNCHED) == true) return
        resolving = true
        viewModelScope.launch { mutableState.value = sources.resolve(uri) }
    }

    fun takeLaunch(): MediaTile? {
        val open = state.value as? ExternalEditOutcome.Open ?: return null
        if (saved.get<Boolean>(LAUNCHED) == true) return null
        saved[LAUNCHED] = true
        mutableState.value = null
        return open.item
    }

    private companion object {
        const val LAUNCHED = "edit.entry.launched"
    }
}
