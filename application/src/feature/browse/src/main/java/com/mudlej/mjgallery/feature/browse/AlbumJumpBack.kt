package com.mudlej.mjgallery.feature.browse

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.AlbumLastVisited
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@HiltViewModel
internal class AlbumJumpBackViewModel @Inject constructor(
    private val store: AlbumLastVisited,
    savedStateHandle: SavedStateHandle,
) : ViewModel() {
    private var open = savedStateHandle.get<Boolean>(OPENED) == null
    private var returned = false
    private var attachments = 0

    init { savedStateHandle[OPENED] = true }

    val offering get() = open

    fun attached() { if (++attachments > 1) open = false }

    fun returned(album: AlbumId, request: ViewerReturnRequest) {
        open = false
        returned = true
        if (request.collection.membership != MediaCollectionMembership.Album(album)) return
        viewModelScope.launch { store.record(album, request.position) }
    }

    suspend fun offer(album: AlbumId, shown: suspend (MediaKey) -> Boolean): TimelinePosition? {
        if (!open) return null
        open = false
        val position = store.find(album)?.takeUnless { returned } ?: return null
        return position.takeUnless { shown(it.key) || returned }
    }

    private companion object {
        const val OPENED = "album.jumpBack.opened"
    }
}

internal fun albumJumpBackRequest(album: AlbumId, query: TimelineQuery, position: TimelinePosition) = ViewerReturnRequest(
    "jump-back-${UUID.randomUUID()}", MediaCollection(MediaCollectionMembership.Album(album), query.direction, query.field), position,
)

@Composable
internal fun AlbumJumpBackPrompt(
    model: AlbumJumpBackViewModel,
    album: AlbumId,
    visibleMedia: TimelineVisibleMedia,
    snackbar: SnackbarHostState,
    viewerReturn: ViewerReturnRequest?,
    onJump: (TimelinePosition) -> Unit,
) {
    DisposableEffect(model) {
        model.attached()
        onDispose {}
    }
    LaunchedEffect(model, viewerReturn) { viewerReturn?.let { model.returned(album, it) } }
    val message = stringResource(R.string.browse_jump_back_message)
    val yes = stringResource(R.string.browse_jump_back_yes)
    val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(JUMP_BACK_TIMEOUT_MILLIS,
        containsIcons = true, containsText = true, containsControls = true) ?: JUMP_BACK_TIMEOUT_MILLIS
    val jump by rememberUpdatedState(onJump)
    LaunchedEffect(model, viewerReturn == null) {
        if (viewerReturn != null || !model.offering) return@LaunchedEffect
        visibleMedia.awaitLaidOut()
        val position = model.offer(album) { key -> key in visibleMedia.awaitLaidOut() } ?: return@LaunchedEffect
        val result = withTimeoutOrNull(timeout) {
            snackbar.showSnackbar(message, yes, withDismissAction = true, duration = SnackbarDuration.Indefinite)
        }
        if (result == SnackbarResult.ActionPerformed) jump(position)
    }
}

internal const val JUMP_BACK_TIMEOUT_MILLIS = 5_000L
