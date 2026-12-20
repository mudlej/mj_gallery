package com.mudlej.mjgallery.feature.browse

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.library.validTransferFolderName

internal enum class TransferFolderNameProblem { EMPTY, SPACES, DOTS, TOO_LONG, CHARACTERS }

internal fun transferFolderNameProblem(name: String, edited: Boolean): TransferFolderNameProblem? {
    if (!edited || validTransferFolderName(name)) return null
    return when {
        name.isBlank() -> TransferFolderNameProblem.EMPTY
        name != name.trim() -> TransferFolderNameProblem.SPACES
        name == "." || name == ".." || name.startsWith('.') || name.endsWith('.') -> TransferFolderNameProblem.DOTS
        name.toByteArray(Charsets.UTF_8).size > 180 -> TransferFolderNameProblem.TOO_LONG
        else -> TransferFolderNameProblem.CHARACTERS
    }
}

private fun TransferFolderNameProblem.message(): Int = when (this) {
    TransferFolderNameProblem.EMPTY -> R.string.browse_transfer_folder_name_empty
    TransferFolderNameProblem.SPACES -> R.string.browse_transfer_folder_name_spaces
    TransferFolderNameProblem.DOTS -> R.string.browse_transfer_folder_name_dots
    TransferFolderNameProblem.TOO_LONG -> R.string.browse_transfer_folder_name_too_long
    TransferFolderNameProblem.CHARACTERS -> R.string.browse_transfer_folder_name_characters
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun NewTransferFolderAction(parent: FolderId, onOpen: (FolderId) -> Unit) {
    if (parent.isRoot) return
    var creating by rememberSaveable(parent.stableKey) { mutableStateOf(false) }
    var name by rememberSaveable(parent.stableKey) { mutableStateOf("") }
    var edited by rememberSaveable(parent.stableKey) { mutableStateOf(false) }
    TextButton(onClick = { name = ""; edited = false; creating = true }) {
        Text(stringResource(R.string.browse_transfer_new_folder))
    }
    if (creating) {
        val errorText = transferFolderNameProblem(name, edited)?.let { stringResource(it.message()) }
        AlertDialog(modifier = Modifier.semantics { testTagsAsResourceId = true },
            onDismissRequest = { creating = false },
            title = { Text(stringResource(R.string.browse_transfer_new_folder)) },
            text = { OutlinedTextField(name, { name = it; edited = true }, singleLine = true,
                label = { Text(stringResource(R.string.browse_transfer_folder_name)) },
                isError = errorText != null,
                supportingText = errorText?.let { message -> { Text(message) } },
                modifier = Modifier.testTag("transfer-folder-name").semantics {
                    if (errorText != null) error(errorText)
                }) },
            confirmButton = { TextButton(enabled = validTransferFolderName(name), onClick = {
                onOpen(FolderId(parent.volumeName, parent.relativePath + name + "/"))
                creating = false
            }) { Text(stringResource(R.string.browse_transfer_create)) } },
            dismissButton = { TextButton(onClick = { creating = false }) {
                Text(stringResource(R.string.browse_share_cancel))
            } })
    }
}
