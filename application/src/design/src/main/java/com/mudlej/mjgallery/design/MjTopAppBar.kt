package com.mudlej.mjgallery.design

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Sort
import androidx.compose.material.icons.automirrored.outlined.ViewList
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.GridView
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.PermMedia
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

enum class MjIconGlyph {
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
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
) {
    TopAppBar(
        title = {
            Text(
                text = title,
                modifier = if (titleContentDescription == null) Modifier else Modifier.semantics {
                    contentDescription = titleContentDescription
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        },
        modifier = modifier,
        navigationIcon = { navigation?.invoke() },
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
            scrolledContainerColor = MaterialTheme.colorScheme.surfaceContainer,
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
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
    ) {
        Icon(
            imageVector = glyph.imageVector(selected),
            contentDescription = contentDescription,
        )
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
