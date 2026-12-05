package com.mudlej.mjgallery.feature.browse

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.MediaAccessKind
import com.mudlej.mjgallery.library.MediaSelectionScope
import com.mudlej.mjgallery.library.permissionsForMediaAccessRequest
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore

@Composable
fun SearchRoute(
    hiltViewModelFactory: ViewModelProvider.Factory,
    initialPreferences: AppPreferences,
    preferenceStore: PreferenceStore,
    previewRenderer: PreviewRenderer,
    onBack: () -> Unit,
    onOpenAlbum: (AlbumId) -> Unit,
    onOpenFolder: (FolderId) -> Unit,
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
) {
    val model: SearchViewModel = viewModel(factory = hiltViewModelFactory)
    val presentation by model.presentation.collectAsStateWithLifecycle()
    val library by model.libraryState.collectAsStateWithLifecycle()
    val receipt by model.receipt.collectAsStateWithLifecycle()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val shown = visible && lifecycle.isAtLeast(Lifecycle.State.STARTED)
    val keyboard = LocalSoftwareKeyboardController.current
    val focusManager = LocalFocusManager.current
    LaunchedEffect(shown) {
        model.setShown(shown)
        if (!shown) {
            keyboard?.hide()
            focusManager.clearFocus()
        }
    }
    val internal = stringResource(R.string.browse_album_volume_internal)
    val external = stringResource(R.string.browse_album_volume_external)
    val locale = LocalConfiguration.current.locales[0]
    LaunchedEffect(internal, external, locale) { model.setNaming(SearchNaming(internal, external, locale)) }
    val paging = PagingCollection(presentation.generation, presentation.pages).collectAsPresentedPagingCollection()
    val selection = rememberMediaSelection(hiltViewModelFactory, visible, onSelectionChanged)
    val selected by selection.state.collectAsStateWithLifecycle()
    val scope = MediaSelectionScope.Search(presentation.activeQuery)
    LaunchedEffect(presentation.activeQuery) { selection.ensureScope(scope) }
    val preview = rememberSelectableMediaPreview(previewRenderer, selection, scope, onOpenMedia?.let { open -> { tile ->
        model.opened(tile)
        open(searchViewingRequest(presentation.activeQuery, tile))
    } })
    val coverPreview = remember(previewRenderer) {
        TimelinePreview { tile, description, failure, edge, previewModifier ->
            previewRenderer(PreviewRequest(tile.toPreviewSource(edge, cover = true), description, failure), previewModifier)
        }
    }
    LaunchedEffect(viewerReturn) {
        if (viewerReturn == null) model.cancelReturn() else model.returnFromViewer(viewerReturn)
    }
    LaunchedEffect(receipt) { receipt?.let(onViewerReturnPlaced) }
    val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { model.permissionResult() }
    val requestAccess = {
        val permissions = permissionsForMediaAccessRequest(android.os.Build.VERSION.SDK_INT,
            setOf(MediaAccessKind.IMAGE, MediaAccessKind.VIDEO))
        if (permissions.isNotEmpty()) access.launch(permissions)
    }
    val loaded by preferenceStore.state.collectAsStateWithLifecycle(PreferenceLoadState.Ready(initialPreferences))
    val preferences = (loaded as? PreferenceLoadState.Ready)?.preferences ?: initialPreferences
    val density: (com.mudlej.mjgallery.preferences.TimelineGridProfile) -> MediaGridDensity = { profile ->
        preferences.mediaGridDensity(MediaGridSurface.ALBUM_CONTENT, profile)
    }
    SearchScreen(
        presentation = presentation,
        items = paging.items,
        selection = selected,
        preview = preview,
        coverPreview = coverPreview,
        callbacks = SearchCallbacks(
            onQuery = model::search,
            onSubmit = model::submit,
            onBack = onBack,
            onRetry = model::retry,
            onPlaced = model::placed,
            onTerminalPlaced = model::terminalPlaced,
            onAnchor = model::updateAnchor,
            onToggle = model::toggle,
            onOpenAlbum = onOpenAlbum,
            onOpenFolder = onOpenFolder,
            onRequestAccess = requestAccess,
        ),
        selectionBar = {
            MediaSelectionBar(selected, selection::clear, selection::retry, onShare, onTrash, onTransfer, onHide, onDetails, onLock)
        },
        density = density,
        permissionRequired = library is LibraryState.Denied,
        layoutRegions = layoutRegions,
        modifier = modifier,
    )
}

internal fun searchViewingRequest(activeQuery: String, tile: MediaTile) = MediaViewingRequest(
    MediaCollection(MediaCollectionMembership.Search(activeQuery), TimelineDirection.NEWEST_FIRST, MediaSortField.DATE_TAKEN), tile)
