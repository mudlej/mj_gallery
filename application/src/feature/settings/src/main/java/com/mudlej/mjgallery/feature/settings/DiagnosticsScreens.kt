package com.mudlej.mjgallery.feature.settings

import android.text.BidiFormatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Circle
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.diagnostics.DiagnosticExportExcludedCategory
import com.mudlej.mjgallery.diagnostics.DiagnosticExportIncludedCategory

@Composable
fun DiagnosticsScreen(
    state: DiagnosticsState,
    callbacks: DiagnosticsCallbacks,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.settings_diagnostics), callbacks.onBack)
        when (val content = state.content) {
            DiagnosticsContent.Loading -> MjLoadingState(
                status = stringResource(R.string.settings_diagnostics_loading),
                modifier = Modifier.fillMaxSize(),
            )
            is DiagnosticsContent.Error -> MjErrorState(
                message = isolate(content.message),
                onRetry = callbacks.onRetry,
                modifier = Modifier.fillMaxSize(),
            )
            is DiagnosticsContent.Ready -> DiagnosticsSummary(content, callbacks)
        }
    }
}

@Composable
private fun DiagnosticsSummary(content: DiagnosticsContent.Ready, callbacks: DiagnosticsCallbacks) {
    LazyColumn(
        contentPadding = PaddingValues(MjSpacing.md),
        verticalArrangement = Arrangement.spacedBy(MjSpacing.md),
    ) {
        item {
            SettingsCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(MjSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                ) {
                    content.failureMessage?.let { message ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                        ) {
                            Text(
                                text = isolate(message),
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = callbacks.onRetry,
                                enabled = !content.actionInProgress,
                            ) { Text(stringResource(R.string.settings_try_again)) }
                        }
                    }
                    DiagnosticFact(
                        stringResource(R.string.settings_diagnostic_health),
                        stringResource(
                            when (content.health) {
                                DiagnosticHealth.HEALTHY -> R.string.settings_health_healthy
                                DiagnosticHealth.DEGRADED -> R.string.settings_health_degraded
                                DiagnosticHealth.UNAVAILABLE -> R.string.settings_health_unavailable
                            },
                        ),
                    )
                    DiagnosticFact(stringResource(R.string.settings_retained_period), content.retainedPeriod)
                    DiagnosticFact(stringResource(R.string.settings_retained_size), content.retainedSize)
                    DiagnosticFact(
                        stringResource(R.string.settings_last_exit),
                        content.lastExitCategory ?: stringResource(R.string.settings_no_exit),
                    )
                }
            }
        }
        item {
            SettingsCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(MjSpacing.md),
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                ) {
                    Text(
                        stringResource(R.string.settings_event_counts),
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    content.eventCounts.forEach { count ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(isolate(count.label), modifier = Modifier.weight(1f))
                            Text(isolate(count.localizedCount), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
        }
        item {
            SettingsCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(MjSpacing.md),
                    horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                ) {
                    OutlinedButton(
                        onClick = callbacks.onClear,
                        enabled = content.clearEnabled,
                        modifier = Modifier.weight(1f).heightIn(min = MjSizes.minimumTouchTarget),
                    ) { Text(stringResource(R.string.settings_clear_diagnostics)) }
                    Button(
                        onClick = callbacks.onReviewExport,
                        enabled = content.exportEnabled,
                        modifier = Modifier.weight(1f).heightIn(min = MjSizes.minimumTouchTarget),
                    ) { Text(stringResource(R.string.settings_review_export)) }
                }
            }
        }
        if (content.actionInProgress) {
            item {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(MjSizes.minimumTouchTarget))
                    Text(stringResource(R.string.settings_diagnostics_action_in_progress))
                }
            }
        }
    }
}

@Composable
fun DiagnosticExportReviewScreen(
    state: DiagnosticExportReviewState,
    callbacks: DiagnosticExportReviewCallbacks,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.settings_export_title), callbacks.onCancel)
        DiagnosticExportReviewFooter(state, callbacks)
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(MjSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MjSpacing.md),
        ) {
            item {
                SettingsCard(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.settings_export_explanation),
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(MjSpacing.md),
                    )
                }
            }
            item {
                SettingsCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(MjSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                    ) {
                        CategoryHeading(stringResource(R.string.settings_included))
                        state.review.includedCategories.forEach { category ->
                            CategoryRow(stringResource(category.labelResource))
                        }
                    }
                }
            }
            item {
                SettingsCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(MjSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                    ) {
                        CategoryHeading(stringResource(R.string.settings_excluded))
                        state.review.excludedCategories.forEach { category ->
                            CategoryRow(stringResource(category.labelResource))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticExportReviewFooter(
    state: DiagnosticExportReviewState,
    callbacks: DiagnosticExportReviewCallbacks,
) {
    SettingsCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md, vertical = MjSpacing.sm),
    ) {
        Column(modifier = Modifier.padding(MjSpacing.md)) {
            when (state.phase) {
                DiagnosticExportPhase.REVIEW -> ExportReviewActions(
                    primaryLabel = stringResource(R.string.settings_create_export),
                    onPrimary = callbacks.onCreateExport,
                    onCancel = callbacks.onCancel,
                )
                DiagnosticExportPhase.CREATING -> Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                ) {
                    CircularProgressIndicator()
                    Text(stringResource(R.string.settings_creating_export))
                    OutlinedButton(
                        onClick = callbacks.onCancel,
                        modifier = Modifier.heightIn(min = MjSizes.minimumTouchTarget),
                    ) {
                        Text(stringResource(R.string.settings_cancel))
                    }
                }
                DiagnosticExportPhase.READY_TO_SHARE -> Column(
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                ) {
                    Text(stringResource(R.string.settings_export_ready))
                    ExportReviewActions(
                        primaryLabel = stringResource(R.string.settings_share),
                        onPrimary = callbacks.onShare,
                        onCancel = callbacks.onCancel,
                    )
                }
                DiagnosticExportPhase.VALIDATING_SHARE -> ExportProgress(
                    stringResource(R.string.settings_validating_export),
                )
                DiagnosticExportPhase.HANDED_OFF -> Column(
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                ) {
                    Text(stringResource(R.string.settings_export_handed_off))
                    state.failureMessage?.let {
                        Text(isolate(it), color = MaterialTheme.colorScheme.error)
                    }
                    Button(
                        onClick = callbacks.onCancel,
                        modifier = Modifier.fillMaxWidth().heightIn(min = MjSizes.minimumTouchTarget),
                    ) { Text(stringResource(R.string.settings_done)) }
                }
                DiagnosticExportPhase.CREATE_FAILED,
                DiagnosticExportPhase.SHARE_FAILED,
                -> Column(
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                ) {
                    Text(
                        stringResource(
                            if (state.phase == DiagnosticExportPhase.CREATE_FAILED) {
                                R.string.settings_export_failed
                            } else {
                                R.string.settings_export_share_failed
                            },
                        ),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    state.failureMessage?.let {
                        Text(isolate(it), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    ExportReviewActions(
                        primaryLabel = stringResource(R.string.settings_try_again),
                        onPrimary = callbacks.onRetry,
                        onCancel = callbacks.onCancel,
                    )
                }
                DiagnosticExportPhase.EXITING -> ExportProgress(
                    stringResource(R.string.settings_leaving_export),
                )
                DiagnosticExportPhase.CLEANUP_FAILED -> Column(
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                ) {
                    Text(
                        stringResource(R.string.settings_cleanup_failed),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    state.failureMessage?.let {
                        Text(isolate(it), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                    ) {
                        OutlinedButton(
                            onClick = callbacks.onLeaveAnyway,
                            modifier = Modifier.weight(1f).heightIn(min = MjSizes.minimumTouchTarget),
                        ) { Text(stringResource(R.string.settings_leave_anyway)) }
                        Button(
                            onClick = callbacks.onRetry,
                            modifier = Modifier.weight(1f).heightIn(min = MjSizes.minimumTouchTarget),
                        ) { Text(stringResource(R.string.settings_retry_cleanup)) }
                    }
                }
                DiagnosticExportPhase.NAVIGATION_FAILED -> Column(
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                ) {
                    Text(
                        stringResource(R.string.settings_navigation_failed),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    if (state.cleanupLeftToExpiry) {
                        Text(stringResource(R.string.settings_cleanup_left_to_expiry))
                    }
                    Button(
                        onClick = callbacks.onRetry,
                        modifier = Modifier.fillMaxWidth().heightIn(min = MjSizes.minimumTouchTarget),
                    ) { Text(stringResource(R.string.settings_try_back_again)) }
                }
            }
        }
    }
}

@Composable
private fun ExportProgress(message: String) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
    ) {
        CircularProgressIndicator()
        Text(message)
    }
}

@Composable
private fun ExportReviewActions(primaryLabel: String, onPrimary: () -> Unit, onCancel: () -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm)) {
        OutlinedButton(onClick = onCancel, modifier = Modifier.weight(1f).heightIn(min = MjSizes.minimumTouchTarget)) {
            Text(stringResource(R.string.settings_cancel))
        }
        Button(onClick = onPrimary, modifier = Modifier.weight(1f).heightIn(min = MjSizes.minimumTouchTarget)) {
            Text(primaryLabel)
        }
    }
}

@Composable
private fun DiagnosticFact(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(isolate(value), style = MaterialTheme.typography.bodyLarge)
    }
}

@Composable
private fun CategoryHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
}

@Composable
private fun CategoryRow(text: String) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = MjSizes.minimumTouchTarget),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
    ) {
        Icon(
            imageVector = Icons.Filled.Circle,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(MjSpacing.xs),
        )
        Text(text, modifier = Modifier.weight(1f))
    }
}

private val DiagnosticExportIncludedCategory.labelResource: Int
    get() = when (this) {
        DiagnosticExportIncludedCategory.MANIFEST -> R.string.settings_include_manifest
        DiagnosticExportIncludedCategory.STRUCTURED_EVENTS -> R.string.settings_include_events
        DiagnosticExportIncludedCategory.SANITIZED_PROCESS_EXIT_EVIDENCE -> R.string.settings_include_exit
        DiagnosticExportIncludedCategory.UNRESOLVED_OPERATION_PHASES -> R.string.settings_include_operations
        DiagnosticExportIncludedCategory.ALLOWLISTED_APP_BUILD_DEVICE_FACTS -> R.string.settings_include_device
        DiagnosticExportIncludedCategory.EXPORT_REVIEW_DECLARATION -> R.string.settings_include_review
    }

private val DiagnosticExportExcludedCategory.labelResource: Int
    get() = when (this) {
        DiagnosticExportExcludedCategory.MEDIA_BYTES -> R.string.settings_exclude_media_bytes
        DiagnosticExportExcludedCategory.THUMBNAILS_AND_PREVIEWS -> R.string.settings_exclude_previews
        DiagnosticExportExcludedCategory.FILENAMES -> R.string.settings_exclude_filenames
        DiagnosticExportExcludedCategory.FILE_PATHS -> R.string.settings_exclude_paths
        DiagnosticExportExcludedCategory.CONTENT_URIS -> R.string.settings_exclude_content_uris
        DiagnosticExportExcludedCategory.CAPTIONS -> R.string.settings_exclude_captions
        DiagnosticExportExcludedCategory.SEARCH_TEXT -> R.string.settings_exclude_search_text
        DiagnosticExportExcludedCategory.USER_ENTERED_TEXT -> R.string.settings_exclude_user_text
        DiagnosticExportExcludedCategory.MEDIA_METADATA_VALUES -> R.string.settings_exclude_metadata
        DiagnosticExportExcludedCategory.EXCEPTION_MESSAGES -> R.string.settings_exclude_exception_messages
        DiagnosticExportExcludedCategory.CLIPBOARD_CONTENT -> R.string.settings_exclude_clipboard
        DiagnosticExportExcludedCategory.SHARE_TARGETS -> R.string.settings_exclude_share_targets
        DiagnosticExportExcludedCategory.RAW_SYSTEM_TRACES -> R.string.settings_exclude_raw_traces
        DiagnosticExportExcludedCategory.RAW_MEDIA_KEYS -> R.string.settings_exclude_media_keys
        DiagnosticExportExcludedCategory.RAW_HMAC_KEY_MATERIAL -> R.string.settings_exclude_hmac_keys
    }

private fun isolate(value: String): String = BidiFormatter.getInstance().unicodeWrap(value)
