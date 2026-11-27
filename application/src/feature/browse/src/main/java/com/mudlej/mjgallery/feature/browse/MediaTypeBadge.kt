package com.mudlej.mjgallery.feature.browse

import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjMediaOverlay
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile

val LocalMediaTypeBadges = staticCompositionLocalOf { true }

internal enum class MediaBadge { VIDEO, GIF }

internal fun MediaTile.badge(enabled: Boolean): MediaBadge? = when {
    !enabled -> null
    key.kind == MediaKind.VIDEO -> MediaBadge.VIDEO
    gif -> MediaBadge.GIF
    else -> null
}

@Composable
internal fun MediaTypeBadge(tile: MediaTile, modifier: Modifier = Modifier) {
    val video = (tile.badge(LocalMediaTypeBadges.current) ?: return) == MediaBadge.VIDEO
    Row(
        modifier = modifier
            .padding(6.dp)
            .background(MjMediaOverlay.container, RoundedCornerShape(50))
            .padding(start = if (video) 4.dp else 7.dp, end = 7.dp, top = 2.dp, bottom = 2.dp)
            .clearAndSetSemantics {}
            .testTag(if (video) "timeline-duration" else "timeline-gif"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        if (video) Icon(Icons.Filled.PlayArrow, null, tint = MjMediaOverlay.content, modifier = Modifier.size(16.dp))
        Text(
            text = if (video) tile.durationText() else "GIF",
            color = MjMediaOverlay.content,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            maxLines = 1,
        )
    }
}

private val MediaTile.gif get() = mimeType == "image/gif"

private fun MediaTile.durationText() = DateUtils.formatElapsedTime((durationMillis / 1_000L).coerceAtLeast(0L))

@Composable
internal fun mediaTypeDescription(tile: MediaTile, isolatedName: String): String = when {
    tile.key.kind == MediaKind.VIDEO -> stringResource(R.string.browse_trash_video_duration,
        stringResource(R.string.browse_timeline_video_description, isolatedName), tile.durationText())
    tile.gif -> stringResource(R.string.browse_timeline_gif_description, isolatedName)
    else -> isolatedName
}
