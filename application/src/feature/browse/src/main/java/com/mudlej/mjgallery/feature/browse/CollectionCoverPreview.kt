package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.CoverCollection
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest

internal fun interface CollectionCoverPreview {
    fun cachedSource(collection: CoverCollection, primary: MediaTile): MediaTile = primary
    @Composable operator fun invoke(collection: CoverCollection, revision: Long, authority: com.mudlej.mjgallery.library.LibraryVisibility?, count: Int, primary: MediaTile,
        description: String, failure: String, edge: Int, modifier: Modifier)
}

@Composable
internal fun rememberCollectionCoverPreview(model: CollectionCoverViewModel, renderer: PreviewRenderer): CollectionCoverPreview =
    remember(model, renderer) {
        object : CollectionCoverPreview {
            override fun cachedSource(collection: CoverCollection, primary: MediaTile) = model.cachedSource(collection, primary)
            @Composable override fun invoke(collection: CoverCollection, revision: Long,
                authority: com.mudlej.mjgallery.library.LibraryVisibility?, count: Int, primary: MediaTile,
                description: String, failure: String, edge: Int, modifier: Modifier) {
                val selection = remember(model, collection) { model.selection(collection) }
                val update by rememberUpdatedState { selection.update(revision, count, primary, authority) }
                LifecycleStartEffect(selection) {
                    selection.start()
                    update()
                    onStopOrDispose { selection.stop() }
                }
                LaunchedEffect(selection, revision, authority, primary, count) { update() }
                val state by selection.state.collectAsStateWithLifecycle()
                Box(modifier) {
                    val layers = listOfNotNull(state.shown, state.pending).distinctBy { Triple(it.key, it.generationModified, it.size) }
                    layers.forEach { tile ->
                        key(tile.key, tile.generationModified, tile.size) {
                            val displayed = state.shown?.sameCoverSource(tile) == true
                            renderer(PreviewRequest(tile.toPreviewSource(edge), description, failure,
                                retryToken = state.retryToken, retryAllowance = if (displayed) 2 else state.retriesLeft,
                                followUp = !displayed && state.followUp,
                                onEvent = { selection.completed(tile, it) }, allowRetry = false),
                                Modifier.fillMaxSize().alpha(if (displayed) 1f else 0f).clearAndSetSemantics {})
                        }
                    }
                    if (state.failed) MjTopAppBarIconButton(MjIconGlyph.REFRESH, stringResource(R.string.browse_retry_cover),
                        selection::retry, Modifier.align(Alignment.Center)
                            .background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.small))
                }
            }
        }
    }
