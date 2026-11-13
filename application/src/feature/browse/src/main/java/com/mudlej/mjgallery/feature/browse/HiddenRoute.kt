package com.mudlej.mjgallery.feature.browse

import android.text.BidiFormatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.HiddenMediaItem
import com.mudlej.mjgallery.library.MediaSelectionScope
import com.mudlej.mjgallery.media.PreviewRenderer
import java.text.NumberFormat
import kotlinx.coroutines.flow.first

@Composable
fun HiddenRoute(
    hiltViewModelFactory: ViewModelProvider.Factory,
    previewRenderer: PreviewRenderer,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    layoutRegions: List<MjRootLayoutRegion> = emptyList(),
    onOpenMedia: ((MediaViewingRequest) -> Unit)? = null,
    viewerReturn: ViewerReturnRequest? = null,
    onViewerReturnPlaced: (ViewerReturnReceipt) -> Unit = {},
    visible: Boolean = true,
    onSelectionChanged: (Boolean) -> Unit = {},
    onShare: (List<MediaTile>) -> Unit = {},
) {
    val model: HiddenViewModel = viewModel(factory = hiltViewModelFactory)
    val state by model.state.collectAsStateWithLifecycle()
    val receipt by model.receipt.collectAsStateWithLifecycle()
    val selection = rememberMediaSelection(hiltViewModelFactory, visible, onSelectionChanged)
    val selected by selection.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { selection.ensureScope(MediaSelectionScope.Hidden) }
    val preview = rememberSelectableMediaPreview(previewRenderer, selection, MediaSelectionScope.Hidden,
        onOpenMedia?.let { open -> { tile -> open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Hidden), tile)) } })
    LaunchedEffect(receipt) { receipt?.let(onViewerReturnPlaced) }
    MjRegionAwareRootLayout(layoutRegions = layoutRegions, ready = false,
        modifier = modifier.semantics { testTagsAsResourceId = true },
        header = {
            if (selected.active) HiddenSelectionBar(selected, selection::clear, selection::retry, onShare) { items ->
                model.unhide(items, selection::clear)
            } else MjTopAppBar(stringResource(R.string.browse_title_hidden), navigation = {
                MjTopAppBarIconButton(MjIconGlyph.BACK, stringResource(R.string.browse_hidden_back), onBack)
            })
        }) { _, _, bottom, regionModifier ->
        when (val current = state) {
            HiddenState.Loading -> MjLoadingState(stringResource(R.string.browse_hidden_loading), regionModifier)
            HiddenState.Failed -> MjErrorState(stringResource(R.string.browse_hidden_unavailable), {}, regionModifier)
            is HiddenState.Ready -> if (current.items.isEmpty()) {
                LaunchedEffect(viewerReturn) { viewerReturn?.let { model.placed(it, false) } }
                MjEmptyState(stringResource(R.string.browse_hidden_empty_title),
                    stringResource(R.string.browse_hidden_empty_message), regionModifier)
            } else HiddenGrid(current.items, preview, bottom, viewerReturn, model::placed, regionModifier)
        }
    }
}

@Composable
private fun HiddenSelectionBar(state: MediaSelectionState, onClear: () -> Unit, onRetry: () -> Unit,
    onShare: (List<MediaTile>) -> Unit, onUnhide: (List<MediaTile>) -> Unit) {
    val count = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(state.items.size)
    val title = pluralStringResource(R.plurals.browse_selection_count, state.items.size, count)
    MjTopAppBar(title, titleContentDescription = title, compactTitle = count,
        modifier = Modifier.testTag("media-selection-bar").semantics { liveRegion = LiveRegionMode.Polite },
        navigation = { MjTopAppBarIconButton(MjIconGlyph.CLEAR, stringResource(R.string.browse_selection_clear), onClear) },
        actions = {
            if (state.failed) MjTopAppBarIconButton(MjIconGlyph.REFRESH, stringResource(R.string.browse_timeline_retry), onRetry)
            MjTopAppBarIconButton(MjIconGlyph.SHARE, stringResource(R.string.browse_share),
                { onShare(state.items.values.toList()) }, enabled = state.active && state.verified)
            MjTopAppBarIconButton(MjIconGlyph.UNHIDE, stringResource(R.string.browse_unhide),
                { onUnhide(state.items.values.toList()) }, enabled = state.active && state.verified)
        })
}

internal sealed interface HiddenGridEntry {
    data class Header(val album: AlbumId?, val volume: String) : HiddenGridEntry
    data class Media(val media: MediaTile, val index: Int) : HiddenGridEntry
}

internal fun hiddenGridEntries(items: List<HiddenMediaItem>): List<HiddenGridEntry> = buildList {
    items.forEachIndexed { index, item ->
        val previous = items.getOrNull(index - 1)
        if (previous == null || previous.album != item.album ||
            item.album == null && previous.media.key.volumeName != item.media.key.volumeName) {
            add(HiddenGridEntry.Header(item.album, item.media.key.volumeName))
        }
        add(HiddenGridEntry.Media(item.media, index))
    }
}

@Composable
private fun HiddenGrid(items: List<HiddenMediaItem>, preview: TimelinePreview, bottom: Float,
    viewerReturn: ViewerReturnRequest?, onPlaced: (ViewerReturnRequest, Boolean) -> Unit, modifier: Modifier) {
    val entries = remember(items) { hiddenGridEntries(items) }
    val names = resolvedAlbumDisplayNames(remember(items) { items.mapNotNull { it.album }.distinct() })
    val grid = rememberLazyGridState()
    LaunchedEffect(viewerReturn) {
        val request = viewerReturn ?: return@LaunchedEffect
        val index = entries.indexOfFirst { it is HiddenGridEntry.Media && it.media.key == request.position.key }
        if (index >= 0) {
            grid.scrollToItem(index)
            snapshotFlowVisible(grid, "media:${request.position.key}")
        }
        onPlaced(request, index >= 0)
    }
    val locale = LocalConfiguration.current.locales[0]
    val noAlbum = stringResource(R.string.browse_hidden_no_album)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val columns = (maxWidth.value / 132f).toInt().coerceIn(2, 10)
        val tilePx = with(LocalDensity.current) { (maxWidth / columns).roundToPx() }.coerceAtLeast(1)
        LazyVerticalGrid(GridCells.Fixed(columns), state = grid, modifier = Modifier.fillMaxSize().testTag("hidden-grid"),
            contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = bottom.coerceAtLeast(4f).dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            items(entries.size, key = { index -> when (val entry = entries[index]) {
                is HiddenGridEntry.Header -> "album:${entry.album ?: entry.volume}"
                is HiddenGridEntry.Media -> "media:${entry.media.key}"
            } }, span = { index -> if (entries[index] is HiddenGridEntry.Header) GridItemSpan(maxLineSpan) else GridItemSpan(1) }) { index ->
                when (val entry = entries[index]) {
                    is HiddenGridEntry.Header -> Text(entry.album?.let { names[it] ?: it.isolatedDisplayName() } ?: noAlbum,
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp).semantics { heading() })
                    is HiddenGridEntry.Media -> {
                        val name = BidiFormatter.getInstance(locale).unicodeWrap(entry.media.displayName)
                        val label = if (entry.media.key.kind == MediaKind.VIDEO)
                            stringResource(R.string.browse_timeline_video_description, name) else name
                        val description = stringResource(R.string.browse_timeline_item_position, label, entry.index + 1, items.size)
                        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
                            preview(entry.media, description, stringResource(R.string.browse_timeline_preview_unavailable),
                                tilePx, Modifier.fillMaxSize())
                            MediaTypeBadge(entry.media, Modifier.align(Alignment.BottomEnd))
                        }
                    }
                }
            }
        }
    }
}

private suspend fun snapshotFlowVisible(grid: androidx.compose.foundation.lazy.grid.LazyGridState, key: String) {
    androidx.compose.runtime.snapshotFlow { grid.layoutInfo.visibleItemsInfo.any { it.key == key } }.first { it }
}
