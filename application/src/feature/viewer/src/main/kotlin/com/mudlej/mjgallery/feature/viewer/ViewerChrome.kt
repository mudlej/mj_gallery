package com.mudlej.mjgallery.feature.viewer

import android.text.BidiFormatter
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import com.mudlej.mjgallery.design.MjOverflowItem
import com.mudlej.mjgallery.design.MjOverflowMenu
import com.mudlej.mjgallery.design.MjTooltip
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership

internal enum class ViewerCommand { SHARE, EDIT, DETAILS, TRASH, RESTORE, DELETE_FOREVER, UNHIDE, COPY, MOVE, HIDE }

internal data class ViewerCommands(val island: List<ViewerCommand>, val menu: List<ViewerCommand>)

internal fun viewerCommands(
    membership: MediaCollectionMembership,
    details: Boolean,
    transfers: Boolean,
    playing: Boolean,
    edit: Boolean = false,
): ViewerCommands {
    val info = ViewerCommand.DETAILS.takeIf { details }
    val primary = when (membership) {
        is MediaCollectionMembership.Trash -> listOfNotNull(ViewerCommand.RESTORE, info, ViewerCommand.DELETE_FOREVER)
        is MediaCollectionMembership.Hidden ->
            listOfNotNull(ViewerCommand.SHARE, info, ViewerCommand.UNHIDE.takeIf { membership.unhidesItems() })
        else -> listOfNotNull(ViewerCommand.SHARE, ViewerCommand.EDIT.takeIf { edit }, info, ViewerCommand.TRASH)
    }
    val secondary = when (membership) {
        is MediaCollectionMembership.Trash, is MediaCollectionMembership.Hidden -> emptyList()
        else -> listOfNotNull(ViewerCommand.COPY.takeIf { transfers }, ViewerCommand.MOVE.takeIf { transfers },
            ViewerCommand.HIDE)
    }
    return if (playing) ViewerCommands(emptyList(), primary + secondary) else ViewerCommands(primary, secondary)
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
    val menu = commands.menu.map { command -> MjOverflowItem(command.label(), actionable) { onCommand(command) } }
    CompositionLocalProvider(LocalContentColor provides Color.White) {
        Row(Modifier.fillMaxWidth().align(Alignment.TopCenter).testTag("viewer-title")
            .titleScrim(TITLE_FADE)
            .windowInsetsPadding(insets.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
            .padding(start = 4.dp, end = 4.dp, top = 4.dp, bottom = TITLE_FADE),
            verticalAlignment = Alignment.CenterVertically) {
            ViewerAction(Icons.AutoMirrored.Default.ArrowBack, stringResource(R.string.viewer_close), onClick = onClose)
            Column(Modifier.weight(1f).padding(horizontal = 4.dp)) {
                Text(BidiFormatter.getInstance().unicodeWrap(title), color = Color.White,
                    style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(position, color = Color.White.copy(alpha = SECONDARY_TEXT_ALPHA), style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            MjOverflowMenu(menu)
        }
    }
    if (commands.island.isNotEmpty()) ViewerActionIsland(Modifier.align(Alignment.BottomCenter)
        .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
        .padding(bottom = 16.dp)) {
        commands.island.forEach { command ->
            val icon = command.icon() ?: return@forEach
            ViewerAction(icon, command.label(), actionable,
                tint = if (command == ViewerCommand.DELETE_FOREVER) MaterialTheme.colorScheme.error else Color.Unspecified) {
                onCommand(command)
            }
        }
    }
}

private fun Modifier.titleScrim(fade: Dp) = drawBehind {
    val solid = ((size.height - fade.toPx()) / size.height).coerceIn(0f, 1f)
    drawRect(Brush.verticalGradient(0f to TITLE_SCRIM, solid to TITLE_SCRIM, 1f to Color.Transparent))
}

@Composable
private fun ViewerCommand.label(): String = stringResource(when (this) {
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
})

private fun ViewerCommand.icon(): ImageVector? = when (this) {
    ViewerCommand.SHARE -> Icons.Default.Share
    ViewerCommand.EDIT -> Icons.Outlined.Edit
    ViewerCommand.DETAILS -> Icons.Outlined.Info
    ViewerCommand.TRASH -> Icons.Default.Delete
    ViewerCommand.RESTORE -> Icons.Outlined.Restore
    ViewerCommand.DELETE_FOREVER -> Icons.Default.DeleteForever
    ViewerCommand.UNHIDE -> Icons.Default.Visibility
    ViewerCommand.COPY, ViewerCommand.MOVE, ViewerCommand.HIDE -> null
}

@Composable
private fun ViewerAction(icon: ImageVector, label: String, enabled: Boolean = true,
    tint: Color = Color.Unspecified, onClick: () -> Unit) {
    MjTooltip(label) {
        IconButton(onClick = onClick, enabled = enabled) {
            Icon(icon, label, tint = if (tint == Color.Unspecified || !enabled) LocalContentColor.current else tint)
        }
    }
}

@Composable
private fun ViewerActionIsland(modifier: Modifier, content: @Composable RowScope.() -> Unit) {
    Surface(modifier.testTag("viewer-actions"), shape = CircleShape,
        color = Color.Black.copy(alpha = 0.72f), contentColor = Color.White,
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f))) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(20.dp),
            verticalAlignment = Alignment.CenterVertically, content = content)
    }
}

internal val ISLAND_CLEARANCE = 88.dp
private val TITLE_FADE = 28.dp
private val TITLE_SCRIM = Color.Black.copy(alpha = 0.72f)
private const val SECONDARY_TEXT_ALPHA = 0.72f
