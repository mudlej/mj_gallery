package com.mudlej.mjgallery.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjGroupRowGap
import com.mudlej.mjgallery.design.MjGroupedRow
import com.mudlej.mjgallery.design.MjHeaderSettle
import com.mudlej.mjgallery.design.MjIcon
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLargeHeader
import com.mudlej.mjgallery.design.MjShape
import com.mudlej.mjgallery.design.MjShapeIcon
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.mjGroupPosition
import com.mudlej.mjgallery.design.mjUnderHeader
import com.mudlej.mjgallery.design.rememberMjHeaderScroll
import com.mudlej.mjgallery.domain.navigation.SettingsPage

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
    val searching = query.trim().isNotEmpty()
    val title = stringResource(R.string.settings_title)
    val headerScroll = rememberMjHeaderScroll()
    val listState = rememberLazyListState()
    MjHeaderSettle(headerScroll, listState)

    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(title, callbacks.onBack, headerScroll::collapsed)
        Box(modifier = Modifier.weight(1f).clipToBounds()) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(start = MjSpacing.md, end = MjSpacing.md, bottom = MjSpacing.lg),
                modifier = Modifier.fillMaxSize().mjUnderHeader(headerScroll),
            ) {
                item(key = "search") {
                    SettingsSearchField(
                        query = query,
                        onQueryChanged = callbacks.onQueryChanged,
                        onClear = callbacks.onClearQuery,
                        modifier = Modifier.padding(bottom = MjSpacing.md),
                    )
                }
                if (!searching) {
                    itemsIndexed(
                        items = SettingsCatalog.landingItems,
                        key = { _, item -> item.destination.toString() },
                    ) { index, item ->
                        MjGroupedRow(
                            title = stringResource(item.titleResource),
                            supporting = stringResource(item.summaryResource),
                            position = mjGroupPosition(index, SettingsCatalog.landingItems.size),
                            modifier = Modifier.padding(top = if (index > 0) MjGroupRowGap else 0.dp),
                            leading = { DestinationIcon(item.destination, index) },
                            trailing = { SettingsChevron() },
                            onClick = { callbacks.onOpenDestination(item.destination) },
                        )
                    }
                } else if (results.isEmpty()) {
                    item(key = "empty") { NoSettingsFound() }
                } else {
                    itemsIndexed(
                        items = results,
                        key = { _, result -> "${result.item.destination}-${result.item.titleResource}" },
                    ) { index, result ->
                        SettingsRow(
                            position = mjGroupPosition(index, results.size),
                            modifier = Modifier.padding(top = if (index > 0) MjGroupRowGap else 0.dp),
                            interaction = Modifier.clickable(role = Role.Button) {
                                callbacks.onOpenDestination(result.item.destination)
                            },
                            trailing = { SettingsChevron() },
                        ) {
                            Text(
                                text = result.categoryTitle,
                                style = MaterialTheme.typography.labelLargeEmphasized,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            SettingsRowTitle(result.title)
                            SettingsRowSupporting(result.summary)
                        }
                    }
                }
            }
            MjLargeHeader(
                title = title,
                supporting = if (searching && results.isNotEmpty()) {
                    pluralStringResource(R.plurals.settings_results, results.size, results.size)
                } else {
                    null
                },
                scroll = headerScroll,
            )
        }
    }
}

@Composable
private fun DestinationIcon(destination: SettingsHubDestination, index: Int) {
    val scheme = MaterialTheme.colorScheme
    val (container, content) = when (index % 3) {
        0 -> scheme.primaryContainer to scheme.onPrimaryContainer
        1 -> scheme.secondaryContainer to scheme.onSecondaryContainer
        else -> scheme.tertiaryContainer to scheme.onTertiaryContainer
    }
    MjShapeIcon(
        icon = when (destination) {
            is SettingsHubDestination.Page -> when (destination.page) {
                SettingsPage.GENERAL -> Icons.Rounded.Tune
                SettingsPage.APPEARANCE -> Icons.Rounded.Palette
                SettingsPage.BROWSING -> Icons.Rounded.GridView
                SettingsPage.VIEWER -> Icons.Rounded.PlayCircle
                SettingsPage.SHARING -> Icons.Rounded.Share
            }
            SettingsHubDestination.Diagnostics -> Icons.Rounded.MonitorHeart
            SettingsHubDestination.About -> Icons.Rounded.Info
        },
        shape = when (destination) {
            is SettingsHubDestination.Page -> when (destination.page) {
                SettingsPage.GENERAL -> MjShape.COOKIE6
                SettingsPage.APPEARANCE -> MjShape.COOKIE9
                SettingsPage.BROWSING -> MjShape.CLOVER4
                SettingsPage.VIEWER -> MjShape.COOKIE4
                SettingsPage.SHARING -> MjShape.COOKIE7
            }
            SettingsHubDestination.Diagnostics -> MjShape.CLOVER4
            SettingsHubDestination.About -> MjShape.PENTAGON
        },
        container = container,
        content = content,
        size = 44.dp,
    )
}

@Composable
private fun NoSettingsFound() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.lg, vertical = MjSpacing.xl),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(MjSpacing.xs),
    ) {
        MjShapeIcon(
            icon = Icons.Rounded.SearchOff,
            shape = MjShape.COOKIE12,
            container = MaterialTheme.colorScheme.secondaryContainer,
            content = MaterialTheme.colorScheme.onSecondaryContainer,
            size = 88.dp,
            iconSize = 40.dp,
            modifier = Modifier.padding(bottom = MjSpacing.xs),
        )
        Text(
            text = stringResource(R.string.settings_no_results),
            style = MaterialTheme.typography.titleLargeEmphasized,
            color = MaterialTheme.colorScheme.onSurface,
            textAlign = TextAlign.Center,
        )
        Text(
            text = stringResource(R.string.settings_no_results_message),
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SettingsSearchField(
    query: String,
    onQueryChanged: (String) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val searchLabel = stringResource(R.string.settings_search)
    TextField(
        value = query,
        onValueChange = onQueryChanged,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = MjSizes.preferredTouchTarget)
            .semantics { contentDescription = searchLabel },
        singleLine = true,
        shape = CircleShape,
        textStyle = MaterialTheme.typography.bodyLarge,
        placeholder = { Text(searchLabel) },
        leadingIcon = {
            MjIcon(
                glyph = MjIconGlyph.SEARCH,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = MjSpacing.xxs),
            )
        },
        trailingIcon = if (query.isNotEmpty()) {
            {
                IconButton(
                    onClick = onClear,
                    shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.padding(end = MjSpacing.xxs),
                ) {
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
