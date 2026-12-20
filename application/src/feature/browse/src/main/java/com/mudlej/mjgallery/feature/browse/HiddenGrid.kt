package com.mudlej.mjgallery.feature.browse

import android.text.BidiFormatter
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.HiddenAlbum
import com.mudlej.mjgallery.library.HiddenMediaItem
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest
import java.text.NumberFormat
import kotlinx.coroutines.flow.first

internal enum class HiddenSection { ALBUMS, ITEMS }

internal sealed interface HiddenGridEntry {
    data class Section(val section: HiddenSection) : HiddenGridEntry
    data class Album(val album: HiddenAlbum) : HiddenGridEntry
    data class Header(val album: AlbumId?, val volume: String) : HiddenGridEntry
    data class Media(val media: MediaTile, val index: Int) : HiddenGridEntry
}

internal fun hiddenGridEntries(albums: List<HiddenAlbum>, items: List<HiddenMediaItem>): List<HiddenGridEntry> = buildList {
    if (albums.isNotEmpty()) {
        add(HiddenGridEntry.Section(HiddenSection.ALBUMS))
        albums.forEach { add(HiddenGridEntry.Album(it)) }
        if (items.isNotEmpty()) add(HiddenGridEntry.Section(HiddenSection.ITEMS))
    }
    items.forEachIndexed { index, item ->
        val previous = items.getOrNull(index - 1)
        if (previous == null || previous.album != item.album ||
            item.album == null && previous.media.key.volumeName != item.media.key.volumeName) {
            add(HiddenGridEntry.Header(item.album, item.media.key.volumeName))
        }
        add(HiddenGridEntry.Media(item.media, index))
    }
}

private fun HiddenGridEntry.key(): String = when (this) {
    is HiddenGridEntry.Section -> "section:$section"
    is HiddenGridEntry.Album -> album.album.hiddenTag()
    is HiddenGridEntry.Header -> "album:${album ?: volume}"
    is HiddenGridEntry.Media -> "media:${media.key}"
}

@Composable
internal fun HiddenGrid(
    content: HiddenState.Ready,
    names: Map<AlbumId, String>,
    renderer: PreviewRenderer,
    preview: TimelinePreview,
    bottom: Float,
    viewerReturn: ViewerReturnRequest?,
    onPlaced: (ViewerReturnRequest, Boolean) -> Unit,
    onOpenAlbum: (AlbumId) -> Unit,
    modifier: Modifier,
) {
    val entries = remember(content) { hiddenGridEntries(content.albums, content.items) }
    val grid = rememberLazyGridState()
    HiddenReturnPlacement(grid, viewerReturn, onPlaced) { key -> entries.indexOfFirst { it is HiddenGridEntry.Media && it.media.key == key } }
    val locale = LocalConfiguration.current.locales[0]
    val noAlbum = stringResource(R.string.browse_hidden_no_album)
    HiddenGridLayout(grid, bottom, modifier) { tilePx ->
        items(entries.size, key = { entries[it].key() }, span = { index ->
            if (entries[index] is HiddenGridEntry.Section || entries[index] is HiddenGridEntry.Header) GridItemSpan(maxLineSpan)
            else GridItemSpan(1)
        }) { index ->
            when (val entry = entries[index]) {
                is HiddenGridEntry.Section -> Text(stringResource(when (entry.section) {
                    HiddenSection.ALBUMS -> R.string.browse_hidden_section_albums
                    HiddenSection.ITEMS -> R.string.browse_hidden_section_items
                }), style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 4.dp)
                        .semantics { heading() })
                is HiddenGridEntry.Album -> HiddenAlbumTile(entry.album,
                    names[entry.album.album] ?: entry.album.album.isolatedDisplayName(), renderer, tilePx) {
                    onOpenAlbum(entry.album.album)
                }
                is HiddenGridEntry.Header -> Text(entry.album?.let { names[it] ?: it.isolatedDisplayName() } ?: noAlbum,
                    style = MaterialTheme.typography.titleSmallEmphasized,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 10.dp).semantics { heading() })
                is HiddenGridEntry.Media -> HiddenMediaTile(entry.media, entry.index, content.items.size, preview, tilePx, locale)
            }
        }
    }
}

@Composable
private fun HiddenReturnPlacement(
    grid: LazyGridState,
    viewerReturn: ViewerReturnRequest?,
    onPlaced: (ViewerReturnRequest, Boolean) -> Unit,
    indexOf: (MediaKey) -> Int,
) {
    LaunchedEffect(viewerReturn) {
        val request = viewerReturn ?: return@LaunchedEffect
        val index = indexOf(request.position.key)
        if (index >= 0) {
            grid.scrollToItem(index)
            snapshotFlow { grid.layoutInfo.visibleItemsInfo.any { it.key == "media:${request.position.key}" } }.first { it }
        }
        onPlaced(request, index >= 0)
    }
}

@Composable
private fun HiddenGridLayout(
    grid: LazyGridState,
    bottom: Float,
    modifier: Modifier,
    content: LazyGridScope.(tilePx: Int) -> Unit,
) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val columns = (maxWidth.value / 132f).toInt().coerceIn(2, 10)
        val tilePx = with(LocalDensity.current) { (maxWidth / columns).roundToPx() }.coerceAtLeast(1)
        LazyVerticalGrid(GridCells.Fixed(columns), state = grid, modifier = Modifier.fillMaxSize().testTag("hidden-grid"),
            contentPadding = PaddingValues(start = 4.dp, end = 4.dp, top = 4.dp, bottom = bottom.coerceAtLeast(4f).dp),
            horizontalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp),
            verticalArrangement = Arrangement.spacedBy(TIMELINE_GRID_ITEM_GAP_DP.dp)) {
            content(tilePx)
        }
    }
}

@Composable
private fun HiddenMediaTile(media: MediaTile, index: Int, count: Int, preview: TimelinePreview, tilePx: Int, locale: java.util.Locale) {
    val name = BidiFormatter.getInstance(locale).unicodeWrap(media.displayName)
    val description = withMediaDetails(media,
        stringResource(R.string.browse_timeline_item_position, mediaTypeDescription(media, name), index + 1, count))
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(TimelineTileShape)
        .background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        preview(media, description, stringResource(R.string.browse_timeline_preview_unavailable), tilePx, Modifier.fillMaxSize())
        MediaTypeBadge(media, Modifier.align(Alignment.BottomEnd))
    }
}

@Composable
private fun HiddenAlbumTile(album: HiddenAlbum, name: String, renderer: PreviewRenderer, tilePx: Int, onOpen: () -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val count = if (album.itemCount == 0) stringResource(R.string.browse_hidden_album_moved)
        else pluralStringResource(R.plurals.browse_album_item_count, album.itemCount,
            NumberFormat.getIntegerInstance(locale).format(album.itemCount))
    val description = stringResource(R.string.browse_album_description, name, count, album.album.displayContext())
    val failure = stringResource(R.string.browse_timeline_preview_unavailable)
    Column(Modifier.fillMaxWidth().clip(HiddenAlbumShape)
        .clickable(role = Role.Button, onClick = onOpen)
        .semantics(mergeDescendants = true) { contentDescription = description }
        .testTag(album.album.hiddenTag())) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(HiddenAlbumShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
            val cover = album.cover
            if (cover != null) renderer(PreviewRequest(cover.toPreviewSource(tilePx, cover = true), description, failure),
                Modifier.fillMaxSize().clearAndSetSemantics {})
            else Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.Center).fillMaxHeight(.4f).aspectRatio(1f))
        }
        Column(Modifier.padding(start = 4.dp, end = 4.dp, top = 6.dp, bottom = 8.dp)) {
            Text(name, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(count, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

private val HiddenAlbumShape = RoundedCornerShape(20.dp)
