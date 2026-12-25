package com.mudlej.mjgallery.feature.browse

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.MediaAccessKind
import com.mudlej.mjgallery.library.MediaSelectionScope
import com.mudlej.mjgallery.library.MutationAction
import com.mudlej.mjgallery.library.TrashItem
import com.mudlej.mjgallery.library.permissionsForMediaAccessRequest
import com.mudlej.mjgallery.media.PreviewRenderer
import kotlinx.coroutines.launch

@Composable
fun TrashRoute(
    hiltViewModelFactory: ViewModelProvider.Factory,
    previewRenderer: PreviewRenderer,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    layoutRegions: List<MjRootLayoutRegion> = emptyList(),
    onOpenMedia: ((MediaViewingRequest) -> Unit)? = null,
    viewerReturn: ViewerReturnRequest? = null,
    onViewerReturnPlaced: (ViewerReturnReceipt) -> Unit = {},
    visible: Boolean = true,
    onSelectionChanged: (Boolean) -> Unit = {},
    onMutation: (MutationAction, List<MediaTile>) -> Unit = { _, _ -> },
    onSearchActiveChanged: (Boolean) -> Unit = {},
) {
    val model: TrashViewModel = viewModel(factory = hiltViewModelFactory)
    val presentation by model.presentation.collectAsStateWithLifecycle()
    val library by model.libraryState.collectAsStateWithLifecycle()
    val receipt by model.receipt.collectAsStateWithLifecycle()
    val latest = PagingCollection(presentation.generation, presentation.pages).collectAsPresentedPagingCollection()
    val shown = rememberShownTrash(presentation, latest.items)
    val selection = rememberMediaSelection(hiltViewModelFactory, visible, onSelectionChanged)
    val selected by selection.state.collectAsStateWithLifecycle()
    LaunchedEffect(presentation.query) { selection.ensureScope(MediaSelectionScope.Trash(presentation.query)) }
    BackHandler(enabled = visible && !selected.active && presentation.query.isNotEmpty()) { model.search("") }
    val preview = rememberSelectableMediaPreview(previewRenderer, selection, MediaSelectionScope.Trash(presentation.query),
        onOpenMedia?.let { open -> { tile ->
            model.opened(tile)
            open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Trash(shown.presentation.query, shown.presentation.field),
                shown.presentation.direction), tile))
        } })
    val scope = rememberCoroutineScope()
    val selectionScope = MediaSelectionScope.Trash(presentation.query)
    val selectAll = { scope.launch { model.tiles()?.let { selection.select(it, selectionScope) } }; Unit }
    val toggles = TrashDayToggles(selected, model::dayCount) { day, select ->
        scope.launch {
            val tiles = model.tiles(day) ?: return@launch
            if (select) selection.select(tiles, selectionScope) else selection.deselect(tiles.map { it.key }, selectionScope)
        }
    }
    LaunchedEffect(viewerReturn) {
        if (viewerReturn == null) model.cancelReturn()
        else model.returnFromViewer(viewerReturn)
    }
    LaunchedEffect(receipt) {
        receipt?.let(onViewerReturnPlaced)
    }
    val access = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { model.permissionResult() }
    val requestAccess = {
        val permissions = permissionsForMediaAccessRequest(android.os.Build.VERSION.SDK_INT,
            setOf(MediaAccessKind.IMAGE, MediaAccessKind.VIDEO))
        if (permissions.isNotEmpty()) access.launch(permissions)
    }
    TrashScreen(shown.presentation, shown.items, selected, preview, model::search, model::sort,
        model::retry, model::placed, model::terminalPlaced, model::updateAnchor, selection::clear, selection::retry,
        onMutation, onOpenSettings, requestAccess, library is LibraryState.Denied, layoutRegions, modifier,
        onSearchActiveChanged, visible, onSelectAll = selectAll, onEmptyTrash = { model.emptyTrash(onMutation) },
        toggles = toggles, order = presentation.field to presentation.direction)
}

internal class ShownTrash(val presentation: TrashPresentation, val items: LazyPagingItems<TrashItem>)

@Composable
internal fun rememberShownTrash(presentation: TrashPresentation, items: LazyPagingItems<TrashItem>): ShownTrash {
    val latest = ShownTrash(presentation, items)
    val previous = remember { arrayOf(latest) }
    val sorting = remember { booleanArrayOf(false) }
    val kept = previous[0].takeIf {
        it.presentation.query == presentation.query && it.presentation.snapshot?.initialized == true && !it.presentation.failed &&
            (sorting[0] || it.presentation.field != presentation.field || it.presentation.direction != presentation.direction)
    }
    val loading = !presentation.failed && (presentation.snapshot == null ||
        presentation.snapshot.initialized && presentation.snapshot.count > 0 &&
        items.itemCount == 0 && items.loadState.refresh !is LoadState.Error)
    val shown = if (kept != null && loading) kept else latest
    SideEffect {
        previous[0] = shown
        sorting[0] = shown !== latest
    }
    return shown
}
