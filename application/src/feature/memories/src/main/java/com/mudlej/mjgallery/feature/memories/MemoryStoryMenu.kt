package com.mudlej.mjgallery.feature.memories

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.mudlej.mjgallery.design.MjAnchoredMenu
import com.mudlej.mjgallery.design.MjOverflowItem
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile

const val MEMORY_STORY_MENU_TEST_TAG = "memory-story-menu"

enum class MemoryStoryMenuAction { FAVORITE, UNFAVORITE, DETAILS, WALLPAPER, HIDE, TRASH, OPEN_IN_ALBUM }

internal fun memoryStoryMenuActions(item: MediaTile, favorite: Boolean?): List<MemoryStoryMenuAction> = buildList {
    when (favorite) {
        false -> add(MemoryStoryMenuAction.FAVORITE)
        true -> add(MemoryStoryMenuAction.UNFAVORITE)
        null -> Unit
    }
    add(MemoryStoryMenuAction.DETAILS)
    if (item.key.kind == MediaKind.IMAGE) add(MemoryStoryMenuAction.WALLPAPER)
    add(MemoryStoryMenuAction.HIDE)
    add(MemoryStoryMenuAction.TRASH)
    add(MemoryStoryMenuAction.OPEN_IN_ALBUM)
}

@Composable
internal fun MemoryStoryMenu(
    item: MediaTile?,
    favorite: Boolean?,
    unavailable: Boolean,
    onAction: (MemoryStoryMenuAction, MediaTile) -> Unit,
    onShown: (Boolean) -> Unit,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val shown by rememberUpdatedState(onShown)
    LaunchedEffect(expanded) { shown(expanded) }
    val label = stringResource(com.mudlej.mjgallery.design.R.string.design_more_options)
    val entries = mutableListOf<MjOverflowItem>()
    if (item != null) {
        for (action in memoryStoryMenuActions(item, favorite)) {
            entries += MjOverflowItem(
                label = actionLabel(action),
                icon = actionIcon(action),
                destructive = action == MemoryStoryMenuAction.TRASH,
                onClick = { onAction(action, item) },
            )
        }
    }
    MjAnchoredMenu(
        expanded = expanded,
        onDismiss = { expanded = false },
        items = entries,
    ) {
        StoryIconButton(
            icon = Icons.Rounded.MoreVert,
            label = label,
            onClick = { expanded = true },
            modifier = Modifier.testTag(MEMORY_STORY_MENU_TEST_TAG),
            enabled = item != null && !unavailable,
        )
    }
}

@Composable
private fun actionLabel(action: MemoryStoryMenuAction): String = stringResource(
    when (action) {
        MemoryStoryMenuAction.FAVORITE -> R.string.memories_story_favorite_add
        MemoryStoryMenuAction.UNFAVORITE -> R.string.memories_story_favorite_remove
        MemoryStoryMenuAction.DETAILS -> R.string.memories_story_details
        MemoryStoryMenuAction.WALLPAPER -> R.string.memories_story_wallpaper
        MemoryStoryMenuAction.HIDE -> R.string.memories_story_hide
        MemoryStoryMenuAction.TRASH -> R.string.memories_story_trash
        MemoryStoryMenuAction.OPEN_IN_ALBUM -> R.string.memories_story_open_in_album
    },
)

private fun actionIcon(action: MemoryStoryMenuAction): ImageVector = when (action) {
    MemoryStoryMenuAction.FAVORITE -> Icons.Rounded.FavoriteBorder
    MemoryStoryMenuAction.UNFAVORITE -> Icons.Rounded.Favorite
    MemoryStoryMenuAction.DETAILS -> Icons.Rounded.Info
    MemoryStoryMenuAction.WALLPAPER -> Icons.Rounded.Wallpaper
    MemoryStoryMenuAction.HIDE -> Icons.Rounded.VisibilityOff
    MemoryStoryMenuAction.TRASH -> Icons.Rounded.DeleteOutline
    MemoryStoryMenuAction.OPEN_IN_ALBUM -> Icons.Rounded.PhotoLibrary
}
