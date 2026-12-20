package com.mudlej.mjgallery.feature.browse

import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PushPin
import com.mudlej.mjgallery.domain.media.ShareLock
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.automirrored.rounded.DriveFileMove
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.Icons
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.platform.LocalConfiguration
import java.text.NumberFormat
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.mudlej.mjgallery.design.MjIconGlyph
import com.mudlej.mjgallery.design.MjOverflowItem
import com.mudlej.mjgallery.design.MjOverflowMenu
import com.mudlej.mjgallery.design.MjTopAppBar
import com.mudlej.mjgallery.design.MjTopAppBarIconButton
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.library.MediaSelectionScope
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest
import com.mudlej.mjgallery.library.TransferKind
import com.mudlej.mjgallery.design.MjSelectionBadge
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.animateFloatAsState

typealias MediaTransferAction = (TransferKind, List<MediaTile>, () -> Unit) -> Unit
typealias MediaHideAction = (List<MediaTile>, () -> Unit) -> Unit

@Composable
internal fun rememberMediaSelection(
    factory: ViewModelProvider.Factory,
    visible: Boolean,
    onSelectionChanged: (Boolean) -> Unit,
): MediaSelectionViewModel {
    val model: MediaSelectionViewModel = viewModel(factory = factory)
    val state by model.state.collectAsStateWithLifecycle()
    val notify by rememberUpdatedState(onSelectionChanged)
    LaunchedEffect(visible) { if (!visible) model.clear() }
    SideEffect { notify(visible && state.active) }
    DisposableEffect(model) { onDispose { notify(false) } }
    BackHandler(enabled = visible && state.active, onBack = model::clear)
    return model
}

@Composable
internal fun MediaSelectionBar(state: MediaSelectionState, onClear: () -> Unit, onRetry: () -> Unit, onShare: (List<MediaTile>) -> Unit, onTrash: (List<MediaTile>) -> Unit = {}, onTransfer: MediaTransferAction? = null, onHide: MediaHideAction? = null, onDetails: ((MediaTile) -> Unit)? = null, onLock: MediaLockAction? = null, pin: SelectionPin? = null, favorite: SelectionFavorite? = null, unfavoriteFirst: Boolean = false) {
    val count = NumberFormat.getIntegerInstance(LocalConfiguration.current.locales[0]).format(state.items.size)
    val title = pluralStringResource(R.plurals.browse_selection_count, state.items.size, count)
    MjTopAppBar(
        title = title,
        titleContentDescription = title,
        compactTitle = count,
        modifier = Modifier.testTag("media-selection-bar").semantics { liveRegion = LiveRegionMode.Polite },
        navigation = { MjTopAppBarIconButton(MjIconGlyph.CLEAR, stringResource(R.string.browse_selection_clear), onClear) },
        actions = {
            val unfavorite = favorite?.takeIf { unfavoriteFirst }
            if (unfavorite != null) MjTopAppBarIconButton(MjIconGlyph.FAVORITE, stringResource(R.string.browse_favorite_remove),
                unfavorite.remove, Modifier.testTag("selection-unfavorite"), enabled = state.active && state.verified, selected = true)
            else MjTopAppBarIconButton(MjIconGlyph.TRASH, stringResource(R.string.browse_trash),
                { onTrash(state.items.values.toList()) }, enabled = state.active && state.verified)
            if (state.failed) MjTopAppBarIconButton(MjIconGlyph.REFRESH, stringResource(R.string.browse_timeline_retry), onRetry)
            MjTopAppBarIconButton(MjIconGlyph.SHARE, stringResource(R.string.browse_share),
                { onShare(state.items.values.toList()) }, enabled = state.active && state.verified)
            val enabled = state.active && state.verified
            val overflow = buildList {
                if (unfavorite != null) add(MjOverflowItem(stringResource(R.string.browse_trash), enabled, Icons.Rounded.DeleteOutline) {
                    onTrash(state.items.values.toList())
                })
                else when (favorite?.lookup?.adds()) {
                    true -> add(MjOverflowItem(stringResource(R.string.browse_favorite_add), enabled, Icons.Rounded.FavoriteBorder) {
                        favorite.toggle()
                    })
                    false -> add(MjOverflowItem(stringResource(R.string.browse_favorite_remove), enabled, Icons.Rounded.Favorite) {
                        favorite.toggle()
                    })
                    null -> Unit
                }
                if (pin != null) {
                    when (pin.lookup) {
                        SelectionPinLookup.AllPinned ->
                            add(MjOverflowItem(stringResource(pin.place.unpinLabel()), enabled, Icons.Outlined.PushPin) { pin.toggle() })
                        SelectionPinLookup.Mixed ->
                            add(MjOverflowItem(stringResource(pin.place.pinLabel()), enabled, Icons.Rounded.PushPin) { pin.toggle() })
                        else -> Unit
                    }
                }
                if (onTransfer != null) {
                    val move = MjOverflowItem(stringResource(R.string.browse_transfer_move), enabled, Icons.AutoMirrored.Rounded.DriveFileMove) {
                        onTransfer(TransferKind.MOVE, state.items.values.toList(), onClear)
                    }
                    add(MjOverflowItem(stringResource(R.string.browse_transfer_copy), enabled, Icons.Rounded.ContentCopy, alongside = listOf(move)) {
                        onTransfer(TransferKind.COPY, state.items.values.toList(), onClear)
                    })
                }
                if (onHide != null) add(MjOverflowItem(stringResource(R.string.browse_hide), enabled, Icons.Rounded.VisibilityOff) {
                    onHide(state.items.values.toList(), onClear)
                })
                if (onLock != null) add(MjOverflowItem(stringResource(R.string.browse_lock), enabled, Icons.Rounded.Lock) {
                    onLock(ShareLock.Items(state.items.keys.toList()))
                })
                if (onDetails != null) {
                    val target = state.detailsTarget()
                    add(MjOverflowItem(stringResource(R.string.browse_details), target != null, Icons.Rounded.Info) { target?.let(onDetails) })
                }
            }
            if (overflow.isNotEmpty()) MjOverflowMenu(overflow, inTopAppBar = true)
        },
    )
}

private fun SelectionPinPlace.pinLabel(): Int = when (this) {
    SelectionPinPlace.TIMELINE -> R.string.browse_pin_timeline
    SelectionPinPlace.ALBUM -> R.string.browse_pin_in_album
    SelectionPinPlace.FOLDER -> R.string.browse_pin_in_folder
}

private fun SelectionPinPlace.unpinLabel(): Int = when (this) {
    SelectionPinPlace.TIMELINE -> R.string.browse_unpin_timeline
    SelectionPinPlace.ALBUM -> R.string.browse_unpin_from_album
    SelectionPinPlace.FOLDER -> R.string.browse_unpin_from_folder
}

internal fun MediaSelectionState.detailsTarget(): MediaTile? = items.values.singleOrNull()?.takeIf { verified }

@Composable
internal fun rememberSelectableMediaPreview(
    renderer: PreviewRenderer,
    model: MediaSelectionViewModel,
    scope: MediaSelectionScope,
    onOpen: ((MediaTile) -> Unit)?,
): TimelinePreview {
    val state by model.state.collectAsStateWithLifecycle()
    val selection by rememberUpdatedState(state)
    val open by rememberUpdatedState(onOpen)
    return remember(renderer, model, scope) {
        object : TimelinePreview {
            override val ownsSemantics = true
            @Composable
            override fun invoke(
                tile: MediaTile,
                contentDescription: String,
                failureDescription: String,
                settledTileEdgePx: Int,
                modifier: Modifier,
            ) {
                var failed by remember(tile.key) { mutableStateOf(false) }
                var retryToken by remember(tile.key) { mutableLongStateOf(0L) }
                val retryLabel = stringResource(com.mudlej.mjgallery.media.R.string.media_retry_preview)
                val retryAction = if (failed) CustomAccessibilityAction(retryLabel) {
                    retryToken++
                    true
                } else null
                val selected = tile.key in selection.items
                val active = selection.active
                val selectLabel = stringResource(R.string.browse_select_item)
                val toggleLabel = stringResource(if (selected) R.string.browse_deselect_item else R.string.browse_select_item)
                Box(modifier.combinedClickable(
                    role = if (active) Role.Checkbox else Role.Button,
                    onClickLabel = if (active) toggleLabel else stringResource(R.string.browse_open_item),
                    onLongClickLabel = selectLabel,
                    onLongClick = { if (!selected) model.toggle(tile, scope) },
                    onClick = { if (model.state.value.active) model.toggle(tile, scope) else open?.invoke(tile) },
                ).semantics {
                    this.contentDescription = contentDescription
                    if (retryAction != null) customActions = listOf(retryAction)
                    if (active) {
                        this.selected = selected
                        toggleableState = if (selected) ToggleableState.On else ToggleableState.Off
                    }
                }.testTag("selectable-media:${tile.key.volumeName}:${tile.key.kind}:${tile.key.mediaStoreId}")) {
                    val inset = if (active) animateFloatAsState(if (selected) 1f else 0f,
                        MaterialTheme.motionScheme.fastSpatialSpec(), label = "selected").value else 0f
                    if (active) Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primaryContainer))
                    renderer(PreviewRequest(tile.toPreviewSource(settledTileEdgePx), contentDescription, failureDescription,
                        retryToken = retryToken, onFailureChange = { failed = it }),
                        Modifier.fillMaxSize().then(if (!active) Modifier else Modifier.graphicsLayer {
                            val scale = 1f - SELECTED_INSET * inset
                            scaleX = scale
                            scaleY = scale
                            shape = SelectedShape
                            clip = inset > 0f
                        }).clearAndSetSemantics {})
                    if (active) MjSelectionBadge(selected, Modifier.align(Alignment.TopEnd).padding(6.dp))
                }
            }
        }
    }
}

private const val SELECTED_INSET = 0.16f
private val SelectedShape = RoundedCornerShape(14.dp)
