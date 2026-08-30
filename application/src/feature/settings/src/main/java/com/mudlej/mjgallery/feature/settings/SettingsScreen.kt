package com.mudlej.mjgallery.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import com.mudlej.mjgallery.design.MjIcon
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.domain.navigation.AppearanceTarget
import com.mudlej.mjgallery.domain.preferences.AppLocale
import com.mudlej.mjgallery.domain.preferences.AppPalette
import com.mudlej.mjgallery.domain.preferences.AppTheme
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile

@Composable
fun SettingsHubScreen(
    callbacks: SettingsHubCallbacks,
    modifier: Modifier = Modifier,
) {
    var query by rememberSaveable { mutableStateOf("") }
    val navigateBack = {
        if (query.isNotEmpty()) query = "" else callbacks.onBack()
    }
    BackHandler(enabled = query.isNotEmpty()) { query = "" }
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
        SettingsHeader(stringResource(R.string.settings_title), navigateBack)
        SettingsSearchField(
            query = query,
            onQueryChanged = { query = it },
            onClear = { query = "" },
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
                    key = { it.item.destination.toString() },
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AppearanceScreen(
    state: AppearanceState,
    callbacks: AppearanceCallbacks,
    modifier: Modifier = Modifier,
) {
    val listState = rememberLazyListState()
    val focusRequesters = remember {
        AppearanceTarget.entries.associateWith { FocusRequester() }
    }
    val placementEpochs = remember { mutableStateMapOf<AppearanceTarget, Int>() }
    val windowInfo = LocalWindowInfo.current
    var deepLinkFocusPending by rememberSaveable {
        mutableStateOf(state.target != null)
    }
    val target = state.target
    LaunchedEffect(target, deepLinkFocusPending) {
        if (target == null || !deepLinkFocusPending) return@LaunchedEffect
        val targetIndex = SettingsCatalog.appearanceItems.indexOfFirst { it.target == target }
        require(targetIndex >= 0)
        listState.scrollToItem(targetIndex)
        snapshotFlow {
            Triple(
                placementEpochs[target] ?: 0,
                windowInfo.isWindowFocused,
                deepLinkFocusPending,
            )
        }.collect { (placementEpoch, windowFocused, pending) ->
            if (pending && placementEpoch > 0 && windowFocused) {
                focusRequesters.getValue(target).requestFocus()
            }
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        SettingsHeader(
            title = stringResource(SettingsCatalog.sections.first().titleResource),
            onBack = callbacks.onBack,
        )
        Box(modifier = Modifier.weight(1f)) {
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(top = MjSpacing.sm, bottom = MjSpacing.lg),
                verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
                modifier = Modifier.fillMaxSize(),
            ) {
                items(
                    items = SettingsCatalog.appearanceItems,
                    key = { it.target.name },
                ) { item ->
                    val targetModifier = Modifier
                        .testTag("appearance-${item.target.name}")
                        .onGloballyPositioned {
                            placementEpochs[item.target] =
                                (placementEpochs[item.target] ?: 0) + 1
                        }
                        .onFocusChanged { focusState ->
                            if (
                                focusState.isFocused &&
                                state.target == item.target &&
                                deepLinkFocusPending
                            ) {
                                deepLinkFocusPending = false
                            }
                        }
                        .focusRequester(focusRequesters.getValue(item.target))
                        .focusable()
                    when (item.target) {
                        AppearanceTarget.APP_LANGUAGE -> {
                            DialogChoiceSection(
                                title = stringResource(item.titleResource),
                                choices = AppLocale.entries,
                                selected = state.locale,
                                enabled = !state.updateInProgress,
                                itemKey = AppLocale::name,
                                label = {
                                    when (it) {
                                        AppLocale.SYSTEM -> stringResource(R.string.settings_system)
                                        AppLocale.ENGLISH -> stringResource(R.string.settings_english)
                                        AppLocale.ARABIC -> stringResource(R.string.settings_arabic)
                                    }
                                },
                                onSelect = callbacks.onSelectLocale,
                                modifier = targetModifier,
                            )
                        }
                        AppearanceTarget.THEME -> {
                            SegmentedChoiceSection(
                                title = stringResource(item.titleResource),
                                summary = stringResource(item.summaryResource),
                                choices = AppTheme.entries,
                                selected = state.theme,
                                enabled = !state.updateInProgress,
                                label = {
                                    when (it) {
                                        AppTheme.SYSTEM -> stringResource(R.string.settings_system)
                                        AppTheme.LIGHT -> stringResource(R.string.settings_light)
                                        AppTheme.DARK -> stringResource(R.string.settings_dark)
                                    }
                                },
                                onSelect = callbacks.onSelectTheme,
                                modifier = targetModifier,
                            )
                        }
                        AppearanceTarget.COLOR_PALETTE -> {
                            PaletteChoiceSection(
                                title = stringResource(item.titleResource),
                                choices = AppPalette.entries,
                                selected = state.palette,
                                enabled = !state.updateInProgress,
                                label = {
                                    when (it) {
                                        AppPalette.DYNAMIC -> stringResource(R.string.settings_dynamic)
                                        AppPalette.VIOLET -> stringResource(R.string.settings_palette_violet)
                                        AppPalette.INDIGO -> stringResource(R.string.settings_palette_indigo)
                                        AppPalette.BLUE -> stringResource(R.string.settings_palette_blue)
                                        AppPalette.OCEAN -> stringResource(R.string.settings_palette_ocean)
                                        AppPalette.TEAL -> stringResource(R.string.settings_palette_teal)
                                        AppPalette.FOREST -> stringResource(R.string.settings_palette_forest)
                                        AppPalette.LIME -> stringResource(R.string.settings_palette_lime)
                                        AppPalette.AMBER -> stringResource(R.string.settings_palette_amber)
                                        AppPalette.ORANGE -> stringResource(R.string.settings_palette_orange)
                                        AppPalette.RED -> stringResource(R.string.settings_palette_red)
                                        AppPalette.ROSE -> stringResource(R.string.settings_palette_rose)
                                    }
                                },
                                onSelect = callbacks.onSelectPalette,
                                modifier = targetModifier,
                            )
                        }
                        AppearanceTarget.COMPACT_GRID -> {
                            DialogChoiceSection(
                                title = stringResource(item.titleResource),
                                choices = TimelineGridColumnChoice.entries.filter {
                                    it.isValidFor(TimelineGridProfile.COMPACT)
                                },
                                selected = state.compactTimelineGridColumns,
                                enabled = !state.updateInProgress,
                                itemKey = TimelineGridColumnChoice::name,
                                label = { gridChoiceLabel(it) },
                                onSelect = {
                                    callbacks.onSelectTimelineGridColumns(
                                        TimelineGridProfile.COMPACT,
                                        it,
                                    )
                                },
                                modifier = targetModifier,
                            )
                        }
                        AppearanceTarget.EXPANDED_GRID -> {
                            DialogChoiceSection(
                                title = stringResource(item.titleResource),
                                choices = TimelineGridColumnChoice.entries.filter {
                                    it.isValidFor(TimelineGridProfile.EXPANDED)
                                },
                                selected = state.expandedTimelineGridColumns,
                                enabled = !state.updateInProgress,
                                itemKey = TimelineGridColumnChoice::name,
                                label = { gridChoiceLabel(it) },
                                onSelect = {
                                    callbacks.onSelectTimelineGridColumns(
                                        TimelineGridProfile.EXPANDED,
                                        it,
                                    )
                                },
                                modifier = targetModifier,
                            )
                        }
                    }
                }
            }
            if (state.updateInProgress) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter),
                )
            }
        }
    }
}

@Composable
private fun gridChoiceLabel(choice: TimelineGridColumnChoice): String =
    choice.columns?.let { pluralStringResource(R.plurals.settings_columns, it, it) }
        ?: stringResource(R.string.settings_automatic)

@Composable
internal fun SettingsHeader(title: String, onBack: (() -> Unit)? = null) {
    MjTopAppBar(
        title = title,
        navigation = onBack?.let { navigateBack ->
            {
                MjTopAppBarIconButton(
                    glyph = MjIconGlyph.BACK,
                    contentDescription = stringResource(R.string.settings_back),
                    onClick = navigateBack,
                )
            }
        },
    )
}

@Composable
internal fun SettingsCard(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        content = content,
    )
}

@Composable
internal fun SettingsActionCard(
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        content = content,
    )
}

@Composable
private fun SectionHeading(title: String, modifier: Modifier = Modifier) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = MjSpacing.lg, end = MjSpacing.lg, top = MjSpacing.sm, bottom = 0.dp)
            .semantics { heading() },
    )
}

@Composable
private fun <T> DialogChoiceSection(
    title: String,
    choices: List<T>,
    selected: T,
    enabled: Boolean,
    itemKey: (T) -> Any,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    var pickerVisible by rememberSaveable { mutableStateOf(false) }
    SettingsActionCard(
        onClick = { pickerVisible = true },
        enabled = enabled,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md)
            .heightIn(min = MjSizes.preferredTouchTarget),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = MjSpacing.md, vertical = MjSpacing.sm),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(MjSpacing.sm),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs),
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(
                    text = label(selected),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            MjIcon(
                glyph = MjIconGlyph.CHEVRON_FORWARD,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
    if (pickerVisible) {
        AlertDialog(
            onDismissRequest = { pickerVisible = false },
            title = { Text(title) },
            text = {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 360.dp)
                        .selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.xxs),
                ) {
                    items(choices, key = itemKey) { choice ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(MaterialTheme.shapes.small)
                                .selectable(
                                    selected = choice == selected,
                                    enabled = enabled,
                                    role = Role.RadioButton,
                                    onClick = {
                                        pickerVisible = false
                                        if (choice != selected) onSelect(choice)
                                    },
                                )
                                .heightIn(min = MjSizes.minimumTouchTarget)
                                .padding(horizontal = MjSpacing.xs),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MjSpacing.xs),
                        ) {
                            RadioButton(
                                selected = choice == selected,
                                onClick = null,
                                enabled = enabled,
                            )
                            Text(
                                text = label(choice),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { pickerVisible = false }) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun <T> SegmentedChoiceSection(
    title: String,
    choices: List<T>,
    selected: T?,
    enabled: Boolean,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    summary: String? = null,
    modifier: Modifier = Modifier,
) {
    SettingsCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md),
    ) {
        Column(
            modifier = Modifier.padding(MjSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            summary?.let {
                Text(
                    text = it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                choices.forEachIndexed { index, choice ->
                    SegmentedButton(
                        selected = choice == selected,
                        onClick = { if (choice != selected) onSelect(choice) },
                        shape = SegmentedButtonDefaults.itemShape(index, choices.size),
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = MjSizes.minimumTouchTarget),
                        enabled = enabled,
                        label = {
                            Text(
                                text = label(choice),
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                            )
                        },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PaletteChoiceSection(
    title: String,
    choices: List<AppPalette>,
    selected: AppPalette?,
    enabled: Boolean,
    label: @Composable (AppPalette) -> String,
    onSelect: (AppPalette) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsCard(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = MjSpacing.md),
    ) {
        Column(
            modifier = Modifier.padding(MjSpacing.md),
            verticalArrangement = Arrangement.spacedBy(MjSpacing.sm),
        ) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val columnCount = paletteColumnCount(maxWidth.value)
                val gap = MjSpacing.xs
                val optionWidth = (maxWidth - gap * columnCount) / columnCount
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    maxItemsInEachRow = columnCount,
                    horizontalArrangement = Arrangement.spacedBy(gap, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(MjSpacing.xs),
                ) {
                    choices.forEach { choice ->
                        PaletteOption(
                            palette = choice,
                            label = label(choice),
                            selected = choice == selected,
                            enabled = enabled,
                            onSelect = { if (choice != selected) onSelect(choice) },
                            modifier = Modifier.width(optionWidth),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PaletteOption(
    palette: AppPalette,
    label: String,
    selected: Boolean,
    enabled: Boolean,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .heightIn(min = MjSizes.minimumTouchTarget + MjSpacing.md)
            .clip(MaterialTheme.shapes.medium)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onSelect,
            )
            .padding(horizontal = MjSpacing.xxs, vertical = MjSpacing.xxs),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(0.dp, Alignment.CenterVertically),
    ) {
        Box(
            modifier = Modifier.size(40.dp),
            contentAlignment = Alignment.Center,
        ) {
            PaletteSwatch(palette)
            if (selected) {
                Surface(
                    modifier = Modifier
                        .size(16.dp)
                        .align(Alignment.TopEnd),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primaryContainer,
                ) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(2.dp),
                    )
                }
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

internal fun paletteColumnCount(availableWidthDp: Float): Int = when {
    availableWidthDp >= 720f -> 6
    availableWidthDp >= 480f -> 5
    availableWidthDp >= 280f -> 4
    else -> 3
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

@Composable
private fun PaletteSwatch(palette: AppPalette) {
    if (palette == AppPalette.DYNAMIC) {
        Icon(
            imageVector = Icons.Outlined.Palette,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(28.dp),
        )
        return
    }
    Box(
        modifier = Modifier
            .size(32.dp)
            .background(
                color = Color(requireNotNull(palettePreviewArgb(palette))),
                shape = CircleShape,
            ),
    )
}

internal fun palettePreviewArgb(palette: AppPalette): Long? = when (palette) {
    AppPalette.DYNAMIC -> null
    AppPalette.VIOLET -> 0xFF6750A4
    AppPalette.INDIGO -> 0xFF3F51B5
    AppPalette.BLUE -> 0xFF1A73E8
    AppPalette.OCEAN -> 0xFF006874
    AppPalette.TEAL -> 0xFF006B5F
    AppPalette.FOREST -> 0xFF386A20
    AppPalette.LIME -> 0xFF586500
    AppPalette.AMBER -> 0xFF7D5700
    AppPalette.ORANGE -> 0xFF8C4A00
    AppPalette.RED -> 0xFFB3261E
    AppPalette.ROSE -> 0xFF984061
}

