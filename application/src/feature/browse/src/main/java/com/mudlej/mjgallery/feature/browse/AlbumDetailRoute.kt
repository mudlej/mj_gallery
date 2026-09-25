package com.mudlej.mjgallery.feature.browse

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.clickable
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import androidx.paging.LoadState
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.library.MediaAccessKind
import com.mudlej.mjgallery.library.permissionsForMediaAccessRequest
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import arrow.core.Either
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.launch

@Composable
fun AlbumDetailRoute(
    album: AlbumId,
    hiltViewModelFactory: ViewModelProvider.Factory,
    initialPreferences: AppPreferences,
    preferenceStore: PreferenceStore,
    previewRenderer: PreviewRenderer,
    previewPrefetchLifecycle: com.mudlej.mjgallery.media.PreviewPrefetchLifecycle,
    onBack: () -> Unit,
    onOpenMedia: ((MediaViewingRequest) -> Unit)? = null,
    viewerReturn: ViewerReturnRequest? = null,
    onViewerReturnPlaced: (ViewerReturnReceipt) -> Unit = {},
) {
    val model: AlbumDetailViewModel = viewModel(factory = hiltViewModelFactory)
    LaunchedEffect(model, album) { model.attach(album) }
    LaunchedEffect(viewerReturn) {
        if (viewerReturn == null) model.viewerReturn.cancel()
        viewerReturn?.takeIf { it.collection.membership == MediaCollectionMembership.Album(album) }
            ?.let(model::returnFromViewer)
    }
    val presentation by model.presentation.collectAsStateWithLifecycle()
    val state = presentation.state
    val returnState by model.viewerReturn.state.collectAsStateWithLifecycle()
    val returnedKey = viewerReturnGlowKey(returnState)
    LaunchedEffect(returnState?.receipt) {
        returnState?.receipt?.let(onViewerReturnPlaced)
    }
    val paging = PagingCollection(
        identity = (state as? AlbumDetailScreenState.Content)?.identity,
        pages = presentation.pages,
    ).collectAsPresentedPagingCollection()
    LaunchedEffect(paging.identity, paging.items.loadState.refresh) {
        if (paging.identity?.generationId == returnState?.generation && paging.items.loadState.refresh is LoadState.Error) {
            model.viewerReturn.fallback()
        }
    }
    TimelineTimeZoneEffect(
        LocalContext.current,
        LocalLifecycleOwner.current.lifecycle,
        model::updateTimeZone,
    )
    val accessLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { model.permissionResult() }
    val requestAccess = {
        val permissions = permissionsForMediaAccessRequest(
            android.os.Build.VERSION.SDK_INT,
            setOf(MediaAccessKind.IMAGE, MediaAccessKind.VIDEO),
        )
        if (permissions.isNotEmpty()) accessLauncher.launch(permissions)
    }
    val preview = remember(previewRenderer, onOpenMedia, album) {
        TimelinePreview { tile, description, failure, edge, modifier ->
            previewRenderer(PreviewRequest(tile.toPreviewSource(edge), description, failure),
                (if (onOpenMedia == null) modifier else modifier.clickable {
                    onOpenMedia(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Album(album)), tile))
                }))
        }
    }
    val loadedPreferences by preferenceStore.state.collectAsStateWithLifecycle(
        PreferenceLoadState.Ready(initialPreferences),
    )
    val preferences = (loadedPreferences as? PreferenceLoadState.Ready)?.preferences ?: initialPreferences
    val snackbar = remember { SnackbarHostState() }
    val gridWriteMutex = remember { Mutex() }
    val scope = rememberCoroutineScope()
    val writeFailed = stringResource(R.string.browse_preference_update_failed)
    BoxWithConstraints(Modifier.fillMaxSize()) {
            val profile = resolveTimelineGridProfile(maxWidth.value)
            AlbumDetailScreen(
                album = album,
                state = state,
                items = paging.items,
                pagingIdentity = paging.identity,
                preview = preview,
                prefetch = previewPrefetchLifecycle,
                neighborLookup = { anchor, direction, limit ->
                    model.warmupNeighbors(album, (state as? AlbumDetailScreenState.Content)?.identity?.presentationRevision ?: 0L,
                        anchor, direction.neighborSide(), limit)
                },
                onBack = onBack,
                onRequestAccess = requestAccess,
                onRetry = model::retry,
                onAnchorChanged = model::updateAnchor,
                onPlacement = { identity, key ->
                    viewerReturn?.let { model.viewerReturn.placed(it.id, identity.generationId, key) }
                },
                returning = viewerReturn != null && returnState?.generation ==
                    (state as? AlbumDetailScreenState.Content)?.identity?.generationId,
                returnedKey = returnedKey,
                gridConfiguration = preferences.collectionGridConfiguration(MediaGridSurface.ALBUM_CONTENT, maxWidth.value),
                onGridDensityChanged = { density ->
                    gridWriteMutex.withLock {
                        when (
                            preferenceStore.updateMediaGridDensity(
                                MediaGridSurface.ALBUM_CONTENT,
                                profile,
                                density,
                            )
                        ) {
                            is Either.Right -> TimelineGridPreferenceWriteResult.SAVED
                            is Either.Left -> {
                                scope.launch { snackbar.showSnackbar(writeFailed) }
                                TimelineGridPreferenceWriteResult.FAILED
                            }
                        }
                    }
                },
            )
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
    }
}
