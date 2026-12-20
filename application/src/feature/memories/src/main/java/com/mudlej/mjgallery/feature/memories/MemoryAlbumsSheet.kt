package com.mudlej.mjgallery.feature.memories

import android.provider.MediaStore
import android.text.BidiFormatter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.MjModalSheet
import com.mudlej.mjgallery.design.MjCorners
import com.mudlej.mjgallery.design.MjGroupPosition
import com.mudlej.mjgallery.design.MjGroupRowGap
import com.mudlej.mjgallery.design.MjSnackbarHost
import com.mudlej.mjgallery.design.ltrSegmentsIsolated
import com.mudlej.mjgallery.design.mjGroupPosition
import com.mudlej.mjgallery.design.shape
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.library.MemoryAlbumChoice
import com.mudlej.mjgallery.media.PreviewRenderer
import kotlinx.coroutines.flow.Flow

const val MEMORIES_ALBUMS_SHEET_TEST_TAG = "memories-albums-sheet"
private val CoverSize = 52.dp
private val CoverShape = RoundedCornerShape(MjCorners.thumbnail)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MemoryAlbumsSheet(
    state: MemorySourcesState,
    renderer: PreviewRenderer,
    onToggle: (AlbumId, Boolean) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit,
    writeFailed: Flow<Unit>,
) {
    val snackbar = remember { SnackbarHostState() }
    val failed = stringResource(R.string.memories_albums_write_failed)
    LaunchedEffect(writeFailed, snackbar, failed) {
        writeFailed.collect { snackbar.show(failed, MessageLength.MEDIUM) }
    }
    MjModalSheet(onDismiss) {
        Box(Modifier.fillMaxWidth()) {
            MemoryAlbumsContent(state, renderer, onToggle, onReset)
            MjSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
        }
    }
}

@Composable
fun MemoryAlbumsContent(
    state: MemorySourcesState,
    renderer: PreviewRenderer,
    onToggle: (AlbumId, Boolean) -> Unit,
    onReset: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val locale = LocalConfiguration.current.locales[0]
    val formats = remember(locale) { MemoryFormats(locale) }
    LazyColumn(modifier.fillMaxWidth().testTag(MEMORIES_ALBUMS_SHEET_TEST_TAG), contentPadding = PaddingValues(bottom = 24.dp)) {
        item(key = "title", contentType = "header") {
            Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp).padding(bottom = 16.dp)) {
                Text(
                    text = stringResource(R.string.memories_albums_title),
                    style = MaterialTheme.typography.headlineSmallEmphasized,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = stringResource(R.string.memories_albums_message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
        }
        when (state) {
            MemorySourcesState.Loading -> item(key = "note") { SheetNote(stringResource(R.string.memories_albums_loading)) }
            MemorySourcesState.Unavailable -> item(key = "note") { SheetNote(stringResource(R.string.memories_albums_unavailable)) }
            is MemorySourcesState.Ready -> {
                if (state.choices.isEmpty()) item(key = "note") { SheetNote(stringResource(R.string.memories_albums_none)) }
                itemsIndexed(
                    state.choices,
                    key = { _, choice -> "${choice.album.volumeName}\u0000${choice.album.relativePath}" },
                    contentType = { _, _ -> "album" },
                ) { index, choice ->
                    MemoryAlbumRow(
                        choice = choice,
                        volumeLabel = state.volumeLabels[choice.album.volumeName],
                        position = mjGroupPosition(index, state.choices.size),
                        renderer = renderer,
                        formats = formats,
                        onToggle = { onToggle(choice.album, it) },
                    )
                }
                item(key = "reset", contentType = "reset") {
                    TextButton(
                        onClick = onReset,
                        shapes = ButtonDefaults.shapes(),
                        enabled = state.canReset,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 8.dp).heightIn(min = 48.dp),
                    ) { Text(stringResource(R.string.memories_albums_reset)) }
                }
            }
        }
    }
}

@Composable
private fun SheetNote(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp),
    )
}

@Composable
private fun MemoryAlbumRow(
    choice: MemoryAlbumChoice,
    volumeLabel: String?,
    position: MjGroupPosition,
    renderer: PreviewRenderer,
    formats: MemoryFormats,
    onToggle: (Boolean) -> Unit,
) {
    val label = volumeLabel?.takeIf { it.isNotBlank() } ?: stringResource(
        if (choice.album.volumeName == MediaStore.VOLUME_EXTERNAL_PRIMARY) R.string.memories_albums_volume_internal
        else R.string.memories_albums_volume_external,
    )
    val name = memoryAlbumName(choice.album, label)
    val path = remember(choice.album) { memoryAlbumPath(choice.album) }
    val count = pluralStringResource(
        R.plurals.memories_item_count, choice.itemCount, formats.number(choice.itemCount),
    )
    val colors = MaterialTheme.colorScheme
    val container = if (choice.included) colors.secondaryContainer else colors.surfaceContainerHigh
    val title = if (choice.included) colors.onSecondaryContainer else colors.onSurface
    val supporting = if (choice.included) colors.onSecondaryContainer else colors.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .padding(bottom = if (position == MjGroupPosition.LAST || position == MjGroupPosition.SINGLE) 0.dp else MjGroupRowGap)
            .clip(position.shape())
            .background(container)
            .heightIn(min = 72.dp)
            .toggleable(value = choice.included, role = Role.Checkbox, onValueChange = onToggle)
            .padding(start = 12.dp, end = 16.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        MemoryCover(choice.cover, CoverSize, renderer, Modifier.size(CoverSize).clip(CoverShape))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.titleMediumEmphasized, color = title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (path != null) {
                if (choice.album.volumeName != MediaStore.VOLUME_EXTERNAL_PRIMARY) Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = supporting,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = path,
                    style = MaterialTheme.typography.bodySmall,
                    color = supporting,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(count, style = MaterialTheme.typography.bodySmall, color = supporting)
        }
        Checkbox(checked = choice.included, onCheckedChange = null)
    }
}

@Composable
private fun memoryAlbumName(album: AlbumId, volumeLabel: String): String {
    val segment = album.relativePath.split('/').lastOrNull(String::isNotEmpty)
    val locale = LocalConfiguration.current.locales[0]
    return remember(album, volumeLabel, locale) {
        BidiFormatter.getInstance(locale).unicodeWrap(segment ?: volumeLabel)
    }
}

internal fun memoryAlbumPath(album: AlbumId): String? = album.relativePath.trimEnd('/').takeIf { it.isNotEmpty() }
    ?.let(::ltrSegmentsIsolated)
