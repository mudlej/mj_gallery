package com.mudlej.mjgallery.feature.settings

import android.text.BidiFormatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjGroupPosition
import com.mudlej.mjgallery.design.MjGroupRowGap
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjShape
import com.mudlej.mjgallery.design.MjShapeIcon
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
                title = null,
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
    val scheme = MaterialTheme.colorScheme
    var detailsVisible by rememberSaveable { mutableStateOf(false) }
    LazyColumn(contentPadding = SettingsPagePadding) {
        content.failureMessage?.let { message ->
            item(key = "failure") {
                SettingsPanel(
                    modifier = Modifier.padding(bottom = MjSpacing.sm),
                    container = scheme.errorContainer,
                ) {
                    Text(text = isolate(message), color = scheme.onErrorContainer)
                    OutlinedButton(
                        onClick = callbacks.onRetry,
                        shapes = ButtonDefaults.shapes(),
                        enabled = !content.actionInProgress,
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = scheme.onErrorContainer),
                        modifier = Modifier
                            .align(Alignment.End)
                            .heightIn(min = MjSizes.minimumTouchTarget),
                    ) { Text(stringResource(R.string.settings_try_again)) }
                }
            }
        }
        item(key = "intro") {
            SettingsRow(
                position = MjGroupPosition.SINGLE,
                leading = {
                    MjShapeIcon(
                        icon = Icons.Rounded.Shield,
                        shape = MjShape.COOKIE7,
                        container = scheme.tertiaryContainer,
                        content = scheme.onTertiaryContainer,
                        size = 44.dp,
                    )
                },
            ) {
                Text(
                    stringResource(R.string.settings_diagnostics_intro),
                    style = MaterialTheme.typography.bodyLarge,
                    color = scheme.onSurface,
                )
            }
        }
        item(key = "actions") {
            Row(
                modifier = Modifier.padding(top = MjSpacing.sm),
                horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
            ) {
                OutlinedButton(
                    onClick = callbacks.onClear,
                    shapes = ButtonDefaults.shapes(),
                    enabled = content.clearEnabled,
                    modifier = Modifier.weight(1f).heightIn(min = MjSizes.preferredTouchTarget),
                ) { Text(stringResource(R.string.settings_clear_diagnostics), textAlign = TextAlign.Center) }
                Button(
                    onClick = callbacks.onReviewExport,
                    shapes = ButtonDefaults.shapes(),
                    enabled = content.exportEnabled,
                    modifier = Modifier.weight(1f).heightIn(min = MjSizes.preferredTouchTarget),
                ) { Text(stringResource(R.string.settings_review_export), textAlign = TextAlign.Center) }
            }
        }
        if (content.actionInProgress) {
            item(key = "progress") {
                SettingsProgress(
                    message = stringResource(R.string.settings_diagnostics_action_in_progress),
                    modifier = Modifier.padding(top = MjSpacing.sm),
                )
            }
        }
        item(key = "details") {
            Column(
                modifier = Modifier.padding(top = MjSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(MjGroupRowGap),
            ) {
                val toggleLabel = stringResource(
                    if (detailsVisible) R.string.settings_diagnostics_details_hide
                    else R.string.settings_diagnostics_details_show,
                )
                SettingsRow(
                    position = if (detailsVisible) MjGroupPosition.FIRST else MjGroupPosition.SINGLE,
                    modifier = Modifier.testTag("diagnostics-details-toggle"),
                    interaction = Modifier.clickable(onClickLabel = toggleLabel, role = Role.Button) {
                        detailsVisible = !detailsVisible
                    },
                    leading = { HealthIcon(content.health) },
                    trailing = {
                        Icon(
                            imageVector = if (detailsVisible) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = scheme.onSurfaceVariant,
                        )
                    },
                ) {
                    SettingsRowTitle(stringResource(R.string.settings_diagnostics_details))
                    SettingsRowSupporting(stringResource(R.string.settings_retained_size, isolate(content.retainedSize)))
                }
                if (detailsVisible) {
                    DiagnosticFact(
                        stringResource(R.string.settings_diagnostic_health),
                        stringResource(
                            when (content.health) {
                                DiagnosticHealth.HEALTHY -> R.string.settings_health_healthy
                                DiagnosticHealth.DEGRADED -> R.string.settings_health_degraded
                                DiagnosticHealth.UNAVAILABLE -> R.string.settings_health_unavailable
                            },
                        ),
                        MjGroupPosition.MIDDLE,
                    )
                    DiagnosticFact(
                        stringResource(R.string.settings_retained_period),
                        content.retainedPeriod,
                        MjGroupPosition.MIDDLE,
                    )
                    DiagnosticFact(
                        stringResource(R.string.settings_last_exit),
                        content.lastExitCategory ?: stringResource(R.string.settings_no_exit),
                        if (content.eventCounts.isEmpty()) MjGroupPosition.LAST else MjGroupPosition.MIDDLE,
                    )
                    content.eventCounts.forEachIndexed { index, count ->
                        SettingsRow(
                            position = if (index == content.eventCounts.lastIndex) {
                                MjGroupPosition.LAST
                            } else {
                                MjGroupPosition.MIDDLE
                            },
                            trailing = { CountPill(isolate(count.localizedCount)) },
                        ) {
                            Text(
                                text = isolate(count.label),
                                style = MaterialTheme.typography.bodyLarge,
                                color = scheme.onSurface,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HealthIcon(health: DiagnosticHealth) {
    val scheme = MaterialTheme.colorScheme
    val icon: ImageVector
    val shape: MjShape
    val container: Color
    val tint: Color
    when (health) {
        DiagnosticHealth.HEALTHY -> {
            icon = Icons.Rounded.Favorite
            shape = MjShape.COOKIE9
            container = scheme.primaryContainer
            tint = scheme.onPrimaryContainer
        }
        DiagnosticHealth.DEGRADED -> {
            icon = Icons.Rounded.WarningAmber
            shape = MjShape.SOFT_BURST
            container = scheme.tertiaryContainer
            tint = scheme.onTertiaryContainer
        }
        DiagnosticHealth.UNAVAILABLE -> {
            icon = Icons.Rounded.ErrorOutline
            shape = MjShape.SOFT_BURST
            container = scheme.errorContainer
            tint = scheme.onErrorContainer
        }
    }
    MjShapeIcon(icon = icon, shape = shape, container = container, content = tint, size = 52.dp, iconSize = 26.dp)
}

@Composable
private fun CountPill(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLargeEmphasized,
        color = MaterialTheme.colorScheme.onSecondaryContainer,
        modifier = Modifier
            .background(MaterialTheme.colorScheme.secondaryContainer, CircleShape)
            .padding(horizontal = MjSpacing.sm, vertical = MjSpacing.xxs),
    )
}

@Composable
fun DiagnosticExportReviewScreen(
    state: DiagnosticExportReviewState,
    callbacks: DiagnosticExportReviewCallbacks,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    var allExcludedVisible by rememberSaveable { mutableStateOf(false) }
    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.settings_export_title), callbacks.onCancel)
        DiagnosticExportReviewFooter(state, callbacks)
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = SettingsPagePadding,
            verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
        ) {
            item {
                SettingsRow(
                    position = MjGroupPosition.SINGLE,
                    leading = {
                        MjShapeIcon(
                            icon = Icons.Rounded.Shield,
                            shape = MjShape.COOKIE7,
                            container = scheme.tertiaryContainer,
                            content = scheme.onTertiaryContainer,
                            size = 44.dp,
                        )
                    },
                ) {
                    Text(
                        stringResource(R.string.settings_export_explanation),
                        style = MaterialTheme.typography.bodyLarge,
                        color = scheme.onSurface,
                    )
                }
            }
            item {
                SettingsPanel {
                    SettingsPanelTitle(stringResource(R.string.settings_included))
                    Column {
                        state.review.includedCategories.forEach { category ->
                            CategoryRow(stringResource(category.labelResource), Icons.Rounded.Check, scheme.primary)
                        }
                    }
                }
            }
            item {
                val excluded = state.review.excludedCategories
                val shown = if (allExcludedVisible) excluded else excluded.take(COLLAPSED_EXCLUDED_COUNT)
                SettingsPanel {
                    SettingsPanelTitle(stringResource(R.string.settings_excluded))
                    Column {
                        shown.forEach { category ->
                            CategoryRow(stringResource(category.labelResource), Icons.Rounded.Block, scheme.outline)
                        }
                    }
                    if (excluded.size > COLLAPSED_EXCLUDED_COUNT) {
                        TextButton(
                            onClick = { allExcludedVisible = !allExcludedVisible },
                            shapes = ButtonDefaults.shapes(),
                            modifier = Modifier
                                .testTag("diagnostic-export-excluded-toggle")
                                .heightIn(min = MjSizes.minimumTouchTarget),
                        ) {
                            Text(
                                if (allExcludedVisible) {
                                    stringResource(R.string.settings_show_fewer)
                                } else {
                                    stringResource(R.string.settings_show_all, excluded.size)
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

private const val COLLAPSED_EXCLUDED_COUNT = 5

@Composable
private fun DiagnosticExportReviewFooter(
    state: DiagnosticExportReviewState,
    callbacks: DiagnosticExportReviewCallbacks,
) {
    val scheme = MaterialTheme.colorScheme
    val failed = state.phase in FailedPhases
    SettingsPanel(
        modifier = Modifier.padding(horizontal = MjSpacing.md, vertical = MjSpacing.xs),
        container = if (failed) scheme.errorContainer else scheme.surfaceContainerHigh,
    ) {
        val detail = if (failed) scheme.onErrorContainer else scheme.onSurfaceVariant
        when (state.phase) {
            DiagnosticExportPhase.REVIEW -> ExportReviewActions(
                primaryLabel = stringResource(R.string.settings_create_export),
                onPrimary = callbacks.onCreateExport,
                onCancel = callbacks.onCancel,
            )
            DiagnosticExportPhase.CREATING -> {
                ExportProgress(stringResource(R.string.settings_creating_export))
                OutlinedButton(
                    onClick = callbacks.onCancel,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .heightIn(min = MjSizes.minimumTouchTarget),
                ) {
                    Text(stringResource(R.string.settings_cancel))
                }
            }
            DiagnosticExportPhase.READY_TO_SHARE -> {
                FooterTitle(stringResource(R.string.settings_export_ready), scheme.onSurface)
                ExportReviewActions(
                    primaryLabel = stringResource(R.string.settings_share),
                    onPrimary = callbacks.onShare,
                    onCancel = callbacks.onCancel,
                )
            }
            DiagnosticExportPhase.VALIDATING_SHARE -> ExportProgress(
                stringResource(R.string.settings_validating_export),
            )
            DiagnosticExportPhase.HANDED_OFF -> {
                Text(stringResource(R.string.settings_export_handed_off), color = scheme.onSurface)
                state.failureMessage?.let {
                    Text(isolate(it), color = scheme.error)
                }
                Button(
                    onClick = callbacks.onCancel,
                    shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth().heightIn(min = MjSizes.minimumTouchTarget),
                ) { Text(stringResource(R.string.settings_done)) }
            }
            DiagnosticExportPhase.CREATE_FAILED,
            DiagnosticExportPhase.SHARE_FAILED,
            -> {
                FooterTitle(
                    stringResource(
                        if (state.phase == DiagnosticExportPhase.CREATE_FAILED) {
                            R.string.settings_export_failed
                        } else {
                            R.string.settings_export_share_failed
                        },
                    ),
                    scheme.onErrorContainer,
                )
                state.failureMessage?.let {
                    Text(isolate(it), color = detail)
                }
                ExportReviewActions(
                    primaryLabel = stringResource(R.string.settings_try_again),
                    onPrimary = callbacks.onRetry,
                    onCancel = callbacks.onCancel,
                    onError = true,
                )
            }
            DiagnosticExportPhase.EXITING -> ExportProgress(
                stringResource(R.string.settings_leaving_export),
            )
            DiagnosticExportPhase.CLEANUP_FAILED -> {
                FooterTitle(stringResource(R.string.settings_cleanup_failed), scheme.onErrorContainer)
                state.failureMessage?.let {
                    Text(isolate(it), color = detail)
                }
                ExportReviewActions(
                    primaryLabel = stringResource(R.string.settings_retry_cleanup),
                    onPrimary = callbacks.onRetry,
                    onCancel = callbacks.onLeaveAnyway,
                    cancelLabel = stringResource(R.string.settings_leave_anyway),
                    onError = true,
                )
            }
            DiagnosticExportPhase.NAVIGATION_FAILED -> {
                FooterTitle(stringResource(R.string.settings_navigation_failed), scheme.onErrorContainer)
                if (state.cleanupLeftToExpiry) {
                    Text(stringResource(R.string.settings_cleanup_left_to_expiry), color = detail)
                }
                Button(
                    onClick = callbacks.onRetry,
                    shapes = ButtonDefaults.shapes(),
                    colors = ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError),
                    modifier = Modifier.fillMaxWidth().heightIn(min = MjSizes.minimumTouchTarget),
                ) { Text(stringResource(R.string.settings_try_back_again)) }
            }
        }
    }
}

private val FailedPhases = setOf(
    DiagnosticExportPhase.CREATE_FAILED,
    DiagnosticExportPhase.SHARE_FAILED,
    DiagnosticExportPhase.CLEANUP_FAILED,
    DiagnosticExportPhase.NAVIGATION_FAILED,
)

@Composable
private fun FooterTitle(text: String, color: Color) {
    Text(text, style = MaterialTheme.typography.titleMediumEmphasized, color = color)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ExportProgress(message: String) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MjSpacing.xs),
    ) {
        LoadingIndicator(modifier = Modifier.size(56.dp))
        Text(message, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center)
    }
}

@Composable
private fun ExportReviewActions(
    primaryLabel: String,
    onPrimary: () -> Unit,
    onCancel: () -> Unit,
    cancelLabel: String = stringResource(R.string.settings_cancel),
    onError: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm)) {
        OutlinedButton(
            onClick = onCancel,
            shapes = ButtonDefaults.shapes(),
            colors = if (onError) {
                ButtonDefaults.outlinedButtonColors(contentColor = scheme.onErrorContainer)
            } else {
                ButtonDefaults.outlinedButtonColors()
            },
            modifier = Modifier.weight(1f).heightIn(min = MjSizes.preferredTouchTarget),
        ) {
            Text(cancelLabel, textAlign = TextAlign.Center)
        }
        Button(
            onClick = onPrimary,
            shapes = ButtonDefaults.shapes(),
            colors = if (onError) {
                ButtonDefaults.buttonColors(containerColor = scheme.error, contentColor = scheme.onError)
            } else {
                ButtonDefaults.buttonColors()
            },
            modifier = Modifier.weight(1f).heightIn(min = MjSizes.preferredTouchTarget),
        ) {
            Text(primaryLabel, textAlign = TextAlign.Center)
        }
    }
}

@Composable
private fun DiagnosticFact(label: String, value: String, position: MjGroupPosition) {
    SettingsRow(position = position) {
        FactLabel(label)
        Text(
            text = isolate(value),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun FactLabel(text: String) {
    Text(text, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun CategoryRow(text: String, icon: ImageVector, tint: Color) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(vertical = MjSpacing.xxs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(20.dp),
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f),
        )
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
