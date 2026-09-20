package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import com.mudlej.mjgallery.domain.media.MediaTile

@Composable
internal fun rememberMovableCollectionPreview(preview: TimelinePreview): TimelinePreview {
    val current by rememberUpdatedState(preview)
    val content = remember {
        movableContentOf { value: CollectionPreview ->
            current(value.tile, value.description, value.failure, value.edge, value.modifier)
        }
    }
    return remember(content) {
        TimelinePreview { tile, description, failure, edge, modifier ->
            content(CollectionPreview(tile, description, failure, edge, modifier))
        }
    }
}

private data class CollectionPreview(
    val tile: MediaTile,
    val description: String,
    val failure: String,
    val edge: Int,
    val modifier: Modifier,
)
