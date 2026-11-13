package com.mudlej.mjgallery.design

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FileCopy
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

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
    CHEVRON_FORWARD,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MjTopAppBar(
    title: String,
    modifier: Modifier = Modifier,
    titleContentDescription: String? = null,
    navigation: (@Composable () -> Unit)? = null,
    compactTitle: String? = null,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
) {
    var compact by remember(title, compactTitle) { mutableStateOf(false) }
    TopAppBar(
        title = {
            Text(
                text = if (compact && compactTitle != null) compactTitle else title,
                style = if (navigation == null) {
                    MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.SemiBold, fontSize = 26.sp, lineHeight = 32.sp)
                } else {
                    MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium)
                },
                modifier = if (titleContentDescription == null) Modifier else Modifier.semantics {
                    contentDescription = titleContentDescription
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                onTextLayout = { if (compactTitle != null && !compact && it.hasVisualOverflow) compact = true },
            )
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
fun MjTopAppBarIconButton(
    glyph: MjIconGlyph,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
) {
    MjTooltip(contentDescription) {
        IconButton(
            onClick = onClick,
            enabled = enabled,
            modifier = modifier.padding(horizontal = 2.dp),
            colors = IconButtonDefaults.iconButtonColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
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

private fun MjIconGlyph.imageVector(selected: Boolean): ImageVector = when (this) {
    MjIconGlyph.COPY -> Icons.Outlined.FileCopy
    MjIconGlyph.MOVE -> Icons.AutoMirrored.Outlined.DriveFileMove
    MjIconGlyph.TRASH -> Icons.Outlined.DeleteOutline
    MjIconGlyph.RESTORE -> Icons.Outlined.RestoreFromTrash
    MjIconGlyph.UNHIDE -> Icons.Outlined.Visibility
    MjIconGlyph.DELETE_FOREVER -> Icons.Outlined.DeleteForever
    MjIconGlyph.SHARE -> Icons.Outlined.Share
    MjIconGlyph.BACK -> Icons.AutoMirrored.Outlined.ArrowBack
    MjIconGlyph.SEARCH -> Icons.Outlined.Search
    MjIconGlyph.CLEAR -> Icons.Outlined.Close
    MjIconGlyph.GRID -> Icons.Outlined.GridView
    MjIconGlyph.LIST -> Icons.AutoMirrored.Outlined.ViewList
    MjIconGlyph.SORT -> Icons.AutoMirrored.Outlined.Sort
    MjIconGlyph.FAVORITE -> if (selected) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder
    MjIconGlyph.FOLDER -> Icons.Outlined.Folder
    MjIconGlyph.MANAGE_ACCESS -> Icons.Outlined.PermMedia
    MjIconGlyph.REFRESH -> Icons.Outlined.Refresh
    MjIconGlyph.SETTINGS -> Icons.Outlined.Settings
    MjIconGlyph.CHEVRON_FORWARD -> Icons.AutoMirrored.Filled.KeyboardArrowRight
}
