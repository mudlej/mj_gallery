package com.mudlej.mjgallery.design

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteForever
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FileCopy
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.PermMedia
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

enum class MjIconGlyph {
    COPY,
    MOVE,
    SHARE,
    TRASH,
    RESTORE,
    UNHIDE,
    DELETE_FOREVER,
    BACK,
    SEARCH,
    CLEAR,
    GRID,
    LIST,
    SORT,
    FAVORITE,
    FOLDER,
    MANAGE_ACCESS,
    REFRESH,
    SETTINGS,
    ALBUMS,
    CHEVRON_FORWARD,
    UNLOCK,
}

const val MJ_TOP_APP_BAR_TITLE_TAG = "mj-top-app-bar-title"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MjTopAppBar(
    title: String,
    modifier: Modifier = Modifier,
    titleContentDescription: String? = null,
    navigation: (@Composable () -> Unit)? = null,
    compactTitle: String? = null,
    collapsed: (() -> Float)? = null,
    actions: @Composable RowScope.() -> Unit = {},
) {
    var compact by remember(title, compactTitle) { mutableStateOf(false) }
    TopAppBar(
        title = {
            MjBuildMarked(shown = compactTitle == null) {
                Text(
                    text = if (compact && compactTitle != null) compactTitle else title,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier
                        .testTag(MJ_TOP_APP_BAR_TITLE_TAG)
                        .then(
                            if (collapsed == null) Modifier else Modifier.graphicsLayer {
                                val shown = ((collapsed() - 0.55f) / 0.45f).coerceIn(0f, 1f)
                                alpha = shown
                                translationY = (1f - shown) * 10.dp.toPx()
                            },
                        )
                        .then(
                            if (titleContentDescription == null) Modifier else Modifier.semantics {
                                contentDescription = titleContentDescription
                            },
                        ),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    onTextLayout = { if (compactTitle != null && !compact && it.hasVisualOverflow) compact = true },
                )
            }
        },
        modifier = modifier,
        navigationIcon = { navigation?.invoke() },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surface,
            scrolledContainerColor = MaterialTheme.colorScheme.surface,
        ),
        windowInsets = WindowInsets(0, 0, 0, 0),
    )
}

@Composable
private fun MjBuildMarked(shown: Boolean, title: @Composable () -> Unit) {
    val mark = stringResource(R.string.design_build_mark)
    if (!shown || mark.isEmpty()) return title()
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Surface(
            shape = MaterialTheme.shapes.small,
            color = MaterialTheme.colorScheme.tertiaryContainer,
            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
        ) {
            Text(
                text = mark,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                maxLines = 1,
            )
        }
        title()
    }
}

@Composable
fun MjTopAppBarIconButton(
    glyph: MjIconGlyph,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
) {
    MjTooltip(contentDescription) {
        FilledTonalIconButton(
            onClick = onClick,
            shapes = IconButtonDefaults.shapes(),
            enabled = enabled,
            modifier = modifier.padding(horizontal = 2.dp),
            colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = MaterialTheme.colorScheme.onSurface,
                disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.5f),
            ),
        ) {
            Icon(
                imageVector = glyph.imageVector(selected),
                contentDescription = contentDescription,
            )
        }
    }
}

@Composable
fun MjIcon(
    glyph: MjIconGlyph,
    color: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    Icon(
        imageVector = glyph.imageVector(selected = false),
        contentDescription = contentDescription,
        modifier = modifier,
        tint = color,
    )
}

internal fun MjIconGlyph.imageVector(selected: Boolean): ImageVector = when (this) {
    MjIconGlyph.COPY -> Icons.Rounded.FileCopy
    MjIconGlyph.MOVE -> Icons.AutoMirrored.Rounded.DriveFileMove
    MjIconGlyph.TRASH -> Icons.Rounded.DeleteOutline
    MjIconGlyph.RESTORE -> Icons.Rounded.Restore
    MjIconGlyph.UNHIDE -> Icons.Rounded.Visibility
    MjIconGlyph.DELETE_FOREVER -> Icons.Rounded.DeleteForever
    MjIconGlyph.SHARE -> Icons.Rounded.Share
    MjIconGlyph.BACK -> Icons.AutoMirrored.Rounded.ArrowBack
    MjIconGlyph.SEARCH -> Icons.Rounded.Search
    MjIconGlyph.CLEAR -> Icons.Rounded.Close
    MjIconGlyph.GRID -> Icons.Rounded.GridView
    MjIconGlyph.LIST -> Icons.AutoMirrored.Rounded.ViewList
    MjIconGlyph.SORT -> Icons.AutoMirrored.Rounded.Sort
    MjIconGlyph.FAVORITE -> if (selected) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder
    MjIconGlyph.FOLDER -> Icons.Rounded.Folder
    MjIconGlyph.MANAGE_ACCESS -> Icons.Rounded.PermMedia
    MjIconGlyph.REFRESH -> Icons.Rounded.Refresh
    MjIconGlyph.SETTINGS -> Icons.Rounded.Settings
    MjIconGlyph.UNLOCK -> Icons.Rounded.LockOpen
    MjIconGlyph.ALBUMS -> Icons.Rounded.PhotoLibrary
    MjIconGlyph.CHEVRON_FORWARD -> Icons.AutoMirrored.Rounded.KeyboardArrowRight
}
