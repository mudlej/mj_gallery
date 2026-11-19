package com.mudlej.mjgallery.feature.settings

import androidx.activity.compose.BackHandler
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
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import com.mudlej.mjgallery.design.MjIcon
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing

@Composable
fun SettingsHubScreen(
    state: SettingsHubState,
    callbacks: SettingsHubCallbacks,
    modifier: Modifier = Modifier,
) {
    val query = state.query
    BackHandler(onBack = callbacks.onBack)
    val resolvedSearchItems = SettingsCatalog.searchItems.map { item ->
        ResolvedSettingsSearchItem(
            item = item,
            title = stringResource(item.titleResource),
            summary = stringResource(item.summaryResource),
            categoryTitle = stringResource(item.categoryTitleResource),
            keywords = stringResource(item.keywordsResource),
        )
    }
    val results = filterSettingsCatalog(query, resolvedSearchItems)

    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(stringResource(R.string.settings_title), callbacks.onBack)
        SettingsSearchField(
            query = query,
            onQueryChanged = callbacks.onQueryChanged,
            onClear = callbacks.onClearQuery,
        )
        LazyColumn(
            contentPadding = PaddingValues(top = MjSpacing.sm, bottom = MjSpacing.lg),
            verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
            modifier = Modifier.fillMaxSize(),
        ) {
            if (query.trim().isEmpty()) {
                items(
                    items = SettingsCatalog.landingItems,
                    key = { it.destination.toString() },
                ) { item ->
                    SettingsLink(
                        title = stringResource(item.titleResource),
                        summary = stringResource(item.summaryResource),
                        onClick = { callbacks.onOpenDestination(item.destination) },
                    )
                }
            } else if (results.isEmpty()) {
                item(key = "empty") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = MjSpacing.lg, vertical = MjSpacing.xl),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(MjSpacing.xs),
                    ) {
                        Text(
                            text = stringResource(R.string.settings_no_results),
                            style = MaterialTheme.typography.titleMedium,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            text = stringResource(R.string.settings_no_results_message),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            } else {
                items(
                    items = results,
                    key = { "${it.item.destination}-${it.item.titleResource}" },
                ) { result ->
                    SettingsLink(
                        title = result.title,
                        summary = result.summary,
                        breadcrumb = result.categoryTitle,
                        onClick = { callbacks.onOpenDestination(result.item.destination) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SettingsSearchField(
    query: String,
    onQueryChanged: (String) -> Unit,
    onClear: () -> Unit,
) {
    TextField(
        value = query,
        onValueChange = onQueryChanged,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md, vertical = MjSpacing.sm),
        singleLine = true,
        shape = MaterialTheme.shapes.extraLarge,
        placeholder = { Text(stringResource(R.string.settings_search)) },
        leadingIcon = {
            MjIcon(
                glyph = MjIconGlyph.SEARCH,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(onClick = onClear) {
                    MjIcon(
                        glyph = MjIconGlyph.CLEAR,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        contentDescription = stringResource(R.string.settings_clear_search),
                    )
                }
            }
        } else {
            null
        },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun SettingsLink(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    breadcrumb: String? = null,
) {
    SettingsActionCard(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md)
            .heightIn(min = MjSizes.preferredTouchTarget),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = MjSpacing.md, vertical = MjSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                breadcrumb?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Text(title, style = MaterialTheme.typography.titleMedium)
                summary?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            MjIcon(
                glyph = MjIconGlyph.CHEVRON_FORWARD,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
