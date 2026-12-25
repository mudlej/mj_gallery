package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mudlej.mjgallery.domain.media.AlbumId
import java.text.NumberFormat

typealias AlbumHideAction = (album: AlbumId, removal: PinRemoval?) -> Unit

internal data class AlbumChangeRequest(val album: AlbumId, val name: String, val count: Int)

private val AlbumChangeRequestSaver = Saver<MutableState<AlbumChangeRequest?>, List<Any>>(
    save = { state -> state.value?.let { listOf(it.album.volumeName, it.album.relativePath, it.name, it.count) } ?: emptyList() },
    restore = { saved ->
        mutableStateOf(saved.takeIf { it.size == 4 }?.let {
            AlbumChangeRequest(AlbumId(it[0] as String, it[1] as String), it[2] as String, it[3] as Int)
        })
    },
)

@Composable
internal fun rememberAlbumChangeRequest(): MutableState<AlbumChangeRequest?> =
    rememberSaveable(saver = AlbumChangeRequestSaver) { mutableStateOf(null) }

@Composable
internal fun HideAlbumWithPins(
    request: AlbumChangeRequest,
    hiltViewModelFactory: ViewModelProvider.Factory,
    onDismiss: () -> Unit,
    onConfirm: (removal: PinRemoval?) -> Unit,
) {
    val pins: PinGuardViewModel = viewModel(key = "mj.album.hide.pins", factory = hiltViewModelFactory)
    key(request.album) {
        val lookup by produceState<AlbumMarksLookup?>(null) { value = AlbumMarksLookup(pins.albumMarks(request.album)) }
        lookup?.let { (marks) ->
            HideAlbumConfirmation(request, marks, onDismiss) { remove ->
                onConfirm(marks?.takeIf { remove }?.let { PinRemoval.Directory(request.album, it) })
            }
        }
    }
}

private data class AlbumMarksLookup(val marks: AlbumMarks?)

@Composable
internal fun HideAlbumConfirmation(
    request: AlbumChangeRequest,
    marks: AlbumMarks?,
    onDismiss: () -> Unit,
    onConfirm: (removePins: Boolean) -> Unit,
) {
    val number = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(request.count)
    var remove by rememberSaveable(request.album) { mutableStateOf(false) }
    val pinText = marks?.let { albumMarksText(it) }
    AlertDialog(onDismissRequest = onDismiss, modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = { Text(stringResource(R.string.browse_confirm_hide_album_title, request.name)) },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(pluralStringResource(R.plurals.browse_confirm_hide_album_message, request.count, number,
                stringResource(R.string.browse_title_hidden)))
            pinText?.let { (statement, label) ->
                Text(statement)
                CheckRow(label, remove, "pin-guard-remove") { remove = it }
            }
        } },
        confirmButton = { TextButton(onClick = { onConfirm(remove) }, modifier = Modifier.testTag("hide-album-confirm")) {
            Text(stringResource(R.string.browse_hide))
        } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.browse_share_cancel)) } })
}

@Composable
internal fun UnhideAlbumConfirmation(request: AlbumChangeRequest, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val number = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(request.count)
    AlbumChangeConfirmation(
        title = stringResource(R.string.browse_confirm_unhide_album_title, request.name),
        message = if (request.count == 0) stringResource(R.string.browse_confirm_unhide_album_message_none)
            else pluralStringResource(R.plurals.browse_confirm_unhide_album_message, request.count, number),
        confirm = stringResource(R.string.browse_unhide),
        confirmTag = "unhide-album-confirm",
        onDismiss = onDismiss,
        onConfirm = onConfirm,
    )
}

@Composable
private fun AlbumChangeConfirmation(
    title: String,
    message: String,
    confirm: String,
    confirmTag: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    AlertDialog(onDismissRequest = onDismiss, modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag(confirmTag)) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.browse_share_cancel)) } })
}
