package com.mudlej.mjgallery.feature.browse

import android.text.BidiFormatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.localCaptureEpochDay
import com.mudlej.mjgallery.library.SearchFolder
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.text.NumberFormat
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

internal enum class SearchSection { ALBUMS, FOLDERS, MEDIA }

internal sealed interface SearchGridEntry {
    val key: String
    val fullSpan: Boolean get() = true

    data class Heading(val section: SearchSection, val count: Int) : SearchGridEntry {
        override val key get() = "heading:$section"
    }
    data class Album(val match: SearchAlbumMatch, val position: GroupPosition) : SearchGridEntry {
        override val key get() = "album:${match.album.id.stableKey()}"
    }
    data class Folder(val folder: SearchFolder, val position: GroupPosition, val showVolume: Boolean = false) : SearchGridEntry {
        override val key get() = "folder:${folder.id.stableKey}"
    }
    data class Toggle(val section: SearchSection, val expanded: Boolean, val total: Int) : SearchGridEntry {
        override val key get() = "toggle:$section"
    }
    data class Day(val epochDay: Long) : SearchGridEntry {
        override val key get() = "day:$epochDay"
    }
    data class Media(val tile: MediaTile, val sourceIndex: Int) : SearchGridEntry {
        override val key get() = "media:${tile.key}"
        override val fullSpan get() = false
    }
    data object MediaError : SearchGridEntry {
        override val key get() = "media-error"
    }
}

internal fun searchGridEntries(
    collections: SearchCollectionMatches,
    mediaCount: Int,
    media: List<MediaTile>,
    albumsExpanded: Boolean,
    foldersExpanded: Boolean,
    mediaFailed: Boolean = false,
): List<SearchGridEntry> = buildList {
    fun <T> section(section: SearchSection, all: List<T>, expanded: Boolean, row: (T, GroupPosition) -> SearchGridEntry) {
        if (all.isEmpty()) return
        add(SearchGridEntry.Heading(section, all.size))
        val shown = if (expanded) all else all.take(SEARCH_COLLAPSED_ROWS)
        shown.forEachIndexed { index, value -> add(row(value, groupPosition(index, shown.size))) }
        if (all.size > SEARCH_COLLAPSED_ROWS) add(SearchGridEntry.Toggle(section, expanded, all.size))
    }
    section(SearchSection.ALBUMS, collections.albums, albumsExpanded, SearchGridEntry::Album)
    val volumes = collections.folders.mapTo(HashSet()) { it.id.volumeName }.size > 1
    section(SearchSection.FOLDERS, collections.folders, foldersExpanded) { folder, position ->
        SearchGridEntry.Folder(folder, position, volumes)
    }
    if (mediaCount == 0) return@buildList
    add(SearchGridEntry.Heading(SearchSection.MEDIA, mediaCount))
    if (mediaFailed) { add(SearchGridEntry.MediaError); return@buildList }
    var previous: Long? = null
    media.forEachIndexed { index, tile ->
        val day = localCaptureEpochDay(tile.timelineInstant)
        if (day != previous) add(SearchGridEntry.Day(day))
        previous = day
        add(SearchGridEntry.Media(tile, index))
    }
}

internal const val SEARCH_COLLAPSED_ROWS = 3

private data class GridAnchor(val position: TimelinePosition?, val offset: Int)

@Composable
internal fun SearchGrid(
    presentation: SearchPresentation,
    items: LazyPagingItems<MediaTile>,
    preview: TimelinePreview,
    coverPreview: TimelinePreview,
    density: (TimelineGridProfile) -> MediaGridDensity,
    mediaFailed: Boolean,
    callbacks: SearchCallbacks,
    modifier: Modifier,
) {
    val collections = presentation.collections ?: SearchCollectionMatches()
    val mediaCount = presentation.snapshot?.count ?: 0
    val albumsExpanded = presentation.albumsExpanded
    val foldersExpanded = presentation.foldersExpanded
    val loaded = items.itemSnapshotList.items
    val entries = remember(collections, mediaCount, loaded, albumsExpanded, foldersExpanded, mediaFailed) {
        searchGridEntries(collections, mediaCount, loaded, albumsExpanded, foldersExpanded, mediaFailed)
    }
    val grid = rememberLazyGridState()
    val placed by rememberUpdatedState(callbacks.onPlaced)
    val terminal by rememberUpdatedState(callbacks.onTerminalPlaced)
    val waitingForMedia = mediaCount > 0 && !mediaFailed && entries.none { it is SearchGridEntry.Media }
    LaunchedEffect(presentation.generation, entries, waitingForMedia) {
        if (presentation.positioned || entries.isEmpty()) return@LaunchedEffect
        val target = presentation.anchor?.key
        if (mediaFailed) {
            grid.scrollToItem(0)
            terminal(presentation.generation)
            return@LaunchedEffect
        }
        if (target != null && (presentation.snapshot == null || waitingForMedia)) return@LaunchedEffect
        val index = if (target == null) 0 else entries.indexOfFirst { it is SearchGridEntry.Media && it.tile.key == target }
            .takeIf { it >= 0 } ?: entries.indexOfFirst { it is SearchGridEntry.Media }.takeIf { it >= 0 } ?: 0
        grid.scrollToItem(index, if (target == null) 0 else -presentation.pixelOffset)
        val placedKey = entries[index].key
        snapshotFlow { grid.layoutInfo.visibleItemsInfo.any { it.key == placedKey } }.first { it }
        placed(presentation.generation)
    }
    val firstKey = entries.firstOrNull()?.key
    val shownFirst = remember { arrayOfNulls<String>(1) }
    SideEffect {
        val previous = shownFirst[0]
        shownFirst[0] = firstKey
        if (previous != null && previous != firstKey && presentation.positioned && grid.firstVisibleItemIndex == 0 &&
            grid.firstVisibleItemScrollOffset == 0) grid.requestScrollToItem(0)
    }
    LaunchedEffect(grid, entries, presentation.positioned) {
        val firstMedia = entries.indexOfFirst { it is SearchGridEntry.Media }
        snapshotFlow {
            if (!presentation.positioned || grid.isScrollInProgress || firstMedia < 0) return@snapshotFlow null
            val visible = grid.layoutInfo.visibleItemsInfo
            val first = visible.firstOrNull() ?: return@snapshotFlow null
            if (first.index < firstMedia) return@snapshotFlow GridAnchor(null, 0)
            visible.firstNotNullOfOrNull { info ->
                (entries.getOrNull(info.index) as? SearchGridEntry.Media)?.tile?.searchPosition()?.let { GridAnchor(it, info.offset.y) }
            }
        }.filterNotNull().distinctUntilChanged().collect { callbacks.onAnchor(it.position, it.offset) }
    }
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    val hideKeyboard = remember(keyboard, focusManager) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) {
                    keyboard?.hide()
                    focusManager.clearFocus()
                }
                return Offset.Zero
            }
        }
    }
    val locale = LocalConfiguration.current.locales[0]
    val today = stringResource(R.string.browse_timeline_today)
    val yesterday = stringResource(R.string.browse_timeline_yesterday)
    BoxWithConstraints(modifier.fillMaxSize()) {
        val profile = resolveTimelineGridProfile(maxWidth.value)
        val columns = resolveMediaGridColumnCount(maxWidth.value, MediaGridConfiguration(density(profile)))
        val gap = TIMELINE_GRID_ITEM_GAP_DP.dp
        val padding = TIMELINE_GRID_HORIZONTAL_PADDING_DP.dp
        val tilePx = with(LocalDensity.current) { ((maxWidth - padding * 2 - gap * (columns - 1)) / columns).roundToPx() }
            .coerceAtLeast(1)
        VisiblePagingHints(items, grid, true) { (entries.getOrNull(it) as? SearchGridEntry.Media)?.sourceIndex }
        LazyVerticalGrid(GridCells.Fixed(columns), state = grid,
            modifier = Modifier.fillMaxSize().nestedScroll(hideKeyboard).alpha(if (presentation.positioned) 1f else 0f)
                .testTag("search-results"),
            contentPadding = PaddingValues(start = padding, end = padding, top = 0.dp, bottom = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(gap), verticalArrangement = Arrangement.spacedBy(gap)) {
            items(entries.size, key = { entries[it].key },
                span = { index -> if (entries[index].fullSpan) GridItemSpan(maxLineSpan) else GridItemSpan(1) },
                contentType = { index -> entries[index]::class }) { index ->
                when (val entry = entries[index]) {
                    is SearchGridEntry.Heading -> SearchHeading(entry, locale)
                    is SearchGridEntry.Album -> SearchAlbumRow(entry, coverPreview, callbacks.onOpenAlbum)
                    is SearchGridEntry.Folder -> SearchFolderRow(entry, coverPreview, callbacks.onOpenFolder)
                    is SearchGridEntry.Toggle -> SearchToggle(entry) { callbacks.onToggle(entry.section) }
                    is SearchGridEntry.Day -> Text(dayLabel(entry.epochDay, locale, today, yesterday),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 8.dp, top = 14.dp)
                            .semantics { heading() })
                    is SearchGridEntry.Media -> {
                        val tile = items.peekOr(entry.sourceIndex, entry.tile) { it.key == entry.tile.key } ?: entry.tile
                        SearchTile(tile, tilePx, preview)
                    }
                    SearchGridEntry.MediaError -> MjErrorState(stringResource(R.string.browse_search_unavailable), items::retry,
                        Modifier.fillMaxWidth())
                }
            }
            if (items.loadState.append is LoadState.Error || items.loadState.prepend is LoadState.Error) {
                item(key = "media-page-error", span = { GridItemSpan(maxLineSpan) }) {
                    MjErrorState(stringResource(R.string.browse_search_unavailable), items::retry, Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun SearchHeading(entry: SearchGridEntry.Heading, locale: java.util.Locale) {
    val title = stringResource(when (entry.section) {
        SearchSection.ALBUMS -> R.string.browse_search_section_albums
        SearchSection.FOLDERS -> R.string.browse_search_section_folders
        SearchSection.MEDIA -> R.string.browse_search_section_media
    })
    val count = NumberFormat.getIntegerInstance(locale).format(entry.count)
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 8.dp, end = 8.dp, top = 12.dp)
        .semantics(mergeDescendants = true) { heading() }.testTag("search-heading:${entry.section}"),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium)
        Text(count, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SearchAlbumRow(entry: SearchGridEntry.Album, preview: TimelinePreview, onOpen: (com.mudlej.mjgallery.domain.media.AlbumId) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val bidi = BidiFormatter.getInstance(locale)
    val album = entry.match.album
    val name = entry.match.name.segments.joinToString("/") { bidi.unicodeWrap(it) }
    val count = pluralStringResource(R.plurals.browse_album_item_count, album.itemCount,
        NumberFormat.getIntegerInstance(locale).format(album.itemCount))
    val description = stringResource(R.string.browse_album_description, name, count, album.id.displayContext())
    Box(Modifier.testTag("search-album:${album.id.relativePath}")) {
        CollectionRow(name, count, description, album.cover, preview, onOpen = { onOpen(album.id) },
            path = if (entry.match.collides) bidi.unicodeWrap(album.id.relativePath.ifEmpty { "/" }) else null,
            position = entry.position)
    }
}

@Composable
private fun SearchFolderRow(entry: SearchGridEntry.Folder, preview: TimelinePreview, onOpen: (com.mudlej.mjgallery.domain.media.FolderId) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val bidi = BidiFormatter.getInstance(locale)
    val folder = entry.folder
    val name = bidi.unicodeWrap(folder.displayName)
    val relative = folder.id.relativePath.split('/').filter(String::isNotEmpty).joinToString("/") { bidi.unicodeWrap(it) }
    val path = if (entry.showVolume) stringResource(R.string.browse_folder_context, volumeLabel(folder.id.volumeName), relative)
        else relative
    val count = pluralStringResource(R.plurals.browse_album_item_count, folder.itemCount,
        NumberFormat.getIntegerInstance(locale).format(folder.itemCount))
    val description = stringResource(R.string.browse_folder_description, name, count, path)
    Box(Modifier.testTag("search-folder:${folder.id.relativePath}")) {
        CollectionRow(name, count, description, folder.cover, preview, onOpen = { onOpen(folder.id) }, path = path,
            folderBadge = true, position = entry.position)
    }
}

@Composable
private fun SearchToggle(entry: SearchGridEntry.Toggle, onClick: () -> Unit) {
    val count = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(entry.total)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterStart) {
        TextButton(onClick, Modifier.heightIn(min = 48.dp).testTag("search-toggle:${entry.section}")) {
            Text(if (entry.expanded) stringResource(R.string.browse_search_show_fewer)
                else stringResource(R.string.browse_search_show_all, count))
        }
    }
}

@Composable
private fun SearchTile(tile: MediaTile, tilePx: Int, preview: TimelinePreview) {
    val name = BidiFormatter.getInstance(LocalConfiguration.current.locales[0]).unicodeWrap(tile.displayName)
    val description = withMediaDetails(tile, mediaTypeDescription(tile, name))
    val lastViewed = LocalLastViewedMedia.current.value == tile.key
    val viewedDescription = if (lastViewed) stringResource(R.string.browse_last_viewed_item_description, description)
        else description
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(MaterialTheme.shapes.small)
        .background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
        preview(tile, viewedDescription, stringResource(R.string.browse_timeline_preview_unavailable), tilePx,
            Modifier.fillMaxSize().semantics(mergeDescendants = true) {})
        if (lastViewed) LastViewedLabel(Modifier.align(Alignment.TopStart))
        MediaTypeBadge(tile, Modifier.align(Alignment.BottomEnd))
    }
}
