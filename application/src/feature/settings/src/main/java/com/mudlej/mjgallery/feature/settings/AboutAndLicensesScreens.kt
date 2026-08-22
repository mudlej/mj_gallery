package com.mudlej.mjgallery.feature.settings

import android.text.BidiFormatter
import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing

@Composable
fun AboutScreen(
    state: AboutState,
    callbacks: AboutCallbacks,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.settings_about), callbacks.onBack)
        LazyColumn(contentPadding = PaddingValues(MjSpacing.md), verticalArrangement = Arrangement.spacedBy(MjSpacing.lg)) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(MjSpacing.xs)) {
                    Text(isolate(state.appName), style = MaterialTheme.typography.headlineMedium)
                    LabeledValue(stringResource(R.string.settings_version), state.versionName)
                    LabeledValue(stringResource(R.string.settings_build), state.buildIdentifier)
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
                message = isolate(content.message),
                onRetry = callbacks.onRetry,
                modifier = Modifier.fillMaxSize(),
            )
            is LicensesContent.Ready -> LazyColumn(
                contentPadding = PaddingValues(vertical = MjSpacing.xs),
            ) {
                items(content.entries, key = { it.stableId }) { entry ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { callbacks.onOpenLicense(entry.stableId) },
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = MjSpacing.md, vertical = MjSpacing.sm),
                            verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs),
                        ) {
                            Text(isolate(entry.componentName), style = MaterialTheme.typography.titleMedium)
                            Text(isolate(entry.exactVersionOrRevision), style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(isolate(entry.licenseName), style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary)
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
) {
    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(isolate(entry.componentName), callbacks.onBack)
        LazyColumn(
            contentPadding = PaddingValues(MjSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MjSpacing.md),
        ) {
            item { LabeledValue(stringResource(R.string.settings_license_version), entry.exactVersionOrRevision) }
            item { LabeledValue(stringResource(R.string.settings_license_copyright), entry.copyrightNotice) }
            item { LabeledValue(stringResource(R.string.settings_license), entry.licenseName) }
            item {
                Column {
                    Text(stringResource(R.string.settings_license_source), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    TextButton(
                        onClick = { callbacks.onOpenSource(entry.sourceUrl) },
                        modifier = Modifier.heightIn(min = MjSizes.minimumTouchTarget),
                    ) { Text(isolate(entry.sourceUrl)) }
                }
            }
            item {
                SelectionContainer {
                    Text(entry.licenseText, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ActionRow(title: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = MjSizes.preferredTouchTarget)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = MjSpacing.md, vertical = MjSpacing.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, style = MaterialTheme.typography.titleMedium)
    }
}

@Composable
private fun LabeledValue(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs)) {
        Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(isolate(value), style = MaterialTheme.typography.bodyLarge)
    }
}

private fun isolate(value: String): String = BidiFormatter.getInstance().unicodeWrap(value)
