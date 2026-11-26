package com.mudlej.mjgallery.feature.settings

import android.text.BidiFormatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjGroupPosition
import com.mudlej.mjgallery.design.MjGroupRowGap
import com.mudlej.mjgallery.design.MjGroupedRow
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjShape
import com.mudlej.mjgallery.design.MjShapeIcon
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.mjGroupPosition

@Composable
fun AboutScreen(
    state: AboutState,
    callbacks: AboutCallbacks,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.settings_about), callbacks.onBack)
        LazyColumn(contentPadding = SettingsPagePadding) {
            item {
                SettingsPanel(container = scheme.primaryContainer) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = MjSpacing.sm),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(MjSpacing.md),
                    ) {
                        MjShapeIcon(
                            icon = Icons.Rounded.PhotoLibrary,
                            shape = MjShape.COOKIE12,
                            container = scheme.onPrimaryContainer,
                            content = scheme.primaryContainer,
                            size = 96.dp,
                            iconSize = 44.dp,
                        )
                        Text(
                            text = isolate(state.appName),
                            style = MaterialTheme.typography.headlineMediumEmphasized,
                            color = scheme.onPrimaryContainer,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.semantics { heading() },
                        )
                    }
                }
            }
            item {
                Column(
                    modifier = Modifier.padding(top = MjSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MjGroupRowGap),
                ) {
                    LabeledValueRow(
                        stringResource(R.string.settings_version),
                        state.versionName,
                        MjGroupPosition.FIRST,
                    )
                    LabeledValueRow(
                        stringResource(R.string.settings_build),
                        state.buildIdentifier,
                        MjGroupPosition.LAST,
                    )
                }
            }
            item {
                Column(
                    modifier = Modifier.padding(top = MjSpacing.sm),
                    verticalArrangement = Arrangement.spacedBy(MjGroupRowGap),
                ) {
                    MjGroupedRow(
                        title = stringResource(R.string.settings_open_source_licenses),
                        position = MjGroupPosition.FIRST,
                        leading = {
                            MjShapeIcon(
                                icon = Icons.Rounded.Gavel,
                                shape = MjShape.COOKIE6,
                                container = scheme.secondaryContainer,
                                content = scheme.onSecondaryContainer,
                                size = 44.dp,
                            )
                        },
                        trailing = { SettingsChevron() },
                        onClick = callbacks.onOpenLicenses,
                    )
                    MjGroupedRow(
                        title = stringResource(R.string.settings_diagnostics),
                        position = MjGroupPosition.LAST,
                        leading = {
                            MjShapeIcon(
                                icon = Icons.Rounded.MonitorHeart,
                                shape = MjShape.CLOVER4,
                                container = scheme.tertiaryContainer,
                                content = scheme.onTertiaryContainer,
                                size = 44.dp,
                            )
                        },
                        trailing = { SettingsChevron() },
                        onClick = callbacks.onOpenDiagnostics,
                    )
                }
            }
        }
    }
}

@Composable
fun OpenSourceLicensesScreen(
    state: LicensesState,
    callbacks: LicensesCallbacks,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.settings_open_source_licenses), callbacks.onBack)
        when (val content = state.content) {
            LicensesContent.Loading -> MjLoadingState(
                status = stringResource(R.string.settings_loading_licenses),
                modifier = Modifier.fillMaxSize(),
            )
            is LicensesContent.Error -> MjErrorState(
                message = stringResource(R.string.settings_license_inventory_unavailable),
                onRetry = callbacks.onRetry,
                modifier = Modifier.fillMaxSize(),
            )
            is LicensesContent.Ready -> LazyColumn(
                contentPadding = SettingsPagePadding,
                verticalArrangement = Arrangement.spacedBy(MjGroupRowGap),
            ) {
                itemsIndexed(content.entries, key = { _, entry -> entry.stableId }) { index, entry ->
                    SettingsRow(
                        position = mjGroupPosition(index, content.entries.size),
                        interaction = Modifier.clickable(role = Role.Button) {
                            callbacks.onOpenLicense(entry.stableId)
                        },
                        trailing = { SettingsChevron() },
                    ) {
                        SettingsRowTitle(isolate(entry.componentName))
                        SettingsRowSupporting(isolate(entry.exactVersionOrRevision))
                        Text(
                            text = isolate(entry.licenseName),
                            style = MaterialTheme.typography.labelMediumEmphasized,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun OpenSourceLicenseDetailsScreen(
    entry: LicenseEntry,
    callbacks: LicenseDetailsCallbacks,
    modifier: Modifier = Modifier,
    sourceFailure: LicenseSourceFailure? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(isolate(entry.componentName), callbacks.onBack)
        LazyColumn(contentPadding = SettingsPagePadding) {
            sourceFailure?.let { failure ->
                item {
                    SettingsPanel(
                        modifier = Modifier.padding(bottom = MjSpacing.sm),
                        container = scheme.errorContainer,
                    ) {
                        Text(
                            text = stringResource(
                                when (failure) {
                                    LicenseSourceFailure.NO_HANDLER -> R.string.settings_license_source_no_handler
                                    LicenseSourceFailure.SECURITY_REJECTED -> R.string.settings_license_source_rejected
                                },
                            ),
                            color = scheme.onErrorContainer,
                        )
                    }
                }
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(MjGroupRowGap)) {
                    LabeledValueRow(
                        stringResource(R.string.settings_license_version),
                        entry.exactVersionOrRevision,
                        MjGroupPosition.FIRST,
                    )
                    LabeledValueRow(
                        stringResource(R.string.settings_license_copyright),
                        entry.copyrightNotice,
                        MjGroupPosition.MIDDLE,
                    )
                    LabeledValueRow(
                        stringResource(R.string.settings_license),
                        entry.licenseName,
                        MjGroupPosition.MIDDLE,
                    )
                    SettingsRow(
                        position = MjGroupPosition.LAST,
                        interaction = Modifier.clickable(role = Role.Button) {
                            callbacks.onOpenSource(entry.sourceUrl)
                        },
                        trailing = {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                tint = scheme.primary,
                            )
                        },
                    ) {
                        ValueLabel(stringResource(R.string.settings_license_source))
                        Text(
                            text = isolate(entry.sourceUrl),
                            style = MaterialTheme.typography.bodyLargeEmphasized,
                            color = scheme.primary,
                        )
                    }
                }
            }
            item {
                SettingsPanel(modifier = Modifier.padding(top = MjSpacing.sm)) {
                    SelectionContainer {
                        Text(
                            entry.licenseText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                textDirection = TextDirection.ContentOrLtr,
                            ),
                            color = scheme.onSurface,
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun OpenSourceLicenseDetailsRouteScreen(
    state: LicenseDetailsState,
    callbacks: LicenseDetailsCallbacks,
    modifier: Modifier = Modifier,
) {
    when (val content = state.content) {
        LicenseDetailsContent.Loading -> Column(modifier.fillMaxSize()) {
            SettingsHeader(stringResource(R.string.settings_open_source_licenses), callbacks.onBack)
            MjLoadingState(
                status = stringResource(R.string.settings_loading_licenses),
                modifier = Modifier.fillMaxSize(),
            )
        }
        LicenseDetailsContent.Error -> Column(modifier.fillMaxSize()) {
            SettingsHeader(stringResource(R.string.settings_open_source_licenses), callbacks.onBack)
            MjErrorState(
                message = stringResource(R.string.settings_license_inventory_unavailable),
                onRetry = callbacks.onRetry,
                modifier = Modifier.fillMaxSize(),
            )
        }
        is LicenseDetailsContent.Ready -> OpenSourceLicenseDetailsScreen(
            entry = content.entry,
            callbacks = callbacks,
            modifier = modifier,
            sourceFailure = content.sourceFailure,
        )
    }
}

@Composable
private fun LabeledValueRow(label: String, value: String, position: MjGroupPosition) {
    SettingsRow(position = position) {
        ValueLabel(label)
        Text(
            text = isolate(value),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
private fun ValueLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

private fun isolate(value: String): String = BidiFormatter.getInstance().unicodeWrap(value)
