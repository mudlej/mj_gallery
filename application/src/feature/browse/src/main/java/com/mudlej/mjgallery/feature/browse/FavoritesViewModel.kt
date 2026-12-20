package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.Favorites
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

internal data class FavoritesPresentation(
    val generation: Long = 0,
    val count: Int? = null,
    val pages: Flow<PagingData<MediaTile>> = flowOf(PagingData.empty()),
    val anchor: TimelinePosition? = null,
    val pixelOffset: Int = 0,
    val positioned: Boolean = false,
    val returnKey: MediaKey? = null,
)

@HiltViewModel
internal class FavoritesViewModel @Inject constructor(
    private val favorites: Favorites,
    private val savedState: SavedStateHandle,
) : ViewModel() {
    private val mutablePresentation = MutableStateFlow(FavoritesPresentation())
    val presentation = mutablePresentation.asStateFlow()
    private val mutableReturn = MutableStateFlow<ViewerReturnPlacementState?>(null)
    val returnState = mutableReturn.asStateFlow()
    private var returning: ViewerReturnRequest? = null
    private var pagingJob: Job? = null
    private var countJob: Job? = null
    private var sequence = 0L
    private var viewport = readAnchor()
    private var viewportOffset = savedState.get<Int>(OFFSET) ?: 0
    private var lastOpened = savedState.get<ByteArray>(OPENED)?.let { MediaKeyCodec().decode(it).getOrNull() }

    init {
        observeCount()
        restart(viewport, viewportOffset)
    }

    fun retry() {
        observeCount()
        restart(viewport, viewportOffset)
    }

    fun opened(item: MediaTile) {
        lastOpened = item.key
        savedState[OPENED] = MediaKeyCodec().encode(item.key)
    }

    fun returnFromViewer(request: ViewerReturnRequest) {
        if (returning?.id == request.id || returnState.value?.request?.id == request.id) return
        if (request.collection.membership != MediaCollectionMembership.Favorites) {
            returning = null
            mutableReturn.value = ViewerReturnPlacementState(request,
                receipt = ViewerReturnReceipt(request.id, ViewerReturnOutcome.TERMINAL_FALLBACK))
            return
        }
        returning = request
        val same = request.position.key == lastOpened && viewport != null
        restart(if (same) viewport else request.position, if (same) viewportOffset else 0)
    }

    fun cancelReturn() {
        returning = null
        mutableReturn.value = null
        if (presentation.value.returnKey != null) mutablePresentation.value = presentation.value.copy(returnKey = null)
    }

    fun placed(generation: Long, returnedShown: Boolean) {
        if (generation != presentation.value.generation) return
        mutablePresentation.value = presentation.value.copy(positioned = true)
        finishReturn(generation, if (returnedShown) ViewerReturnOutcome.PLACED else ViewerReturnOutcome.TERMINAL_FALLBACK)
    }

    fun terminalPlaced(generation: Long) {
        if (generation != presentation.value.generation) return
        val shown = presentation.value
        if (shown.positioned) mutablePresentation.value = shown.copy(anchor = viewport, pixelOffset = viewportOffset, positioned = false)
        finishReturn(generation, ViewerReturnOutcome.TERMINAL_FALLBACK)
    }

    fun updateAnchor(position: TimelinePosition?, offset: Int) {
        if (!presentation.value.positioned || returning != null) return
        viewport = position
        viewportOffset = offset
        if (position == null) {
            savedState.remove<ByteArray>(ANCHOR)
            savedState.remove<LongArray>(POSITION)
            savedState.remove<Int>(OFFSET)
            return
        }
        savedState[ANCHOR] = MediaKeyCodec().encode(position.key)
        savedState[POSITION] = longArrayOf(position.timelineInstant, position.dateAdded)
        savedState[OFFSET] = offset
    }

    private fun finishReturn(generation: Long, outcome: ViewerReturnOutcome) {
        val request = returning ?: return
        returning = null
        mutableReturn.value = ViewerReturnPlacementState(request, generation, request.position.key,
            ViewerReturnReceipt(request.id, outcome))
        mutablePresentation.value = presentation.value.copy(returnKey = null)
    }

    private fun observeCount() {
        countJob?.cancel()
        countJob = viewModelScope.launch {
            favorites.observeCount().collect { mutablePresentation.value = presentation.value.copy(count = it) }
        }
    }

    private fun restart(target: TimelinePosition?, offset: Int) {
        pagingJob?.cancel()
        val job = SupervisorJob(viewModelScope.coroutineContext[Job])
        pagingJob = job
        val scope = CoroutineScope(viewModelScope.coroutineContext + job)
        mutablePresentation.value = presentation.value.copy(generation = ++sequence,
            pages = favorites.paging(target).cachedIn(scope), anchor = target, pixelOffset = offset, positioned = false,
            returnKey = returning?.position?.key)
    }

    private fun readAnchor(): TimelinePosition? {
        val key = savedState.get<ByteArray>(ANCHOR)?.let { MediaKeyCodec().decode(it).getOrNull() } ?: return null
        val fields = savedState.get<LongArray>(POSITION)?.takeIf { it.size == 2 && it[0] >= 0 && it[1] >= 0 } ?: return null
        return TimelinePosition(fields[0], fields[1], key)
    }

    private companion object {
        const val ANCHOR = "favorites.anchor"
        const val POSITION = "favorites.position"
        const val OFFSET = "favorites.offset"
        const val OPENED = "favorites.opened"
    }
}
