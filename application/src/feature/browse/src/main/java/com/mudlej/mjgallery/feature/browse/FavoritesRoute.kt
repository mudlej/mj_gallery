package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.LoadState
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLargeHeader
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.design.mjLargeHeaderHeight
import com.mudlej.mjgallery.design.rememberMjHeaderScroll
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.FavoritesPagingFailure
import com.mudlej.mjgallery.library.MediaSelectionScope
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import java.text.NumberFormat

@Composable
fun FavoritesRoute(
    hiltViewModelFactory: ViewModelProvider.Factory,
    initialPreferences: AppPreferences,
    preferenceStore: PreferenceStore,
    previewRenderer: PreviewRenderer,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    layoutRegions: List<MjRootLayoutRegion> = emptyList(),
    onOpenMedia: ((MediaViewingRequest) -> Unit)? = null,
    viewerReturn: ViewerReturnRequest? = null,
    onViewerReturnPlaced: (ViewerReturnReceipt) -> Unit = {},
    visible: Boolean = true,
    onSelectionChanged: (Boolean) -> Unit = {},
    onShare: (List<MediaTile>) -> Unit = {},
    onTrash: (List<MediaTile>) -> Unit = {},
    onTransfer: MediaTransferAction? = null,
    onHide: MediaHideAction? = null,
    onLock: MediaLockAction? = null,
    onDetails: ((MediaTile) -> Unit)? = null,
    onFavorite: MediaFavoriteAction? = null,
) {
    val model: FavoritesViewModel = viewModel(factory = hiltViewModelFactory)
    val presentation by model.presentation.collectAsStateWithLifecycle()
    val returnState by model.returnState.collectAsStateWithLifecycle()
    val items = PagingCollection(presentation.generation, presentation.pages).collectAsPresentedPagingCollection().items
    val selection = rememberMediaSelection(hiltViewModelFactory, visible, onSelectionChanged)
    val selected by selection.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { selection.ensureScope(MediaSelectionScope.Favorites) }
    val preview = rememberSelectableMediaPreview(previewRenderer, selection, MediaSelectionScope.Favorites,
        onOpenMedia?.let { open -> { tile ->
            model.opened(tile)
            open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Favorites), tile))
        } })
    LaunchedEffect(viewerReturn) {
        if (viewerReturn == null) model.cancelReturn() else model.returnFromViewer(viewerReturn)
    }
    LaunchedEffect(returnState?.receipt) { returnState?.receipt?.let(onViewerReturnPlaced) }
    val glowKey = viewerReturnGlowKey(returnState)
    val favorite = rememberSelectionFavorite(hiltViewModelFactory, selected, onFavorite, selection::clear)
    val loaded by preferenceStore.state.collectAsStateWithLifecycle(PreferenceLoadState.Ready(initialPreferences))
    val preferences = (loaded as? PreferenceLoadState.Ready)?.preferences ?: initialPreferences
    val title = stringResource(R.string.browse_favorites)
    val count = presentation.count
    val supporting = count?.takeIf { it > 0 }?.let {
        pluralStringResource(R.plurals.browse_favorites_count, it,
            NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(it))
    }
    val headerScroll = rememberMjHeaderScroll()
    var blockPx by remember { mutableIntStateOf(0) }
    val blockHeight = if (blockPx > 0) with(LocalDensity.current) { blockPx.toDp() } else mjLargeHeaderHeight()
    MjRegionAwareRootLayout(layoutRegions = layoutRegions, ready = false,
        modifier = modifier.semantics { testTagsAsResourceId = true }.testTag("favorites-page"),
        header = {
            if (selected.active) MediaSelectionBar(selected, selection::clear, selection::retry, onShare, onTrash, onTransfer,
                onHide, onDetails, onLock, favorite = favorite, unfavoriteFirst = true)
            else MjTopAppBar(title, collapsed = headerScroll::collapsed, navigation = {
                MjTopAppBarIconButton(MjIconGlyph.BACK, stringResource(R.string.browse_hidden_back), onBack,
                    Modifier.testTag("favorites-back"))
            })
        }) { _, _, clearance, regionModifier ->
        val failed = favoritesRefreshFailed(count, items.loadState.refresh)
        val terminal = count == 0 || failed
        Column(regionModifier) {
            TrashTerminalLayout(presentation.generation, terminal, model::terminalPlaced, Modifier.weight(1f)) { bodyModifier ->
                val below = bodyModifier.padding(top = blockHeight)
                when {
                    count == 0 -> MjEmptyState(stringResource(R.string.browse_favorites_empty_title),
                        stringResource(R.string.browse_favorites_empty_message), below.testTag("favorites-empty"))
                    failed -> MjErrorState(stringResource(R.string.browse_favorites_unavailable), model::retry, below)
                    count == null -> MjLoadingState(stringResource(com.mudlej.mjgallery.design.R.string.design_loading_title), below, title = null)
                    else -> FavoritesGrid(presentation, items, preview, { profile ->
                        preferences.mediaGridDensity(MediaGridSurface.ALBUM_CONTENT, profile) }, glowKey,
                        if (selected.active) 4f else clearance, headerScroll, model::placed, model::updateAnchor, bodyModifier)
                }
                Box(Modifier.onSizeChanged { blockPx = it.height; headerScroll.resize(it.height.toFloat()) }
                    .graphicsLayer { translationY = -headerScroll.collapsedPx }) {
                    MjLargeHeader(title, supporting, headerScroll, travels = false)
                }
            }
        }
    }
}

internal fun favoritesRefreshFailed(count: Int?, refresh: LoadState): Boolean =
    count != 0 && refresh is LoadState.Error &&
        (count != null || (refresh.error as? FavoritesPagingFailure)?.failure != TimelineReaderFailure.NOT_READY)
