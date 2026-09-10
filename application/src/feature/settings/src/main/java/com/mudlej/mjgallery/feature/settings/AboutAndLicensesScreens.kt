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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Alignment
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextDirection
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjIcon
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjSpacing

@Composable
fun AboutScreen(
    state: AboutState,
    callbacks: AboutCallbacks,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.settings_about), callbacks.onBack)
        LazyColumn(contentPadding = PaddingValues(MjSpacing.md), verticalArrangement = Arrangement.spacedBy(MjSpacing.md)) {
            item {
                SettingsCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(MjSpacing.md),
                        verticalArrangement = Arrangement.spacedBy(MjSpacing.xs),
                    ) {
                        Text(isolate(state.appName), style = MaterialTheme.typography.headlineMedium)
                        LabeledValue(stringResource(R.string.settings_version), state.versionName)
                        LabeledValue(stringResource(R.string.settings_build), state.buildIdentifier)
                    }
                }
            }
            item {
                ActionRow(
                    title = stringResource(R.string.settings_open_source_licenses),
                    onClick = callbacks.onOpenLicenses,
                )
            }
            item {
                ActionRow(
                    title = stringResource(R.string.settings_diagnostics),
                    onClick = callbacks.onOpenDiagnostics,
                )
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
                contentPadding = PaddingValues(MjSpacing.md),
                verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
            ) {
                items(content.entries, key = { it.stableId }) { entry ->
                    SettingsActionCard(
                        onClick = { callbacks.onOpenLicense(entry.stableId) },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(MjSpacing.md),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs),
                            ) {
                                Text(isolate(entry.componentName), style = MaterialTheme.typography.titleMedium)
                                Text(
                                    isolate(entry.exactVersionOrRevision),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(isolate(entry.licenseName), style = MaterialTheme.typography.labelMedium)
                            }
                            MjIcon(
                                glyph = MjIconGlyph.CHEVRON_FORWARD,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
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
    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(isolate(entry.componentName), callbacks.onBack)
        LazyColumn(
            contentPadding = PaddingValues(MjSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MjSpacing.md),
        ) {
            sourceFailure?.let { failure ->
                item {
                    SettingsCard(modifier = Modifier.fillMaxWidth()) {
                        Text(
                            text = stringResource(
                                when (failure) {
                                    LicenseSourceFailure.NO_HANDLER -> R.string.settings_license_source_no_handler
                                    LicenseSourceFailure.SECURITY_REJECTED -> R.string.settings_license_source_rejected
                                },
                            ),
                            color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.padding(MjSpacing.md),
                        )
                    }
                }
            }
            item {
                LabeledValueCard(stringResource(R.string.settings_license_version), entry.exactVersionOrRevision)
            }
            item {
                LabeledValueCard(stringResource(R.string.settings_license_copyright), entry.copyrightNotice)
            }
            item {
                LabeledValueCard(stringResource(R.string.settings_license), entry.licenseName)
            }
            item {
                SettingsCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(MjSpacing.md)) {
                        Text(
                            stringResource(R.string.settings_license_source),
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = { callbacks.onOpenSource(entry.sourceUrl) },
                            modifier = Modifier.heightIn(min = MjSizes.minimumTouchTarget),
                        ) { Text(isolate(entry.sourceUrl)) }
                    }
                }
            }
            item {
                SettingsCard(modifier = Modifier.fillMaxWidth()) {
                    SelectionContainer {
                        Text(
                            entry.licenseText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                textDirection = TextDirection.ContentOrLtr,
                            ),
                            modifier = Modifier.padding(MjSpacing.md),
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
private fun ActionRow(title: String, onClick: () -> Unit) {
    SettingsActionCard(
        onClick = onClick,
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MjSizes.preferredTouchTarget),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MjSpacing.md, vertical = MjSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
            MjIcon(
                glyph = MjIconGlyph.CHEVRON_FORWARD,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun LabeledValueCard(label: String, value: String) {
    SettingsCard(modifier = Modifier.fillMaxWidth()) {
        LabeledValue(label, value, Modifier.padding(MjSpacing.md))
    }
}

@Composable
private fun LabeledValue(label: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(isolate(value), style = MaterialTheme.typography.bodyLarge)
    }
}

private fun isolate(value: String): String = BidiFormatter.getInstance().unicodeWrap(value)
