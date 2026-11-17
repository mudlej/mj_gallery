package com.mudlej.mjgallery.feature.browse

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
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
import com.mudlej.mjgallery.domain.media.AlbumId
import java.text.NumberFormat

typealias AlbumHideAction = (AlbumId) -> Unit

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
internal fun HideAlbumConfirmation(request: AlbumChangeRequest, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val number = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(request.count)
    AlbumChangeConfirmation(
        title = stringResource(R.string.browse_confirm_hide_album_title, request.name),
        message = pluralStringResource(R.plurals.browse_confirm_hide_album_message, request.count, number,
            stringResource(R.string.browse_title_hidden)),
        confirm = stringResource(R.string.browse_hide),
        confirmTag = "hide-album-confirm",
        onDismiss = onDismiss,
        onConfirm = onConfirm,
    )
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
