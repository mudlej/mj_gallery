package com.mudlej.mjgallery.feature.browse

import android.text.BidiFormatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mudlej.mjgallery.media.LocalPreviewDemandActive
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjActionBar
import com.mudlej.mjgallery.design.MjBarAction
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.MjPermissionState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TrashPosition
import com.mudlej.mjgallery.library.MutationAction
import com.mudlej.mjgallery.library.TrashItem
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun TrashScreen(
    presentation: TrashPresentation,
    items: LazyPagingItems<TrashItem>,
    selection: MediaSelectionState,
    preview: TimelinePreview,
    onSearch: (String) -> Unit,
    onReverse: () -> Unit,
    onRetry: () -> Unit,
    onPlaced: (Long) -> Unit,
    onTerminalPlaced: (Long) -> Unit,
    onAnchor: (TrashPosition, Int) -> Unit,
    onClearSelection: () -> Unit,
    onRetrySelection: () -> Unit,
    onMutation: (MutationAction, List<MediaTile>) -> Unit,
    onOpenSettings: () -> Unit,
    onRequestAccess: () -> Unit,
    permissionRequired: Boolean,
    layoutRegions: List<MjRootLayoutRegion>,
    modifier: Modifier,
    onSearchActiveChanged: (Boolean) -> Unit = {},
    visible: Boolean = true,
) {
    val snapshot = presentation.snapshot
    var searchFocused by remember { mutableStateOf(false) }
    val focusManager = LocalFocusManager.current
    val notifySearch by rememberUpdatedState(onSearchActiveChanged)
    SideEffect { notifySearch(visible && (searchFocused || presentation.query.isNotEmpty())) }
    DisposableEffect(Unit) { onDispose { notifySearch(false) } }
    BackHandler(enabled = visible && searchFocused && !selection.active) {
        focusManager.clearFocus()
        onSearch("")
    }
    MjRegionAwareRootLayout(layoutRegions = layoutRegions, ready = false,
        modifier = modifier.semantics { testTagsAsResourceId = true },
        header = {
            Column {
                if (selection.active) TrashSelectionBar(selection, onClearSelection, onRetrySelection)
                else MjTopAppBar(stringResource(R.string.browse_title_trash), actions = {
                    if (snapshot?.limitedAccess == true) MjTopAppBarIconButton(MjIconGlyph.MANAGE_ACCESS,
                        stringResource(R.string.browse_albums_change_access), onRequestAccess)
                    MjTopAppBarIconButton(MjIconGlyph.SORT, stringResource(
                        if (presentation.direction == TimelineDirection.NEWEST_FIRST) R.string.browse_trash_oldest
                        else R.string.browse_trash_newest), onReverse)
                    MjTopAppBarIconButton(MjIconGlyph.SETTINGS,
                        stringResource(com.mudlej.mjgallery.design.R.string.design_settings), onOpenSettings)
                })
                OutlinedTextField(presentation.query, onSearch, label = { Text(stringResource(R.string.browse_trash_search)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                        .onFocusChanged { searchFocused = it.isFocused }
                        .testTag("trash-search"), enabled = !selection.active)
                if (snapshot?.limitedAccess == true) Text(stringResource(R.string.browse_trash_access_limited),
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.labelMedium)
            }
        }) { _, _, clearance, regionModifier ->
        val bottom = if (selection.active) 4f else clearance
        val terminal = permissionRequired || presentation.failed || snapshot?.initialized == true &&
            (snapshot.count == 0 || items.loadState.refresh is LoadState.Error)
        Column(regionModifier) {
        TrashTerminalLayout(presentation.generation, terminal, onTerminalPlaced, Modifier.weight(1f)) { bodyModifier ->
            when {
                permissionRequired -> MjPermissionState(MjPermissionScope.IMAGES_AND_VIDEOS, onRequestAccess, bodyModifier)
                presentation.failed -> MjErrorState(stringResource(R.string.browse_trash_unavailable), onRetry, bodyModifier)
                snapshot?.initialized != true -> MjLoadingState(stringResource(R.string.browse_trash_loading), bodyModifier)
                snapshot.count == 0 -> MjEmptyState(
                    stringResource(if (presentation.query.isBlank()) R.string.browse_trash_empty else R.string.browse_trash_no_matches),
                    stringResource(R.string.browse_trash_empty_message), bodyModifier)
                items.loadState.refresh is LoadState.Error -> MjErrorState(stringResource(R.string.browse_trash_unavailable),
                    items::retry, bodyModifier)
                else -> TrashGrid(presentation, items, preview, bottom, onPlaced, onAnchor, bodyModifier)
            }
        }
        if (selection.active) TrashActionBar(selection, onMutation)
        }
    }
}

@Composable
internal fun TrashTerminalLayout(
    generation: Long,
    terminal: Boolean,
    onPlaced: (Long) -> Unit,
    modifier: Modifier,
    content: @Composable (Modifier) -> Unit,
) {
    var reported by remember(generation, terminal) { mutableStateOf(false) }
    val placed by rememberUpdatedState(onPlaced)
    key(generation, terminal) {
        Box(modifier) { content(Modifier.fillMaxSize()) }
    }
    SideEffect {
        if (terminal && !reported) {
            reported = true
            placed(generation)
        }
    }
}

@Composable
private fun TrashSelectionBar(state: MediaSelectionState, onClear: () -> Unit, onRetry: () -> Unit) {
    val numbers = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0])
    val count = numbers.format(state.items.size)
    val title = pluralStringResource(R.plurals.browse_selection_count, state.items.size, count)
    MjTopAppBar(title, titleContentDescription = title, compactTitle = count,
        modifier = Modifier.testTag("media-selection-bar").semantics { liveRegion = LiveRegionMode.Polite }, navigation = {
            MjTopAppBarIconButton(MjIconGlyph.CLEAR, stringResource(R.string.browse_selection_clear), onClear)
        }, actions = {
            if (state.failed) MjTopAppBarIconButton(MjIconGlyph.REFRESH, stringResource(R.string.browse_timeline_retry), onRetry)
        })
}

@Composable
private fun TrashActionBar(state: MediaSelectionState, onMutation: (MutationAction, List<MediaTile>) -> Unit) {
    MjActionBar(listOf(
        MjBarAction(MjIconGlyph.RESTORE, stringResource(R.string.browse_restore), enabled = state.verified,
            testTag = "trash-restore") { onMutation(MutationAction.RESTORE, state.items.values.toList()) },
        MjBarAction(MjIconGlyph.DELETE_FOREVER, stringResource(R.string.browse_permanent_delete), enabled = state.verified,
            destructive = true, testTag = "trash-delete-forever") {
            onMutation(MutationAction.PERMANENT_DELETE, state.items.values.toList())
        },
    ), Modifier.testTag("media-selection-actions"))
}

internal sealed interface TrashGridEntry {
    data class Header(val day: LocalDate?) : TrashGridEntry
    data class Media(val item: TrashItem, val sourceIndex: Int) : TrashGridEntry
}

internal fun trashGridEntries(items: List<TrashItem>, zone: ZoneId): List<TrashGridEntry> = buildList {
    var previousDay: LocalDate? = null
    items.forEachIndexed { index, item ->
        val day = item.trashedAtMillis?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
        if (index == 0 || day != previousDay) add(TrashGridEntry.Header(day))
        add(TrashGridEntry.Media(item, index))
        previousDay = day
    }
}

@Composable
private fun TrashGrid(presentation: TrashPresentation, items: LazyPagingItems<TrashItem>, preview: TimelinePreview,
    bottom: Float, onPlaced: (Long) -> Unit, onAnchor: (TrashPosition, Int) -> Unit, modifier: Modifier) {
    val zone = ZoneId.systemDefault()
    val entries = remember(items.itemSnapshotList.items, zone) { trashGridEntries(items.itemSnapshotList.items, zone) }
    val grid = rememberLazyGridState()
    LaunchedEffect(presentation.generation, entries) {
        if (presentation.positioned || entries.isEmpty()) return@LaunchedEffect
        val target = presentation.anchor?.key
        val index = entries.indexOfFirst { it is TrashGridEntry.Media && it.item.media.key == target }
            .takeIf { it >= 0 } ?: entries.indexOfFirst { it is TrashGridEntry.Media }
        if (index < 0) return@LaunchedEffect
        grid.scrollToItem(if (target == null) 0 else index,
            if (target == null) 0 else -presentation.pixelOffset)
        val placedKey = "media:${(entries[index] as TrashGridEntry.Media).item.media.key}"
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.any { it.key == placedKey } }.first { it }
        onPlaced(presentation.generation)
    }
    LaunchedEffect(grid, entries, presentation.positioned) {
        snapshotFlow {
            if (!presentation.positioned || grid.isScrollInProgress) return@snapshotFlow null
            grid.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
                (entries.getOrNull(info.index) as? TrashGridEntry.Media)?.item?.media?.trashPosition?.let { it to info.offset.y }
            }
        }.filterNotNull().distinctUntilChanged().collect { (position, offset) -> onAnchor(position, offset) }
    }
    val locale = LocalConfiguration.current.locales[0]
    val dates = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale) }
    var nowSeconds by remember { mutableLongStateOf(System.currentTimeMillis() / 1_000L) }
    val demandActive = LocalPreviewDemandActive.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(demandActive, lifecycleState) {
        if (!demandActive || !lifecycleState.isAtLeast(Lifecycle.State.RESUMED)) return@LaunchedEffect
        nowSeconds = System.currentTimeMillis() / 1_000L
        while (true) { delay(60_000L); nowSeconds = System.currentTimeMillis() / 1_000L }
    }
    BoxWithConstraints(modifier.fillMaxSize()) {
        val columns = (maxWidth.value / 132f).toInt().coerceIn(2, 10)
        val tilePx = with(LocalDensity.current) { (maxWidth / columns).roundToPx() }.coerceAtLeast(1)
        LazyVerticalGrid(GridCells.Fixed(columns), state = grid,
            modifier = Modifier.fillMaxSize().alpha(if (presentation.positioned) 1f else 0f).testTag("trash-grid"),
            contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = bottom.coerceAtLeast(4f).dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(entries.size, key = { index -> when (val entry = entries[index]) {
                is TrashGridEntry.Header -> "day:${entry.day}"
                is TrashGridEntry.Media -> "media:${entry.item.media.key}"
            } }, span = { index -> if (entries[index] is TrashGridEntry.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) }) { index ->
                when (val entry = entries[index]) {
                    is TrashGridEntry.Header -> Text(entry.day?.format(dates) ?: stringResource(R.string.browse_trash_unknown_date),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp).semantics { heading() })
                    is TrashGridEntry.Media -> {
                        val item = items.liveOr(entry.sourceIndex, entry.item) { it.media.key == entry.item.media.key } ?: entry.item
                        val retention = trashRetentionLabel(item.expiresAtSeconds, nowSeconds)
                        val name = BidiFormatter.getInstance(locale).unicodeWrap(item.media.displayName)
                        val mediaDescription = mediaTypeDescription(item.media, name)
                        val description = stringResource(R.string.browse_timeline_item_position,
                            stringResource(R.string.browse_trash_item_description, mediaDescription, retention),
                            entry.sourceIndex + 1, items.itemCount)
                        Column {
                            Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                                preview(item.media, description, stringResource(R.string.browse_timeline_preview_unavailable),
                                    tilePx, Modifier.fillMaxSize().semantics(mergeDescendants = true) {})
                                MediaTypeBadge(item.media, Modifier.align(Alignment.BottomEnd))
                            }
                            Text(retention, style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 4.dp).clearAndSetSemantics {})
                        }
                    }
                }
            }
            if (items.loadState.append is LoadState.Error || items.loadState.prepend is LoadState.Error) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    MjErrorState(stringResource(R.string.browse_trash_unavailable), items::retry, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

internal data class TrashRetention(val unit: Unit, val count: Long = 0) {
    enum class Unit { UNKNOWN, EXPIRED, HOURS, DAYS }
}

internal fun trashRetention(expiresAtSeconds: Long?, nowSeconds: Long): TrashRetention {
    val remaining = (expiresAtSeconds ?: return TrashRetention(TrashRetention.Unit.UNKNOWN)) - nowSeconds
    return when {
        remaining <= 0 -> TrashRetention(TrashRetention.Unit.EXPIRED)
        remaining < 86_400L -> TrashRetention(TrashRetention.Unit.HOURS, (remaining + 3_599L) / 3_600L)
        else -> TrashRetention(TrashRetention.Unit.DAYS, (remaining + 86_399L) / 86_400L)
    }
}

@Composable
private fun trashRetentionLabel(expiresAtSeconds: Long?, nowSeconds: Long): String {
    val retention = trashRetention(expiresAtSeconds, nowSeconds)
    val count = retention.count.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    val number = NumberFormat.getInstance(LocalConfiguration.current.locales[0]).format(count)
    return when (retention.unit) {
        TrashRetention.Unit.UNKNOWN -> stringResource(R.string.browse_trash_retention_unknown)
        TrashRetention.Unit.EXPIRED -> stringResource(R.string.browse_trash_retention_expired)
        TrashRetention.Unit.HOURS -> pluralStringResource(R.plurals.browse_trash_retention_hours, count, number)
        TrashRetention.Unit.DAYS -> pluralStringResource(R.plurals.browse_trash_retention_days, count, number)
    }
}
