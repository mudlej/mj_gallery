package com.mudlej.mjgallery.feature.viewer

import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.MediaViewingRequest
import com.mudlej.mjgallery.domain.media.mediaPositionComparator
import com.mudlej.mjgallery.domain.media.position
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.library.HiddenMedia
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.nextHideTip
import com.mudlej.mjgallery.library.ViewerReader
import com.mudlej.mjgallery.library.MutationOperation
import com.mudlej.mjgallery.library.MutationItemStatus
import com.mudlej.mjgallery.media.VideoSessionEngineFactory
import com.mudlej.mjgallery.media.AnimatedMediaEngineFactory
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.ViewerFrame
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class ViewerMessage { HIDE_FAILED, UNHIDE_FAILED, HIDE_TIP, HIDE_TIP_WITH_OPT_OUT }

data class ViewerPage(val media: MediaTile, val available: Boolean = true)
data class ViewerState(
    val request: MediaViewingRequest? = null,
    val pages: List<ViewerPage> = emptyList(),
    val firstOrdinal: Int = 0,
    val count: Int = 1,
    val failed: Boolean = false,
    val confirmed: Boolean = false,
    val resolvingRemoval: Boolean = false,
    val exitRequested: Boolean = false,
)

@HiltViewModel
class ViewerViewModel internal constructor(
    private val saved: SavedStateHandle,
    private val reader: ViewerReader,
    private val hidden: HiddenMedia,
    videoFactory: VideoSessionEngineFactory,
    gifFactory: AnimatedMediaEngineFactory,
    images: PreviewLoader,
    private val encode: (MediaViewingRequest) -> Bundle?,
    private val preferences: PreferenceStore? = null,
) : ViewModel() {
    @Inject constructor(
        saved: SavedStateHandle,
        reader: ViewerReader,
        hidden: HiddenMedia,
        videoFactory: VideoSessionEngineFactory,
        gifFactory: AnimatedMediaEngineFactory,
        images: PreviewLoader,
        preferences: PreferenceStore,
    ) : this(saved, reader, hidden, videoFactory, gifFactory, images, { it.toViewerBundle() }, preferences)

    private val mutableState = MutableStateFlow(ViewerState())
    val state = mutableState.asStateFlow()
    private val mutableMessages = Channel<ViewerMessage>(Channel.BUFFERED)
    val messages = mutableMessages.receiveAsFlow()
    private val mutableConfirmingUnhide = MutableStateFlow(saved.get<Boolean>("viewer.confirmUnhide") ?: false)
    val confirmingUnhide = mutableConfirmingUnhide.asStateFlow()

    var closedByHide = false
        private set
    private val mutableSettings = MutableStateFlow(ViewerSettings())
    val settings = mutableSettings.asStateFlow()
    private val settingsLoaded = preferences?.let { store ->
        viewModelScope.launch {
            val loaded = withTimeoutOrNull(SETTINGS_WAIT_MS) { store.state.firstOrNull { it !is PreferenceLoadState.Loading } }
            if (loaded is PreferenceLoadState.Ready) mutableSettings.value = loaded.preferences.viewerSettings()
        }
    }
    private val playback = ViewerPlaybackSession(videoFactory, gifFactory) { mutableSettings.value }
    private val still = ViewerStillAdmission(images, viewModelScope)
    val stillState = still.state
    private var viewport: Pair<Int, Int>? = null
    val video get() = playback.video
    val gif get() = playback.animated
    private var observation: Job? = null
    private var observationEpoch = 0L
    private var closed = false
    private var unavailable = saved.get<Boolean>("viewer.unavailable") ?: false
    private var leftByChange: com.mudlej.mjgallery.domain.media.MediaKey? = null
    private var advanceAfterRemoval = saved.get<Boolean>("viewer.advanceAfterRemoval") ?: false

    fun attach(width: Int, height: Int, handoff: ViewerFrame? = null) {
        if (closed) return
        viewport = width.coerceAtLeast(1) to height.coerceAtLeast(1)
        val request = state.value.request ?: return
        mutableState.value = state.value.copy(confirmed = false)
        beginStill(request.item, handoff)
        observe(request)
    }

    fun detach(changingConfigurations: Boolean = false) {
        playback.hostStopped(changingConfigurations)
        observationEpoch++
        observation?.cancel()
        still.suspendAdmission()
        mutableState.value = state.value.copy(confirmed = false)
    }

    fun canExpose(): Boolean {
        val state = state.value
        val item = state.request?.item ?: return false
        return item.key.kind == MediaKind.VIDEO || state.failed || still.state.value.failed ||
            state.pages.any { it.media.key == item.key && !it.available } ||
            state.confirmed && still.state.value.ready && still.state.value.frame?.matches(item) == true
    }

    private fun beginStill(source: MediaTile, handoff: ViewerFrame? = null, alreadyPresented: Boolean = false) {
        val bounds = viewport ?: return
        if (source.key.kind == MediaKind.IMAGE) still.begin(source, bounds.first, bounds.second, handoff, alreadyPresented)
        else still.clear()
    }

    fun open(initial: MediaViewingRequest) {
        if (closed || state.value.request != null) return
        val restored = saved.get<Bundle>("viewer.request")?.viewerRequest()
        val request = restored ?: initial
        mutableState.value = ViewerState(request, listOf(ViewerPage(request.item, available = !unavailable)))
        observe(request)
    }

    fun select(settled: MediaTile, presented: ViewerFrame? = null) {
        if (closed) return
        val state = state.value
        if (state.request?.item?.key == settled.key) return
        if (settled.key == leftByChange) return
        val page = state.pages.firstOrNull { it.media.key == settled.key }
        val source = page?.media ?: settled
        advanceAfterRemoval = false
        saved["viewer.advanceAfterRemoval"] = false
        unavailable = false
        saved["viewer.unavailable"] = false
        val request = checkNotNull(state.request).copy(item = source)
        playback.select(null)
        beginStill(source, presented, alreadyPresented = page?.available == true)
        val pages = if (page == null) {
            val candidates = state.pages + ViewerPage(source, false)
            if (request.collection.membership is com.mudlej.mjgallery.domain.media.MediaCollectionMembership.Trash) {
                val order = com.mudlej.mjgallery.domain.media.trashPositionComparator(
                    (request.collection.membership as com.mudlej.mjgallery.domain.media.MediaCollectionMembership.Trash).order,
                    request.collection.direction)
                candidates.sortedWith(compareBy(order) {
                    it.media.trashPosition ?: com.mudlej.mjgallery.domain.media.TrashPosition(null, it.media.key)
                })
            } else if (request.collection.membership is com.mudlej.mjgallery.domain.media.MediaCollectionMembership.Hidden ||
                request.collection.membership == com.mudlej.mjgallery.domain.media.MediaCollectionMembership.Locked) {
                candidates
            } else candidates.sortedWith(compareBy(mediaPositionComparator(request.collection.field, request.collection.direction)) {
                it.media.position(request.collection.field)
            })
        } else state.pages
        mutableState.value = state.copy(request = request, pages = pages, failed = false, confirmed = false,
            resolvingRemoval = false)
        observe(request)
    }

    fun mutationCompleted(operation: MutationOperation) {
        val request = state.value.request ?: return
        if (closed || advanceAfterRemoval || state.value.exitRequested || !operation.terminal || operation.items.none {
            it.key == request.item.key && it.status == MutationItemStatus.CHANGED
        }) return
        advanceAfterRemoval = true
        saved["viewer.advanceAfterRemoval"] = true
        still.invalidateAuthority()
        playback.select(null)
        mutableState.value = state.value.copy(resolvingRemoval = true, confirmed = false, failed = false)
        observe(request)
    }

    fun replaced(original: com.mudlej.mjgallery.domain.media.MediaKey, replacement: com.mudlej.mjgallery.domain.media.MediaKey) {
        val current = state.value
        val request = current.request ?: return
        if (closed || current.exitRequested || request.item.key != original) return
        val item = request.item.copy(key = replacement)
        leftByChange = original
        advanceAfterRemoval = false
        saved["viewer.advanceAfterRemoval"] = false
        unavailable = false
        saved["viewer.unavailable"] = false
        still.invalidateAuthority()
        playback.select(null)
        val pages = current.pages.map { if (it.media.key == original) ViewerPage(item, false) else it }
        mutableState.value = current.copy(request = request.copy(item = item), pages = pages, failed = false, confirmed = false,
            resolvingRemoval = false)
        beginStill(item)
        observe(request.copy(item = item))
    }

    fun hide() = changeHidden(ViewerMessage.HIDE_FAILED) { hidden.hide(it) }

    fun requestUnhide() {
        if (closed || state.value.request?.collection?.membership?.unhidesItems() != true) return
        confirmUnhide(true)
    }

    fun cancelUnhide() = confirmUnhide(false)

    fun unhide() {
        confirmUnhide(false)
        if (state.value.request?.collection?.membership?.unhidesItems() != true) return
        changeHidden(ViewerMessage.UNHIDE_FAILED) { hidden.unhide(it) }
    }

    fun hideTipShown() {
        viewModelScope.launch { withContext(NonCancellable) { preferences?.recordHideTipShown() } }
    }

    fun disableHideTip() {
        viewModelScope.launch { withContext(NonCancellable) { preferences?.disableHideTip() } }
    }

    private fun confirmUnhide(asking: Boolean) {
        mutableConfirmingUnhide.value = asking
        saved["viewer.confirmUnhide"] = asking
    }

    private fun changeHidden(failure: ViewerMessage, change: suspend (List<com.mudlej.mjgallery.domain.media.MediaKey>) -> Int) {
        val current = state.value
        val request = current.request ?: return
        if (closed || current.exitRequested) return
        val index = current.pages.indexOfFirst { it.media.key == request.item.key }
        val next = current.pages.getOrNull(index + 1)?.media ?: current.pages.getOrNull(index - 1)?.media
        viewModelScope.launch {
            val changed = try { withContext(NonCancellable) { change(listOf(request.item.key)) } } catch (_: android.database.sqlite.SQLiteException) {
                mutableMessages.trySend(failure)
                0
            }
            if (changed == 0 || closed) return@launch
            val hiding = failure == ViewerMessage.HIDE_FAILED
            val onItem = state.value.request?.item?.key == request.item.key
            if (onItem && next == null) {
                closedByHide = hiding
                playback.select(null)
                mutableState.value = state.value.copy(exitRequested = true)
                return@launch
            }
            if (onItem && next != null) {
                leftByChange = request.item.key
                select(next)
            }
            if (hiding) preferences?.nextHideTip()?.let {
                mutableMessages.trySend(if (it.offersOptOut) ViewerMessage.HIDE_TIP_WITH_OPT_OUT else ViewerMessage.HIDE_TIP)
            }
        }
    }

    fun retry() {
        val request = state.value.request ?: return
        unavailable = false
        saved["viewer.unavailable"] = false
        beginStill(request.item)
        observe(request)
    }

    private fun observe(request: MediaViewingRequest) {
        if (closed) return
        observation?.cancel()
        val epoch = ++observationEpoch
        saved["viewer.request"] = encode(request)
        observation = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val windows = if (request.collection.membership is com.mudlej.mjgallery.domain.media.MediaCollectionMembership.Trash) {
                reader.observeTrash(request.collection, request.item.trashPosition
                    ?: com.mudlej.mjgallery.domain.media.TrashPosition(null, request.item.key))
            } else reader.observe(request.collection, request.item.position(request.collection.field))
            windows.collect { result ->
                settingsLoaded?.join()
                val selected = state.value.request?.item
                if (closed || epoch != observationEpoch || selected?.key != request.item.key ||
                    selected.generationModified != request.item.generationModified || selected.size != request.item.size) return@collect
                when (result) {
                    is Either.Left -> {
                        still.invalidateAuthority()
                        playback.select(null)
                        mutableState.value = state.value.copy(failed = true,
                            pages = listOf(ViewerPage(request.item, false)), confirmed = false, resolvingRemoval = false)
                    }
                    is Either.Right -> {
                        val window = result.value
                        if (advanceAfterRemoval) {
                            val next = window.after.firstOrNull() ?: window.before.lastOrNull()
                            if (next == null) {
                                playback.select(null)
                                mutableState.value = state.value.copy(exitRequested = true, resolvingRemoval = false)
                            } else {
                                mutableState.value = state.value.copy(
                                    pages = (window.before + window.after).map { ViewerPage(it) },
                                    firstOrdinal = window.ordinal - window.before.size, count = window.count,
                                )
                                select(next)
                            }
                            return@collect
                        }
                        if (leftByChange != null && (window.before + window.after).any { it.key == leftByChange }) leftByChange = null
                        if (window.current == null) unavailable = true
                        saved["viewer.unavailable"] = unavailable
                        val current = if (unavailable) request.item else checkNotNull(window.current)
                        val updated = request.copy(item = current)
                        val pages = window.before.map { ViewerPage(it) } +
                            ViewerPage(current, !unavailable) + window.after.map { ViewerPage(it) }
                        playback.select(current.takeUnless { unavailable })
                        mutableState.value = ViewerState(updated, pages,
                            window.ordinal - window.before.size, window.count + if (window.current == null) 1 else 0,
                            confirmed = true)
                        saved["viewer.request"] = encode(updated)
                        if (current.key.kind == MediaKind.IMAGE) still.confirm(current, !unavailable)
                        if (current.generationModified != request.item.generationModified || current.size != request.item.size ||
                            current.trashPosition != request.item.trashPosition) {
                            observe(updated)
                        }
                    }
                }
            }
        }
        observation?.start()
    }

    fun setForeground(active: Boolean, swiping: Boolean = false) {
        if (closed && active) return
        playback.setForeground(active, swiping)
    }

    fun pausePlayback() {
        playback.pause()
    }

    fun toggleMute() = playback.toggleMute()

    fun trimMemory() = playback.trimMemory()

    fun close() {
        closed = true
        observationEpoch++
        observation?.cancel()
        playback.pause()
    }

    override fun onCleared() {
        close()
        playback.close()
        still.clear()
    }
}

private const val SETTINGS_WAIT_MS = 1_000L

internal fun MediaCollectionMembership.unhidesItems(): Boolean = this is MediaCollectionMembership.Hidden && album == null
