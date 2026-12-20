package com.mudlej.mjgallery.feature.viewer

import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.ContentCopy
import android.text.BidiFormatter
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Wallpaper
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjFloatingToolbar
import com.mudlej.mjgallery.design.MjOverflowItem
import com.mudlej.mjgallery.design.MjOverflowMenu
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjToolbarAction
import com.mudlej.mjgallery.design.MjTooltip
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.PinOrigin
import com.mudlej.mjgallery.domain.media.PinScope
import com.mudlej.mjgallery.domain.media.offersFavorite

internal enum class ViewerCommand {
    SHARE, RESTORE, EDIT, DETAILS, FAVORITE, UNFAVORITE, PIN, UNPIN, WALLPAPER, COPY, MOVE, HIDE, LOCK, UNHIDE, TRASH, DELETE_FOREVER
}

private val ROW_LEADS = setOf(ViewerCommand.SHARE, ViewerCommand.RESTORE, ViewerCommand.EDIT, ViewerCommand.DETAILS)

internal enum class ViewerPinPlace { TIMELINE, ALBUM, FOLDER }

internal data class ViewerCommands(
    val island: List<ViewerCommand>,
    val menu: List<ViewerCommand>,
    val pinPlace: ViewerPinPlace? = null,
)

internal fun viewerCommands(
    membership: MediaCollectionMembership,
    details: Boolean,
    transfers: Boolean,
    playing: Boolean,
    edit: Boolean = false,
    lock: Boolean = false,
    pinned: Boolean? = null,
    wallpaper: Boolean = false,
    favorite: Boolean? = null,
): ViewerCommands {
    if (membership == MediaCollectionMembership.Locked) return ViewerCommands(emptyList(), emptyList())
    val info = ViewerCommand.DETAILS.takeIf { details }
    val primary = when (membership) {
        is MediaCollectionMembership.Trash -> listOfNotNull(ViewerCommand.RESTORE, info, ViewerCommand.DELETE_FOREVER)
        is MediaCollectionMembership.Hidden ->
            listOfNotNull(ViewerCommand.SHARE, info, ViewerCommand.UNHIDE.takeIf { membership.unhidesItems() })
        else -> listOfNotNull(ViewerCommand.SHARE, ViewerCommand.EDIT.takeIf { edit }, info,
            favorite?.takeIf { membership.offersFavorite }?.let { if (it) ViewerCommand.UNFAVORITE else ViewerCommand.FAVORITE },
            ViewerCommand.TRASH)
    }
    val secondary = when (membership) {
        is MediaCollectionMembership.Trash, is MediaCollectionMembership.Hidden -> emptyList()
        else -> listOfNotNull(when (pinned) { true -> ViewerCommand.UNPIN; false -> ViewerCommand.PIN; null -> null },
            ViewerCommand.WALLPAPER.takeIf { wallpaper }, ViewerCommand.COPY.takeIf { transfers }, ViewerCommand.MOVE.takeIf { transfers },
            ViewerCommand.HIDE, ViewerCommand.LOCK.takeIf { lock })
    }
    val place = pinned?.let { membership.pinPlace() }
    return ViewerCommands(if (playing) emptyList() else primary, (primary + secondary).sorted(), place)
}

private fun MediaCollectionMembership.pinPlace(): ViewerPinPlace = when (this) {
    MediaCollectionMembership.Timeline -> ViewerPinPlace.TIMELINE
    is MediaCollectionMembership.Folder -> ViewerPinPlace.FOLDER
    is MediaCollectionMembership.Pinned -> when {
        scope == PinScope.Timeline -> ViewerPinPlace.TIMELINE
        origin == PinOrigin.FOLDER -> ViewerPinPlace.FOLDER
        else -> ViewerPinPlace.ALBUM
    }
    else -> ViewerPinPlace.ALBUM
}

@Composable
internal fun BoxScope.ViewerChrome(
    title: String,
    position: String,
    commands: ViewerCommands,
    actionable: Boolean,
    insets: WindowInsets,
    onClose: () -> Unit,
    onCommand: (ViewerCommand) -> Unit,
) {
    val items = commands.menu.associateWith { command -> MjOverflowItem(command.label(commands.pinPlace), actionable,
        command.icon(), command == ViewerCommand.DELETE_FOREVER || command == ViewerCommand.TRASH) { onCommand(command) } }
    val menu = menuRows(commands.menu).map { row -> items.getValue(row.first()).copy(alongside = row.drop(1).map(items::getValue)) }
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).testTag("viewer-title")
            .titleScrim(TITLE_FADE)
            .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = TITLE_FADE),
            verticalAlignment = Alignment.CenterVertically) {
            val close = stringResource(R.string.viewer_close)
            MjTooltip(close) {
                IconButton(onClick = onClose, shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.size(MjSizes.minimumTouchTarget)) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, close)
                }
            }
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(BidiFormatter.getInstance().unicodeWrap(title), color = Color.White,
                    style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(position, color = Color.White.copy(alpha = SECONDARY_TEXT_ALPHA),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            MjOverflowMenu(menu)
        }
    }
    if (commands.island.isNotEmpty()) MjFloatingToolbar(Modifier.align(Alignment.BottomCenter)
        .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
        .padding(bottom = ISLAND_MARGIN).testTag("viewer-actions")) {
        commands.island.forEach { command ->
            val icon = command.icon() ?: return@forEach
            if (command == ViewerCommand.DELETE_FOREVER) DestructiveAction(icon, command.label(commands.pinPlace), actionable) { onCommand(command) }
            else MjToolbarAction(icon, command.label(commands.pinPlace), { onCommand(command) },
                Modifier.padding(horizontal = ISLAND_ACTION_GAP), enabled = actionable)
        }
    }
}

internal fun menuRows(menu: List<ViewerCommand>): List<List<ViewerCommand>> {
    val rows = mutableListOf<List<ViewerCommand>>()
    menu.filter { it in ROW_LEADS }.takeIf { it.isNotEmpty() }?.let(rows::add)
    menu.filterNot { it in ROW_LEADS }.forEach { command ->
        if (command == ViewerCommand.MOVE && rows.lastOrNull() == listOf(ViewerCommand.COPY)) rows[rows.lastIndex] = listOf(ViewerCommand.COPY, ViewerCommand.MOVE)
        else rows += listOf(command)
    }
    return rows
}

private fun Modifier.titleScrim(fade: Dp) = drawBehind {
    val solid = ((size.height - fade.toPx()) / size.height).coerceIn(0f, 1f)
    drawRect(Brush.verticalGradient(0f to TITLE_SCRIM, solid to TITLE_SCRIM, 1f to Color.Transparent))
}

@Composable
private fun ViewerCommand.label(place: ViewerPinPlace?): String = stringResource(when (this) {
    ViewerCommand.SHARE -> R.string.viewer_share
    ViewerCommand.EDIT -> R.string.viewer_edit
    ViewerCommand.DETAILS -> R.string.viewer_details
    ViewerCommand.TRASH -> R.string.viewer_trash
    ViewerCommand.RESTORE -> R.string.viewer_restore
    ViewerCommand.DELETE_FOREVER -> R.string.viewer_delete_forever
    ViewerCommand.UNHIDE -> R.string.viewer_unhide
    ViewerCommand.COPY -> R.string.viewer_copy
    ViewerCommand.MOVE -> R.string.viewer_move
    ViewerCommand.HIDE -> R.string.viewer_hide
    ViewerCommand.LOCK -> R.string.viewer_lock
    ViewerCommand.PIN -> when (place) {
        ViewerPinPlace.TIMELINE -> R.string.viewer_pin_timeline
        ViewerPinPlace.FOLDER -> R.string.viewer_pin_folder
        else -> R.string.viewer_pin_album
    }
    ViewerCommand.UNPIN -> when (place) {
        ViewerPinPlace.TIMELINE -> R.string.viewer_unpin_timeline
        ViewerPinPlace.FOLDER -> R.string.viewer_unpin_folder
        else -> R.string.viewer_unpin_album
    }
    ViewerCommand.WALLPAPER -> R.string.viewer_wallpaper
    ViewerCommand.FAVORITE -> R.string.viewer_favorite_add
    ViewerCommand.UNFAVORITE -> R.string.viewer_favorite_remove
})

private fun ViewerCommand.icon(): ImageVector? = when (this) {
    ViewerCommand.SHARE -> Icons.Rounded.Share
    ViewerCommand.EDIT -> Icons.Rounded.Edit
    ViewerCommand.DETAILS -> Icons.Rounded.Info
    ViewerCommand.TRASH -> Icons.Rounded.DeleteOutline
    ViewerCommand.RESTORE -> Icons.Rounded.Restore
    ViewerCommand.DELETE_FOREVER -> Icons.Rounded.DeleteForever
    ViewerCommand.UNHIDE -> Icons.Rounded.Visibility
    ViewerCommand.COPY -> Icons.Rounded.ContentCopy
    ViewerCommand.MOVE -> Icons.AutoMirrored.Rounded.DriveFileMove
    ViewerCommand.HIDE -> Icons.Rounded.VisibilityOff
    ViewerCommand.LOCK -> Icons.Rounded.Lock
    ViewerCommand.PIN -> Icons.Rounded.PushPin
    ViewerCommand.UNPIN -> Icons.Outlined.PushPin
    ViewerCommand.WALLPAPER -> Icons.Rounded.Wallpaper
    ViewerCommand.FAVORITE -> Icons.Rounded.FavoriteBorder
    ViewerCommand.UNFAVORITE -> Icons.Rounded.Favorite
}

@Composable
private fun DestructiveAction(icon: ImageVector, label: String, enabled: Boolean, onClick: () -> Unit) {
    MjTooltip(label) {
        FilledTonalIconButton(onClick = onClick, shapes = IconButtonDefaults.shapes(), enabled = enabled,
            modifier = Modifier.padding(horizontal = ISLAND_ACTION_GAP).size(MjSizes.minimumTouchTarget),
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer)) {
            Icon(icon, label)
        }
    }
}

val ISLAND_CLEARANCE = 96.dp
private val ISLAND_MARGIN = 16.dp
private val ISLAND_ACTION_GAP = 4.dp
private val TITLE_FADE = 28.dp
private val TITLE_SCRIM = Color.Black.copy(alpha = 0.72f)
private const val SECONDARY_TEXT_ALPHA = 0.72f
