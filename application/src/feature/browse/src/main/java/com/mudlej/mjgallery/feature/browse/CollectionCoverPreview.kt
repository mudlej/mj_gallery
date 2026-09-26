package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.background
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.CoverCollection
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest

internal fun interface CollectionCoverPreview {
    fun cachedSource(collection: CoverCollection, primary: MediaTile): MediaTile = primary
    @Composable operator fun invoke(collection: CoverCollection, revision: Long, authority: LibraryVisibility?, count: Int, primary: MediaTile,
        description: String, failure: String, edge: Int, modifier: Modifier)
}

@Composable
internal fun rememberCollectionCoverPreview(model: CollectionCoverViewModel, renderer: PreviewRenderer): CollectionCoverPreview =
    remember(model, renderer) {
        object : CollectionCoverPreview {
            override fun cachedSource(collection: CoverCollection, primary: MediaTile) = model.cachedSource(collection, primary)
            @Composable override fun invoke(collection: CoverCollection, revision: Long, authority: LibraryVisibility?, count: Int,
                primary: MediaTile, description: String, failure: String, edge: Int, modifier: Modifier) {
                val selection = remember(model, collection) { model.selection(collection) }
                val update by rememberUpdatedState { selection.update(revision, count, primary, authority) }
                LifecycleStartEffect(selection) {
                    selection.start()
                    update()
                    onStopOrDispose { selection.stop() }
                }
                LaunchedEffect(selection, revision, authority, primary, count) { update() }
                val state by selection.state.collectAsStateWithLifecycle()
                Box(modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest)) {
                    val layers = if (!state.initialized) listOf(primary)
                        else listOfNotNull(state.shown, state.pending).distinctBy { Triple(it.key, it.generationModified, it.size) }
                    layers.forEach { tile ->
                        key(tile.key, tile.generationModified, tile.size) {
                            val displayed = state.shown?.sameCoverSource(tile) == true
                            val visible = displayed || state.shown == null
                            renderer(PreviewRequest(tile.toPreviewSource(edge, cover = true), description, failure,
                                retryAllowance = if (displayed) 2 else state.retriesLeft,
                                followUp = !displayed && state.followUp,
                                onEvent = { selection.completed(tile, it) }, allowRetry = false, showFailure = false),
                                Modifier.fillMaxSize().alpha(if (visible) 1f else 0f).clearAndSetSemantics {})
                        }
                    }
                    if (state.initialized && state.shown == null && state.pending == null) Icon(
                        if (collection is CoverCollection.Folder) Icons.Outlined.Folder else Icons.Outlined.PhotoLibrary,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.align(Alignment.Center).fillMaxHeight(.4f).aspectRatio(1f),
                    )
                }
            }
        }
    }
