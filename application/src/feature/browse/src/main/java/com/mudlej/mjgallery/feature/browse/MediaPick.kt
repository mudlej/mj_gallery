package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest

class MediaPick(
    val title: String,
    val onClose: () -> Unit,
    val onPick: (MediaTile) -> Unit,
    val accepts: (MediaTile) -> Boolean = { true },
    val selected: Set<MediaKey> = emptySet(),
)

@Composable
internal fun rememberPickMediaPreview(renderer: PreviewRenderer, pick: MediaPick): TimelinePreview {
    val current by rememberUpdatedState(pick)
    return remember(renderer) {
        object : TimelinePreview {
            override val ownsSemantics = true
            @Composable
            override fun invoke(
                tile: MediaTile,
                contentDescription: String,
                failureDescription: String,
                settledTileEdgePx: Int,
                modifier: Modifier,
            ) {
                val accepted = current.accepts(tile)
                val base = modifier
                    .then(if (accepted) Modifier.clickable(
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.browse_choose_item),
                    ) { current.onPick(tile) } else Modifier.alpha(0.38f))
                    .semantics {
                        this.contentDescription = contentDescription
                        if (tile.key in current.selected) this.selected = true
                    }
                    .testTag("pick-media:${tile.key.volumeName}:${tile.key.kind}:${tile.key.mediaStoreId}")
                Box(base) {
                    renderer(PreviewRequest(tile.toPreviewSource(settledTileEdgePx), contentDescription, failureDescription),
                        Modifier.fillMaxSize().clearAndSetSemantics {})
                    if (tile.key in current.selected) {
                        Box(
                            Modifier
                                .align(Alignment.TopEnd)
                                .padding(6.dp)
                                .size(24.dp)
                                .background(MaterialTheme.colorScheme.primary, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                Icons.Rounded.Check,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
