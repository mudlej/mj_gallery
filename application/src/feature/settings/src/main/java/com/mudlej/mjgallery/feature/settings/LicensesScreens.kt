package com.mudlej.mjgallery.feature.settings

import android.text.BidiFormatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjGroupPosition
import com.mudlej.mjgallery.design.MjGroupRowGap
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.mjGroupPosition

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
