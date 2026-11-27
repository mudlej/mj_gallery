package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest

class MediaPick(
    val title: String,
    val onClose: () -> Unit,
    val onPick: (MediaTile) -> Unit,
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
                Box(modifier.clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.browse_choose_item),
                ) { current.onPick(tile) }
                    .semantics { this.contentDescription = contentDescription }
                    .testTag("pick-media:${tile.key.volumeName}:${tile.key.kind}:${tile.key.mediaStoreId}")) {
                    renderer(PreviewRequest(tile.toPreviewSource(settledTileEdgePx), contentDescription, failureDescription),
                        Modifier.fillMaxSize().clearAndSetSemantics {})
                }
            }
        }
    }
}
