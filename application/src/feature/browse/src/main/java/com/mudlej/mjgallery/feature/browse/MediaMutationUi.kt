package com.mudlej.mjgallery.feature.browse

import android.app.Activity
import android.content.ActivityNotFoundException
import android.os.SystemClock
import android.text.BidiFormatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.library.MutationAction
import com.mudlej.mjgallery.library.MutationFailure
import com.mudlej.mjgallery.library.MutationItemStatus
import com.mudlej.mjgallery.library.MutationOperation
import com.mudlej.mjgallery.library.MutationPhase
import com.mudlej.mjgallery.library.MutationReason
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest
import java.text.NumberFormat
import kotlinx.coroutines.delay

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun MediaMutationDialogs(
    model: MediaMutationViewModel,
    previewRenderer: PreviewRenderer,
    onCompleted: (MutationOperation) -> Unit = {},
) {
    val state by model.state.collectAsStateWithLifecycle()
    val completion by model.completion.collectAsStateWithLifecycle()
    val pending by model.pending.collectAsStateWithLifecycle()
    val observationFailure by model.observationFailure.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        model.consentResult(it.resultCode == Activity.RESULT_OK)
    }
    val operation = (state as? MediaMutationState.Operation)?.operation
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(completion, operation, lifecycleState) {
        if (!lifecycleState.isAtLeast(Lifecycle.State.STARTED)) return@LaunchedEffect
        completion?.let {
            onCompleted(it)
            model.completionHandled(it.id)
        }
        operation?.takeIf { it.terminal }?.let(onCompleted)
    }
    LaunchedEffect(operation, lifecycleState) {
        if (lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) model.requestConsent()
    }
    val ready by model.consent.collectAsStateWithLifecycle()
    LaunchedEffect(ready?.launchToken, lifecycleState) {
        if (!lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val consent = ready?.let { model.takeConsent(it.launchToken) } ?: return@LaunchedEffect
        try {
            launcher.launch(IntentSenderRequest.Builder(consent.intentSender).build())
        } catch (_: ActivityNotFoundException) { model.launchFailed(consent) }
        catch (_: SecurityException) { model.launchFailed(consent) }
    }
    val numbers = NumberFormat.getInstance(LocalConfiguration.current.locales[0])
    if (state == MediaMutationState.Idle) {
        val needsAttention = pending.filter { it.items.isEmpty() || it.changed != it.items.size || !it.terminal }
        if (needsAttention.isNotEmpty() || observationFailure != null) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            Surface(Modifier.padding(horizontal = 16.dp, vertical = 96.dp), shape = MaterialTheme.shapes.medium,
                tonalElevation = 4.dp) {
                Column {
                    if (observationFailure != null) MutationObservationError(model::retryObservation)
                    if (needsAttention.isNotEmpty()) TextButton(onClick = model::showHistory, modifier = Modifier.testTag("mutation-pending")) {
                        Text(stringResource(R.string.browse_mutation_pending, numbers.format(needsAttention.size)))
                    }
                }
            }
        }
        return
    }
    if (state == MediaMutationState.History) {
        AlertDialog(onDismissRequest = model::dismiss,
            title = { Text(stringResource(R.string.browse_mutation_results)) },
            text = { Column {
                if (observationFailure != null) MutationObservationError(model::retryObservation)
                LazyColumn(Modifier.heightIn(max = 360.dp)) {
                    items(pending, key = { it.id.value }) { item ->
                        TextButton(onClick = { model.showOperation(item) }) {
                            Column {
                                Text(mutationActionLabel(item.action))
                                Text(mutationCounts(item))
                            }
                        }
                    }
                }
            } }, confirmButton = { TextButton(onClick = model::dismiss) { Text(stringResource(R.string.browse_mutation_done)) } })
        return
    }
    val review = state as? MediaMutationState.Review
    val delete = review?.review?.action == MutationAction.PERMANENT_DELETE && review.review.items.isNotEmpty()
    val remaining = if (delete) rememberDeleteCountdown(requireNotNull(review)) else 0
    val action = when (val current = state) {
        is MediaMutationState.Checking -> current.action
        is MediaMutationState.Review -> current.review.action
        is MediaMutationState.Failure -> current.action
        is MediaMutationState.Operation -> current.operation.action
        else -> MutationAction.TRASH
    }
    val simple = review?.let { mutationIsSimpleReview(it.review.action, it.review.items.size, it.review.rejected.size) } == true
    AlertDialog(
        modifier = Modifier.semantics { testTagsAsResourceId = true },
        onDismissRequest = model::dismiss,
        title = { Text(when {
            review != null && review.review.rejected.isEmpty() && action == MutationAction.TRASH ->
                stringResource(R.string.browse_confirm_trash_title)
            simple && action == MutationAction.RESTORE -> stringResource(R.string.browse_confirm_restore_title)
            else -> mutationActionLabel(action)
        }) },
        text = { Column {
            if (observationFailure != null) MutationObservationError(model::retryObservation)
            when (val current = state) {
                is MediaMutationState.Review -> if (simple) Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(BidiFormatter.getInstance().unicodeWrap(current.review.items.single().displayName),
                        modifier = Modifier.testTag("mutation-item-name"))
                    PinnedTrashNote(current.pinned, single = true)
                    if (current.offersOptOut) DontAskAgain(current.dontAskAgain, model::setDontAskAgain)
                } else Column(Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    val items = current.review.items
                    val reviewCount = items.size + current.review.rejected.size
                    Text(pluralStringResource(R.plurals.browse_mutation_review_count, reviewCount,
                        numbers.format(reviewCount)))
                    if (action == MutationAction.PERMANENT_DELETE && items.isNotEmpty()) Text(stringResource(
                        R.string.browse_mutation_review_size, android.text.format.Formatter.formatShortFileSize(
                            LocalContext.current, items.sumOf { it.size })), modifier = Modifier.testTag("mutation-total-size"))
                    if (current.review.rejected.isNotEmpty()) {
                        Text(stringResource(R.string.browse_mutation_subset_review, numbers.format(items.size),
                            numbers.format(current.review.rejected.size)))
                        LazyColumn(Modifier.heightIn(max = 220.dp)) {
                            itemsIndexed(current.review.rejected, key = { _, item -> item.key.toString() }) { index, rejected ->
                                val name = current.names[rejected.key]?.let { BidiFormatter.getInstance().unicodeWrap(it) }
                                    ?: stringResource(R.string.browse_mutation_unavailable_item, numbers.format(index + 1))
                                Column(Modifier.padding(vertical = 4.dp)) {
                                    Text(name, style = MaterialTheme.typography.bodyMedium)
                                    Text(stringResource(mutationReasonResource(rejected.reason)), style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        items.take(4).forEach { tile ->
                            previewRenderer(PreviewRequest(tile.toPreviewSource(144),
                                BidiFormatter.getInstance().unicodeWrap(tile.displayName),
                                stringResource(R.string.browse_timeline_preview_unavailable)), Modifier.size(56.dp))
                        }
                    }
                    if (items.size == 1) Text(BidiFormatter.getInstance().unicodeWrap(items.single().displayName))
                    if (action == MutationAction.TRASH) PinnedTrashNote(current.pinned, single = items.size == 1)
                    if (action != MutationAction.TRASH || current.pinned == 0) Text(when (action) {
                        MutationAction.TRASH -> stringResource(R.string.browse_mutation_trash_notice)
                        MutationAction.RESTORE -> stringResource(R.string.browse_mutation_restore_notice)
                        MutationAction.PERMANENT_DELETE -> pluralStringResource(R.plurals.browse_mutation_delete_notice, items.size)
                    })
                    if (remaining > 0) Text(pluralStringResource(R.plurals.browse_mutation_wait, remaining, numbers.format(remaining)))
                    if (current.offersOptOut) DontAskAgain(current.dontAskAgain, model::setDontAskAgain)
                }
                is MediaMutationState.Checking -> MutationBusy(stringResource(R.string.browse_mutation_checking))
                is MediaMutationState.Failure -> Text(stringResource(when (current.reason) {
                    MutationFailure.SOURCE_CHANGED -> R.string.browse_mutation_source_changed
                    MutationFailure.BUSY -> R.string.browse_mutation_busy
                    else -> R.string.browse_mutation_unavailable
                }))
                is MediaMutationState.Operation -> if (current.operation.terminal) MutationResult(current.operation)
                    else MutationBusy(stringResource(if (current.operation.phase == MutationPhase.WAITING_CONSENT)
                        R.string.browse_mutation_waiting_consent else R.string.browse_mutation_working))
                else -> Unit
            }
        } },
        confirmButton = {
            when (val current = state) {
                is MediaMutationState.Review -> {
                    val waitLabel = pluralStringResource(R.plurals.browse_mutation_wait, remaining, numbers.format(remaining))
                    TextButton(onClick = model::confirm, enabled = remaining == 0 && current.review.items.isNotEmpty(),
                        modifier = Modifier.testTag("mutation-confirm").semantics {
                            if (remaining > 0) stateDescription = waitLabel
                        }) { Text(when {
                            current.review.rejected.isNotEmpty() -> stringResource(R.string.browse_mutation_confirm_subset)
                            action == MutationAction.TRASH -> stringResource(R.string.browse_confirm_trash_action)
                            else -> mutationActionLabel(action)
                        }) }
                }
                is MediaMutationState.Failure -> TextButton(onClick = model::retry) {
                    Text(stringResource(R.string.browse_timeline_retry))
                }
                is MediaMutationState.Operation -> if (current.operation.terminal) Column {
                    if (current.operation.unresolved > 0) TextButton(onClick = model::checkAgain) {
                        Text(stringResource(R.string.browse_mutation_check_again))
                    }
                    if (current.operation.unchanged > 0) TextButton(onClick = model::retry) {
                        Text(stringResource(R.string.browse_mutation_retry_failed))
                    }
                }
                else -> Unit
            }
        },
        dismissButton = { TextButton(onClick = model::dismiss) {
            Text(stringResource(if (operation?.terminal == true) R.string.browse_mutation_done else R.string.browse_share_cancel))
        } },
    )
}

internal fun mutationIsSimpleReview(action: MutationAction, availableCount: Int, rejectedCount: Int): Boolean =
    action != MutationAction.PERMANENT_DELETE && availableCount == 1 && rejectedCount == 0

@Composable
private fun DontAskAgain(checked: Boolean, onChange: (Boolean) -> Unit) =
    CheckRow(stringResource(R.string.browse_confirm_dont_ask), checked, "mutation-dont-ask", onChange)

@Composable
private fun PinnedTrashNote(pinned: Int, single: Boolean) {
    if (pinned == 0) return
    val numbers = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0])
    val which = if (single) stringResource(R.string.browse_pin_guard_item)
        else pluralStringResource(R.plurals.browse_pin_guard_items, pinned, numbers.format(pinned))
    Text("$which ${pluralStringResource(R.plurals.browse_pin_guard_trash_unpins, pinned)}", modifier = Modifier.testTag("mutation-pinned"))
}

@Composable
internal fun CheckRow(label: String, checked: Boolean, tag: String, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
        .toggleable(checked, role = Role.Checkbox, onValueChange = onChange),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Checkbox(checked = checked, onCheckedChange = null)
        Text(label, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun rememberDeleteCountdown(review: MediaMutationState.Review): Int {
    var remaining by remember(review.sequence) { mutableIntStateOf((permanentDeleteDelayMillis(review.review.items.size) / 1_000L).toInt()) }
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val haptic = LocalHapticFeedback.current
    LaunchedEffect(review.sequence, lifecycleState) {
        remaining = (permanentDeleteDelayMillis(review.review.items.size) / 1_000L).toInt()
        if (!lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        val started = SystemClock.elapsedRealtime()
        while (remaining > 0) {
            delay(100L)
            remaining = permanentDeleteRemainingSeconds(review.review.items.size, started, SystemClock.elapsedRealtime())
        }
        haptic.performHapticFeedback(HapticFeedbackType.Confirm)
    }
    return remaining
}

@Composable
private fun MutationObservationError(onRetry: () -> Unit) {
    Column(Modifier.padding(8.dp)) {
        Text(stringResource(R.string.browse_mutation_storage_unavailable), color = MaterialTheme.colorScheme.error)
        TextButton(onClick = onRetry) { Text(stringResource(R.string.browse_timeline_retry)) }
    }
}

@Composable
private fun MutationBusy(label: String) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { Text(label); CircularProgressIndicator() }
}

@Composable
private fun MutationResult(operation: MutationOperation) {
    val bidi = BidiFormatter.getInstance(LocalConfiguration.current.locales[0])
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (operation.items.size > 1) Text(mutationCounts(operation))
        LazyColumn(Modifier.heightIn(max = 300.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(operation.items, key = { it.key.toString() }) { item ->
                Column {
                    Text(bidi.unicodeWrap(item.displayName), style = MaterialTheme.typography.bodyMedium)
                    if (operation.items.size > 1) Text(stringResource(when (item.status) {
                        MutationItemStatus.CHANGED -> R.string.browse_mutation_changed
                        MutationItemStatus.UNRESOLVED -> R.string.browse_mutation_unresolved
                        else -> R.string.browse_mutation_unchanged
                    }), style = MaterialTheme.typography.labelMedium)
                    if (item.reason != MutationReason.NONE) Text(stringResource(mutationReasonResource(item.reason)),
                        style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun mutationCounts(operation: MutationOperation): String {
    val numbers = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0])
    return stringResource(R.string.browse_mutation_result_counts, numbers.format(operation.changed),
        numbers.format(operation.unchanged), numbers.format(operation.unresolved))
}

@Composable
internal fun mutationActionLabel(action: MutationAction) = stringResource(when (action) {
    MutationAction.TRASH -> R.string.browse_trash
    MutationAction.RESTORE -> R.string.browse_restore
    MutationAction.PERMANENT_DELETE -> R.string.browse_permanent_delete
})

private fun mutationReasonResource(reason: MutationReason) = when (reason) {
    MutationReason.CANCELLED -> R.string.browse_mutation_consent_denied
    MutationReason.SOURCE_CHANGED -> R.string.browse_mutation_source_changed
    MutationReason.ITEM_MISSING -> R.string.browse_mutation_missing
    MutationReason.PERMISSION_LOST -> R.string.browse_mutation_permission_lost
    MutationReason.VOLUME_UNAVAILABLE -> R.string.browse_mutation_volume_unavailable
    MutationReason.PROVIDER_UNAVAILABLE -> R.string.browse_mutation_unavailable
    MutationReason.PROVIDER_DISAGREED -> R.string.browse_mutation_provider_disagreed
    MutationReason.NOT_ATTEMPTED -> R.string.browse_mutation_not_attempted
    MutationReason.LAUNCH_FAILED -> R.string.browse_mutation_launch_failed
    MutationReason.NONE -> R.string.browse_mutation_changed
}
