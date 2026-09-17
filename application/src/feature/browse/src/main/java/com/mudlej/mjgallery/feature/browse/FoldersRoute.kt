package com.mudlej.mjgallery.feature.browse

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.foundation.clickable
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionSurface
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import androidx.paging.LoadState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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
import java.time.ZoneId

@Composable
fun FoldersRoute(
    folder: FolderId?,
    hiltViewModelFactory: ViewModelProvider.Factory,
    previewRenderer: PreviewRenderer,
    onOpenFolder: (FolderId) -> Unit,
    onBack: () -> Unit,
    onOpenSettings: () -> Unit,
    onResolveFolder: (FolderId?, (Boolean) -> Unit) -> Unit,
    layoutRegions: List<MjRootLayoutRegion> = emptyList(),
    onOpenMedia: ((MediaViewingRequest) -> Unit)? = null,
    viewerReturn: ViewerReturnRequest? = null,
    onViewerReturnPlaced: (ViewerReturnReceipt) -> Unit = {},
) {
    val model: FoldersViewModel = viewModel(factory = hiltViewModelFactory)
    LaunchedEffect(viewerReturn) {
        if (viewerReturn == null) model.viewerReturn.cancel()
        viewerReturn?.takeIf { it.collection.surface == MediaCollectionSurface.FOLDER &&
            (if (folder == null) it.collection.directory?.relativePath == "" else
                it.collection.directory == AlbumId(folder.volumeName, folder.relativePath)) }
            ?.let(model::returnFromViewer)
    }
    var zone by remember { mutableStateOf(ZoneId.systemDefault().id) }
    TimelineTimeZoneEffect(LocalContext.current, LocalLifecycleOwner.current.lifecycle, onTimeZoneChanged = { zone = it })
    val query = FolderQuery(folder, LocalConfiguration.current.locales[0].toLanguageTag(), zone)
    LifecycleStartEffect(query, model) {
        model.attach(query)
        onStopOrDispose { model.detach() }
    }
    val presentation by model.presentation.collectAsStateWithLifecycle()
    val returnState by model.viewerReturn.state.collectAsStateWithLifecycle()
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
    val preview = remember(previewRenderer, onOpenMedia, folder) {
        TimelinePreview { tile, description, failure, edge, modifier ->
            previewRenderer(PreviewRequest(tile.toPreviewSource(edge), description, failure),
                (if (onOpenMedia == null) modifier else modifier.clickable {
                    onOpenMedia(MediaViewingRequest(MediaCollection(MediaCollectionSurface.FOLDER,
                        AlbumId(tile.key.volumeName, folder?.relativePath ?: "")), tile))
                }))
        }
    }
    FoldersScreen(folder, presentation.state, paging.items, paging.identity, preview, onOpenFolder, onBack,
        onOpenSettings, requestAccess, model::retry, model::updateAnchor, layoutRegions,
        onPlacement = { identity, key ->
            viewerReturn?.let { model.viewerReturn.placed(it.id, identity.sequence, key) }
        })
}
