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
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.library.validTransferFolderName

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun NewTransferFolderAction(parent: FolderId, onOpen: (FolderId) -> Unit) {
    if (parent.isRoot) return
    var creating by rememberSaveable(parent.stableKey) { mutableStateOf(false) }
    var name by rememberSaveable(parent.stableKey) { mutableStateOf("") }
    TextButton(onClick = { name = ""; creating = true }) {
        Text(stringResource(R.string.browse_transfer_new_folder))
    }
    if (creating) AlertDialog(modifier = Modifier.semantics { testTagsAsResourceId = true },
        onDismissRequest = { creating = false },
        title = { Text(stringResource(R.string.browse_transfer_new_folder)) },
        text = { OutlinedTextField(name, { name = it }, singleLine = true,
            label = { Text(stringResource(R.string.browse_transfer_folder_name)) },
            isError = name.isNotEmpty() && !validTransferFolderName(name),
            modifier = Modifier.testTag("transfer-folder-name")) },
        confirmButton = { TextButton(enabled = validTransferFolderName(name), onClick = {
            onOpen(FolderId(parent.volumeName, parent.relativePath + name + "/"))
            creating = false
        }) { Text(stringResource(R.string.browse_transfer_create)) } },
        dismissButton = { TextButton(onClick = { creating = false }) {
            Text(stringResource(R.string.browse_share_cancel))
        } })
}
