package com.mudlej.mjgallery.feature.browse

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.pm.PackageManager
import android.text.BidiFormatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.library.*
import java.text.NumberFormat
import kotlinx.coroutines.launch

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, ExperimentalLayoutApi::class)
@Composable
fun MediaTransferBar(model: MediaTransferViewModel, destination: FolderId?, modifier: Modifier = Modifier) {
    val transfer by model.transfer.collectAsStateWithLifecycle()
    val op = transfer ?: return
    val context = LocalContext.current
    val error by model.error.collectAsStateWithLifecycle()
    val submitting by model.submitting.collectAsStateWithLifecycle()
    val numbers = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0])
    var permissionExplanation by rememberSaveable { mutableStateOf(false) }
    var review by rememberSaveable { mutableStateOf(false) }
    val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        model.originalAccessResult(it)
    }
    val alreadyHere = transferAlreadyHereCount(op, destination)
    val sameFolder = alreadyHere == op.items.size
    val canSubmit = !submitting && destination != null && validTransferDestination(destination, op.items.map { it.key.kind }.toSet()) && !sameFolder
    Surface(modifier.navigationBarsPadding().padding(horizontal = 12.dp, vertical = 8.dp)
        .fillMaxWidth().semantics { testTagsAsResourceId = true }.testTag("transfer-bar"),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.inverseSurface, contentColor = MaterialTheme.colorScheme.inverseOnSurface,
        tonalElevation = 6.dp) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.Center) {
                Text(when (op.phase) {
                    TransferPhase.PICKING -> if (alreadyHere > 0) stringResource(R.string.browse_transfer_move_counts,
                        pluralStringResource(R.plurals.browse_transfer_to_move, op.items.size - alreadyHere, numbers.format(op.items.size - alreadyHere)),
                        pluralStringResource(R.plurals.browse_transfer_already_here, alreadyHere, numbers.format(alreadyHere)))
                        else pluralStringResource(
                            if (op.kind == TransferKind.COPY) R.plurals.browse_transfer_copy_count else R.plurals.browse_transfer_move_count,
                            op.items.size, numbers.format(op.items.size))
                    TransferPhase.RUNNING, TransferPhase.CONSENT -> stringResource(R.string.browse_transfer_progress,
                        numbers.format(op.finished), numbers.format(op.items.size))
                    TransferPhase.CHECKING -> stringResource(R.string.browse_mutation_checking)
                    TransferPhase.PAUSED -> stringResource(R.string.browse_transfer_paused)
                    TransferPhase.ATTENTION -> stringResource(R.string.browse_transfer_attention,
                        numbers.format(op.finished), numbers.format(op.items.size))
                    TransferPhase.COMPLETE -> pluralStringResource(
                        if (op.kind == TransferKind.COPY) R.plurals.browse_transfer_copied else R.plurals.browse_transfer_moved,
                        op.items.count { it.complete }, numbers.format(op.items.count { it.complete }))
                    TransferPhase.CANCELLED -> stringResource(R.string.browse_transfer_cancelled)
                }, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.widthIn(min = 160.dp).weight(1f).align(androidx.compose.ui.Alignment.CenterVertically)
                        .semantics { liveRegion = LiveRegionMode.Polite })
                when (op.phase) {
                    TransferPhase.PICKING -> TextButton(enabled = canSubmit, onClick = {
                        model.prepareDestination(checkNotNull(destination))
                        if (context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) == PackageManager.PERMISSION_GRANTED) model.submitPrepared()
                        else permissionExplanation = true
                    }, modifier = Modifier.testTag("transfer-submit")) {
                        Text(stringResource(if (op.kind == TransferKind.COPY) R.string.browse_transfer_copy_here else R.string.browse_transfer_move_here),
                            color = if (canSubmit) MaterialTheme.colorScheme.inversePrimary else MaterialTheme.colorScheme.inverseOnSurface.copy(alpha = .38f))
                    }
                    TransferPhase.ATTENTION -> TextButton(onClick = { review = true }) { Text(stringResource(R.string.browse_transfer_review), color = MaterialTheme.colorScheme.inversePrimary) }
                    TransferPhase.PAUSED -> TextButton(onClick = { model.retry() }) { Text(stringResource(R.string.browse_transfer_resume), color = MaterialTheme.colorScheme.inversePrimary) }
                    TransferPhase.CANCELLED -> TextButton(onClick = {
                        if (op.needsReview) review = true else model.dismiss(op.id)
                    }) { Text(stringResource(if (op.needsReview) R.string.browse_transfer_review else R.string.browse_transfer_dismiss),
                        color = MaterialTheme.colorScheme.inversePrimary) }
                    else -> Unit
                }
                if (op.phase !in setOf(TransferPhase.COMPLETE, TransferPhase.CANCELLED)) TextButton(onClick = model::cancel) {
                    Text(stringResource(R.string.browse_share_cancel), color = MaterialTheme.colorScheme.inversePrimary)
                }
            }
            error?.let { Text(stringResource(if (it == TransferFailure.ORIGINAL_ACCESS) R.string.browse_transfer_original_needed
                else transferFailureText(it)), style = MaterialTheme.typography.bodySmall) }
            if (op.running || submitting) LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
    if (permissionExplanation) AlertDialog(onDismissRequest = { permissionExplanation = false },
        title = { Text(stringResource(R.string.browse_transfer_original_title)) },
        text = { Text(stringResource(R.string.browse_transfer_original_message)) },
        confirmButton = { TextButton(onClick = { permissionExplanation = false; access.launch(Manifest.permission.ACCESS_MEDIA_LOCATION) }) {
            Text(stringResource(R.string.browse_transfer_continue))
        } }, dismissButton = { TextButton(onClick = { permissionExplanation = false }) { Text(stringResource(R.string.browse_share_cancel)) } })
    if (review) AlertDialog(onDismissRequest = { review = false },
        title = { Text(stringResource(R.string.browse_transfer_review)) },
        text = { Column {
            if (op.needsReview && op.phase != TransferPhase.CANCELLED) Text(stringResource(R.string.browse_transfer_available_counts,
                numbers.format(op.items.count { !it.complete && !it.alreadyHere && it.failure == null }), numbers.format(op.items.count { it.failure != null })))
            LazyColumn(Modifier.heightIn(max = 300.dp)) { items(op.items.filter { !it.complete && !it.alreadyHere }, key = { it.key.toString() }) { item ->
            Column(Modifier.padding(vertical = 8.dp)) {
                Text(BidiFormatter.getInstance().unicodeWrap(item.name))
                item.failure?.let { Text(stringResource(transferFailureText(it)), style = MaterialTheme.typography.bodySmall) }
            }
        } } } },
        confirmButton = { if (op.phase == TransferPhase.CANCELLED) {
            TextButton(onClick = { review = false; model.dismiss(op.id) }) { Text(stringResource(R.string.browse_transfer_dismiss)) }
        } else TextButton(onClick = {
            review = false
            if (op.items.any { it.failure == TransferFailure.ORIGINAL_ACCESS } &&
                context.checkSelfPermission(Manifest.permission.ACCESS_MEDIA_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                model.prepareRetryPermission(); permissionExplanation = true
            } else model.retry(availableOnly = op.needsReview && op.items.any { !it.complete && !it.alreadyHere && it.failure == null })
        }) {
            Text(stringResource(if (op.needsReview && op.items.any { !it.complete && !it.alreadyHere && it.failure == null })
                R.string.browse_transfer_continue_available else R.string.browse_timeline_retry))
        } }, dismissButton = { if (op.phase != TransferPhase.CANCELLED) {
            TextButton(onClick = { review = false }) { Text(stringResource(R.string.browse_mutation_done)) }
        } })
}

@Composable
fun MediaTransferFeedback(model: MediaTransferViewModel, hostConsent: Boolean = true, snackbar: SnackbarHostState? = null) {
    val transfer by model.transfer.collectAsStateWithLifecycle()
    val error by model.error.collectAsStateWithLifecycle()
    val storageFailure by model.observationFailure.collectAsStateWithLifecycle()
    val consent by model.consent.collectAsStateWithLifecycle()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val context = LocalContext.current
    val feedbackScope = rememberCoroutineScope()
    val locale = LocalConfiguration.current.locales[0]
    LaunchedEffect(transfer?.id, transfer?.phase, transfer?.needsReview, lifecycle, locale) {
        if (!lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val op = transfer ?: return@LaunchedEffect
        if (!shouldAutoDismissTransfer(op)) return@LaunchedEffect
        model.dismiss(op.id)
        if (op.phase == TransferPhase.COMPLETE) {
            val count = op.items.count { it.complete }
            val number = NumberFormat.getIntegerInstance(locale).format(count)
            val message = context.resources.getQuantityString(if (op.kind == TransferKind.COPY)
                R.plurals.browse_transfer_copied else R.plurals.browse_transfer_moved, count, number)
            feedbackScope.launch { snackbar?.show(message, MessageLength.SHORT) }
        }
    }

    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        model.consentResult(it.resultCode == Activity.RESULT_OK)
    }
    LaunchedEffect(transfer, lifecycle) {
        if (hostConsent && lifecycle.isAtLeast(Lifecycle.State.RESUMED)) model.requestConsent()
    }
    LaunchedEffect(consent?.token, lifecycle) {
        if (!hostConsent || !lifecycle.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val ready = model.takeConsent() ?: return@LaunchedEffect
        try { launcher.launch(IntentSenderRequest.Builder(ready.intentSender).build()) }
        catch (_: ActivityNotFoundException) { model.consentResult(false) }
        catch (_: SecurityException) { model.consentResult(false) }
    }
    if (error != null && transfer == null || storageFailure != null) AlertDialog(onDismissRequest = model::clearError,
        text = { Text(stringResource(error?.let(::transferFailureText) ?: R.string.browse_mutation_storage_unavailable)) },
        confirmButton = { TextButton(onClick = { model.clearError(); if (storageFailure != null) model.retry() }) {
            Text(stringResource(if (storageFailure != null) R.string.browse_timeline_retry else R.string.browse_mutation_done))
        } })
}

internal fun transferFailureText(failure: TransferFailure): Int = when (failure) {
    TransferFailure.UNAVAILABLE -> R.string.browse_mutation_unavailable
    TransferFailure.CHANGED -> R.string.browse_mutation_source_changed
    TransferFailure.BUSY -> R.string.browse_transfer_busy
    TransferFailure.DESTINATION -> R.string.browse_transfer_destination_unavailable
    TransferFailure.ORIGINAL_ACCESS -> R.string.browse_transfer_original_message
    TransferFailure.IO -> R.string.browse_transfer_io
    TransferFailure.VERIFY -> R.string.browse_transfer_verify
    TransferFailure.CONSENT -> R.string.browse_mutation_consent_denied
    TransferFailure.COPIED_ONLY -> R.string.browse_transfer_copied_only
    TransferFailure.CANCELLED -> R.string.browse_transfer_cancelled
}

internal fun shouldAutoDismissTransfer(op: MediaTransfer): Boolean =
    op.phase == TransferPhase.COMPLETE || op.phase == TransferPhase.CANCELLED && !op.needsReview

internal fun transferAlreadyHereCount(op: MediaTransfer, destination: FolderId?): Int =
    if (op.kind == TransferKind.MOVE && destination != null) op.items.count { it.sourceFolder == destination } else 0
