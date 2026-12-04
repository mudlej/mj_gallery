package com.mudlej.mjgallery.feature.browse

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.MjSnackbarHost
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import androidx.paging.LoadState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.library.FolderQuery
import com.mudlej.mjgallery.library.MediaAccessKind
import com.mudlej.mjgallery.library.permissionsForMediaAccessRequest
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.MediaSortSurface
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import arrow.core.Either
import java.time.ZoneId
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Composable
fun FoldersRoute(
    folder: FolderId?,
    hiltViewModelFactory: ViewModelProvider.Factory,
    initialPreferences: AppPreferences,
    preferenceStore: PreferenceStore,
    previewRenderer: PreviewRenderer,
    previewPrefetchLifecycle: com.mudlej.mjgallery.media.PreviewPrefetchLifecycle,
    onOpenFolder: (FolderId) -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onResolveFolder: (FolderId?, (Boolean) -> Unit) -> Unit,
    layoutRegions: List<MjRootLayoutRegion> = emptyList(),
    onOpenMedia: ((MediaViewingRequest) -> Unit)? = null,
    viewerReturn: ViewerReturnRequest? = null,
    onViewerReturnPlaced: (ViewerReturnReceipt) -> Unit = {},
    visible: Boolean = true,
    onSelectionChanged: (Boolean) -> Unit = {},
    onShare: (List<com.mudlej.mjgallery.domain.media.MediaTile>) -> Unit = {},
    onTrash: (List<com.mudlej.mjgallery.domain.media.MediaTile>) -> Unit = {},
    onTransfer: MediaTransferAction? = null,
    onDetails: ((com.mudlej.mjgallery.domain.media.MediaTile) -> Unit)? = null,
    onHide: MediaHideAction? = null,
    additionalActions: @Composable () -> Unit = {},
    retainEmpty: Boolean = false,
    onOpenSearch: (() -> Unit)? = null,
    onLock: MediaLockAction? = null,
) {
    val model: FoldersViewModel = viewModel(factory = hiltViewModelFactory)
    val covers: CollectionCoverViewModel = viewModel(factory = hiltViewModelFactory)
    val coverPreview = rememberCollectionCoverPreview(covers, previewRenderer)
    LaunchedEffect(viewerReturn) {
        if (viewerReturn == null) model.viewerReturn.cancel()
        viewerReturn?.takeIf {
            val membership = it.collection.membership as? MediaCollectionMembership.Folder
            membership != null && if (folder == null) membership.folder.isRoot else membership.folder == folder
        }
            ?.let(model::returnFromViewer)
    }
    var zone by remember { mutableStateOf(ZoneId.systemDefault().id) }
    TimelineTimeZoneEffect(LocalContext.current, LocalLifecycleOwner.current.lifecycle, onTimeZoneChanged = { zone = it })
    val snackbar = remember { SnackbarHostState() }
    val sort = rememberMediaSortControl(MediaSortSurface.ALBUM_CONTENT, initialPreferences, preferenceStore, snackbar)
    val query = FolderQuery(folder, LocalConfiguration.current.locales[0].toLanguageTag(), zone, retainEmpty, sort.direction, sort.field)
    LifecycleStartEffect(query, model) {
        model.attach(query)
        onStopOrDispose { model.detach() }
    }
    val presentation by model.presentation.collectAsStateWithLifecycle()
    val returnState by model.viewerReturn.state.collectAsStateWithLifecycle()
    val returnedKey = viewerReturnGlowKey(returnState)
    LaunchedEffect(returnState?.receipt) {
        returnState?.receipt?.let(onViewerReturnPlaced)
    }
    val paging = PagingCollection((presentation.state as? FoldersState.Content)?.identity, presentation.pages)
        .collectAsPresentedPagingCollection()
    LaunchedEffect(paging.identity, paging.items.loadState.refresh) {
        if (paging.identity?.sequence == returnState?.generation && paging.items.loadState.refresh is LoadState.Error) {
            model.viewerReturn.fallback()
        }
    }
    val redirect = presentation.state as? FoldersState.Redirect
    LaunchedEffect(redirect) {
        if (redirect != null) onResolveFolder(redirect.folder) { success -> if (!success) model.resolutionFailed() }
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { model.permissionResult() }
    val requestAccess = {
        val permissions = permissionsForMediaAccessRequest(android.os.Build.VERSION.SDK_INT,
            setOf(MediaAccessKind.IMAGE, MediaAccessKind.VIDEO))
        if (permissions.isNotEmpty()) permission.launch(permissions)
    }
    val selection = rememberMediaSelection(hiltViewModelFactory, visible, onSelectionChanged)
    val selectionState by selection.state.collectAsStateWithLifecycle()
    val preview = rememberSelectableMediaPreview(previewRenderer, selection,
        com.mudlej.mjgallery.library.MediaSelectionScope.Folder(folder), onOpenMedia?.let { open ->
            { tile -> open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Folder(
                FolderId(tile.key.volumeName, folder?.relativePath.orEmpty())), sort.direction, sort.field), tile)) }
        })
    val loadedPreferences by preferenceStore.state.collectAsStateWithLifecycle(
        PreferenceLoadState.Ready(initialPreferences),
    )
    val preferences = (loadedPreferences as? PreferenceLoadState.Ready)?.preferences ?: initialPreferences
    val writeMutex = remember { Mutex() }
    val scope = rememberCoroutineScope()
    val writeFailed = stringResource(R.string.browse_preference_update_failed)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val profile = resolveTimelineGridProfile(maxWidth.value)
        FoldersScreen(
            folder = folder,
            state = presentation.state,
            items = paging.items,
            pagingIdentity = paging.identity,
            preview = preview,
            additionalActions = additionalActions,
            selectionBar = if (selectionState.active) { { MediaSelectionBar(selectionState, selection::clear, selection::retry, onShare, onTrash, onTransfer, onHide, onDetails, onLock) } } else null,
            coverPreview = coverPreview,
            prefetch = previewPrefetchLifecycle,
            onOpenFolder = onOpenFolder,
            onBack = onBack,
            onOpenSettings = onOpenSettings,
            onRequestAccess = requestAccess,
            onRetry = model::retry,
            onAnchorChanged = model::updateAnchor,
            layoutRegions = layoutRegions,
            mediaGridConfiguration = preferences.collectionGridConfiguration(MediaGridSurface.FOLDER_MEDIA, maxWidth.value),
            onMediaGridDensityChanged = { density ->
                writeMutex.withLock {
                    when (preferenceStore.updateMediaGridDensity(MediaGridSurface.FOLDER_MEDIA, profile, density)) {
                        is Either.Right -> TimelineGridPreferenceWriteResult.SAVED
                        is Either.Left -> {
                            scope.launch { snackbar.show(writeFailed, MessageLength.MEDIUM) }
                            TimelineGridPreferenceWriteResult.FAILED
                        }
                    }
                }
            },
            onPlacement = { identity, key ->
                viewerReturn?.let { model.viewerReturn.placed(it.id, identity.sequence, key) }
            },
            returning = viewerReturn != null && returnState?.generation ==
                (presentation.state as? FoldersState.Content)?.identity?.sequence,
            returnedKey = returnedKey,
            sort = sort,
            onOpenSearch = onOpenSearch,
            onLock = if (folder != null && onLock != null) { { onLock(folder.lock()) } } else null,
        )
        MjSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}
