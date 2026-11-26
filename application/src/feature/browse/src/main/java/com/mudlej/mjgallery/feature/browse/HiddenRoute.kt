package com.mudlej.mjgallery.feature.browse

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mudlej.mjgallery.design.LocalMjActionBarObstruction
import com.mudlej.mjgallery.design.MessageLength
import com.mudlej.mjgallery.design.MjActionBar
import com.mudlej.mjgallery.design.MjBarAction
import com.mudlej.mjgallery.design.MjEmptyState
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjLoadingState
import com.mudlej.mjgallery.design.MjRegionAwareRootLayout
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjSnackbarHost
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.design.show
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.MediaSelectionScope
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.text.NumberFormat

@Composable
fun HiddenRoute(
    hiltViewModelFactory: ViewModelProvider.Factory,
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
    preferenceStore: PreferenceStore? = null,
) {
    val model: HiddenViewModel = viewModel(factory = hiltViewModelFactory)
    val state by model.state.collectAsStateWithLifecycle()
    val openAlbum by model.album.collectAsStateWithLifecycle()
    val albumState by model.albumState.collectAsStateWithLifecycle()
    val receipt by model.receipt.collectAsStateWithLifecycle()
    val selection = rememberMediaSelection(hiltViewModelFactory, visible, onSelectionChanged)
    val selected by selection.state.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { selection.ensureScope(MediaSelectionScope.Hidden) }
    val preview = rememberSelectableMediaPreview(previewRenderer, selection, MediaSelectionScope.Hidden,
        onOpenMedia?.let { open -> { tile ->
            open(MediaViewingRequest(MediaCollection(MediaCollectionMembership.Hidden(model.album.value)), tile))
        } })
    LaunchedEffect(receipt) { receipt?.let(onViewerReturnPlaced) }
    val snackbar = remember { SnackbarHostState() }
    val unhideFailed = stringResource(R.string.browse_unhide_failed)
    LaunchedEffect(model, unhideFailed) { model.unhideFailed.collect { snackbar.show(unhideFailed, MessageLength.MEDIUM) } }
    SlowChangeNotice(model.working, snackbar, stringResource(R.string.browse_unhiding_album))
    var confirmUnhide by rememberSaveable { mutableStateOf(false) }
    var confirmUnhideAlbum by rememberSaveable { mutableStateOf(false) }
    val ready = state as? HiddenState.Ready
    val names = resolvedAlbumDisplayNames(ready?.nameCollisions.orEmpty())
    val preferences = preferenceStore?.state?.collectAsStateWithLifecycle(null)?.value as? PreferenceLoadState.Ready
    val albumColumns: (TimelineGridProfile) -> TimelineGridColumnChoice = { profile ->
        preferences?.preferences?.mediaGridDensity(MediaGridSurface.ALBUM_CONTENT, profile)
            ?.let { TimelineGridColumnChoice.valueOf(it.name) } ?: TimelineGridColumnChoice.AUTOMATIC
    }
    val album = openAlbum
    val albumName = album?.let { names[it] ?: it.isolatedDisplayName() }
    val albumReady = albumState as? HiddenAlbumState.Ready
    val closeAlbum: () -> Unit = {
        selection.clear()
        model.closeAlbum()
    }
    BackHandler(enabled = visible && album != null && !selected.active, onBack = closeAlbum)
    Box(modifier.fillMaxSize()) {
        MjRegionAwareRootLayout(layoutRegions = layoutRegions, ready = false,
            modifier = Modifier.semantics { testTagsAsResourceId = true },
            header = {
                if (selected.active) HiddenSelectionBar(selected, selection::clear, selection::retry)
                else if (album != null) MjTopAppBar(checkNotNull(albumName), navigation = {
                    MjTopAppBarIconButton(MjIconGlyph.BACK, stringResource(R.string.browse_hidden_album_back), closeAlbum)
                })
                else MjTopAppBar(stringResource(R.string.browse_title_hidden), navigation = {
                    MjTopAppBarIconButton(MjIconGlyph.BACK, stringResource(R.string.browse_hidden_back), onBack)
                })
            }) { _, _, clearance, regionModifier ->
            val bottom = if (selected.active || album != null) 4f else clearance
            Column(regionModifier) {
                val bodyModifier = Modifier.weight(1f)
                if (album != null) when (val current = albumState) {
                    HiddenAlbumState.Loading -> MjLoadingState(stringResource(R.string.browse_hidden_album_loading), bodyModifier)
                    HiddenAlbumState.Failed ->
                        MjErrorState(stringResource(R.string.browse_hidden_unavailable), model::retryAlbum, bodyModifier)
                    is HiddenAlbumState.Ready -> if (current.items.isEmpty()) {
                        LaunchedEffect(viewerReturn) { viewerReturn?.let { model.placed(it, false) } }
                        MjEmptyState(stringResource(R.string.browse_hidden_album_moved),
                            stringResource(R.string.browse_hidden_album_moved_message), bodyModifier)
                    } else HiddenAlbumGrid(current.items, preview, albumColumns, viewerReturn, model::placed, bodyModifier)
                } else when (val current = state) {
                    HiddenState.Loading -> MjLoadingState(stringResource(R.string.browse_hidden_loading), bodyModifier)
                    HiddenState.Failed -> MjErrorState(stringResource(R.string.browse_hidden_unavailable), model::retry, bodyModifier)
                    is HiddenState.Ready -> if (current.empty) {
                        LaunchedEffect(viewerReturn) { viewerReturn?.let { model.placed(it, false) } }
                        MjEmptyState(stringResource(R.string.browse_hidden_empty_title),
                            stringResource(R.string.browse_hidden_empty_message), bodyModifier)
                    } else HiddenGrid(current, names, previewRenderer, preview, bottom, viewerReturn, model::placed,
                        onOpenAlbum = { opened -> if (!selected.active) model.openAlbum(opened) }, bodyModifier)
                }
                if (selected.active) HiddenActionBar(selected, onShare, unhide = album == null) { confirmUnhide = true }
                else if (album != null) UnhideAlbumBar(enabled = albumReady != null) { confirmUnhideAlbum = true }
            }
        }
        val barHeight = with(LocalDensity.current) { LocalMjActionBarObstruction.current.heightPx.toDp() }
        MjSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = barHeight))
    }
    LaunchedEffect(selected.active) { if (!selected.active) confirmUnhide = false }
    LaunchedEffect(album) { if (album == null) confirmUnhideAlbum = false }
    if (confirmUnhide && selected.active && album == null) {
        UnhideConfirmation(selected.items.size, onDismiss = { confirmUnhide = false }) {
            confirmUnhide = false
            model.unhide(selected.items.values.toList(), selection::clear)
        }
    }
    if (confirmUnhideAlbum && album != null && albumName != null && albumReady != null) {
        UnhideAlbumConfirmation(AlbumChangeRequest(album, albumName, albumReady.unhideCount), onDismiss = { confirmUnhideAlbum = false }) {
            confirmUnhideAlbum = false
            model.unhideAlbum(album)
        }
    }
}

@Composable
internal fun UnhideConfirmation(count: Int, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    val number = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(count)
    AlertDialog(onDismissRequest = onDismiss, modifier = Modifier.semantics { testTagsAsResourceId = true },
        title = { Text(pluralStringResource(R.plurals.browse_confirm_unhide_title, count, number)) },
        text = { Text(pluralStringResource(R.plurals.browse_confirm_unhide_message, count)) },
        confirmButton = { TextButton(onClick = onConfirm, modifier = Modifier.testTag("unhide-confirm")) {
            Text(stringResource(R.string.browse_unhide))
        } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.browse_share_cancel)) } })
}

@Composable
private fun HiddenActionBar(state: MediaSelectionState, onShare: (List<MediaTile>) -> Unit, unhide: Boolean, onUnhide: () -> Unit) {
    val enabled = state.active && state.verified
    MjActionBar(listOfNotNull(
        MjBarAction(MjIconGlyph.SHARE, stringResource(R.string.browse_share), enabled = enabled, testTag = "hidden-share") {
            onShare(state.items.values.toList())
        },
        if (unhide) MjBarAction(MjIconGlyph.UNHIDE, stringResource(R.string.browse_unhide), enabled = enabled,
            testTag = "hidden-unhide", onClick = onUnhide) else null,
    ), Modifier.testTag("media-selection-actions"))
}

@Composable
private fun UnhideAlbumBar(enabled: Boolean, onUnhide: () -> Unit) {
    MjActionBar(listOf(
        MjBarAction(MjIconGlyph.UNHIDE, stringResource(R.string.browse_unhide_album), enabled = enabled,
            testTag = "hidden-unhide-album", onClick = onUnhide),
    ), Modifier.testTag("hidden-album-actions"))
}

@Composable
private fun HiddenSelectionBar(state: MediaSelectionState, onClear: () -> Unit, onRetry: () -> Unit) {
    val count = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(state.items.size)
    val title = pluralStringResource(R.plurals.browse_selection_count, state.items.size, count)
    MjTopAppBar(title, titleContentDescription = title, compactTitle = count,
        modifier = Modifier.testTag("media-selection-bar").semantics { liveRegion = LiveRegionMode.Polite },
        navigation = { MjTopAppBarIconButton(MjIconGlyph.CLEAR, stringResource(R.string.browse_selection_clear), onClear) },
        actions = {
            if (state.failed) MjTopAppBarIconButton(MjIconGlyph.REFRESH, stringResource(R.string.browse_timeline_retry), onRetry)
        })
}

internal fun AlbumId.hiddenTag() = "hidden-album:${stableKey()}"
