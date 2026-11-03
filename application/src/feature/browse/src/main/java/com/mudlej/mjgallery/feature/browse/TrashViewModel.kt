package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TrashPosition
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.TrashItem
import com.mudlej.mjgallery.library.TrashReader
import com.mudlej.mjgallery.library.TrashSnapshot
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

internal data class TrashPresentation(
    val generation: Long = 0,
    val query: String = "",
    val direction: TimelineDirection = TimelineDirection.NEWEST_FIRST,
    val snapshot: TrashSnapshot? = null,
    val failed: Boolean = false,
    val pages: Flow<PagingData<TrashItem>> = flowOf(PagingData.empty()),
    val anchor: TrashPosition? = null,
    val pixelOffset: Int = 0,
    val positioned: Boolean = false,
)

@HiltViewModel
internal class TrashViewModel @Inject constructor(
    private val reader: TrashReader,
    private val savedState: SavedStateHandle,
    private val coordinator: com.mudlej.mjgallery.library.LibraryCoordinator,
) : ViewModel() {
    val libraryState = coordinator.state
    private val mutablePresentation = MutableStateFlow(TrashPresentation())
    val presentation = mutablePresentation.asStateFlow()
    private val mutableReceipt = MutableStateFlow<ViewerReturnReceipt?>(null)
    val receipt = mutableReceipt.asStateFlow()
    private var observation: Job? = null
    private var pagingJob: Job? = null
    private var sequence = 0L
    private var returning: ViewerReturnRequest? = null
    private var returnedExact = false
    private var viewport = readAnchor()
    private var viewportOffset = savedState.get<Int>(OFFSET) ?: 0
    private var lastOpened = savedState.get<ByteArray>(OPENED)?.let { MediaKeyCodec().decode(it).getOrNull() }

    init {
        restart(savedState[QUERY] ?: "", savedState.get<String>(DIRECTION)?.let { value ->
            TimelineDirection.entries.firstOrNull { it.name == value }
        } ?: TimelineDirection.NEWEST_FIRST, viewport, viewportOffset)
    }

    fun search(query: String) {
        if (query == presentation.value.query) return
        savedState[QUERY] = query
        abandonReturn()
        clearAnchor()
        restart(query, presentation.value.direction, null, 0)
    }

    fun reverse() {
        val direction = if (presentation.value.direction == TimelineDirection.NEWEST_FIRST)
            TimelineDirection.OLDEST_FIRST else TimelineDirection.NEWEST_FIRST
        savedState[DIRECTION] = direction.name
        abandonReturn()
        clearAnchor()
        restart(presentation.value.query, direction, null, 0)
    }

    private fun abandonReturn() {
        returning?.let { mutableReceipt.value = ViewerReturnReceipt(it.id, ViewerReturnOutcome.TERMINAL_FALLBACK) }
        returning = null
    }

    fun retry() {
        coordinator.retry()
        restart(presentation.value.query, presentation.value.direction, viewport, viewportOffset)
    }

    fun permissionResult() = coordinator.requestRefresh(com.mudlej.mjgallery.library.RefreshTrigger.PERMISSION_RESULT)

    fun opened(item: MediaTile) {
        lastOpened = item.key
        savedState[OPENED] = MediaKeyCodec().encode(item.key)
    }

    fun returnFromViewer(request: ViewerReturnRequest) {
        if (returning?.id == request.id || receipt.value?.requestId == request.id) return
        returning = request
        mutableReceipt.value = null
        val returned = request.trashPosition
        val same = returned?.key == lastOpened && viewport != null
        restart(presentation.value.query, presentation.value.direction,
            if (same || returned == null) viewport else returned, if (same || returned == null) viewportOffset else 0)
    }

    fun cancelReturn() {
        returning = null
        mutableReceipt.value = null
    }

    private fun restart(query: String, direction: TimelineDirection, target: TrashPosition?, offset: Int) {
        observation?.cancel()
        pagingJob?.cancel()
        val pageJob = SupervisorJob(viewModelScope.coroutineContext[Job])
        pagingJob = pageJob
        val pageScope = CoroutineScope(viewModelScope.coroutineContext + pageJob)
        val generation = ++sequence
        mutablePresentation.value = TrashPresentation(generation, query, direction, anchor = target, pixelOffset = offset)
        observation = viewModelScope.launch {
            var opened = false
            reader.observe(query).collect { result ->
                if (sequence != generation) return@collect
                when (result) {
                    is Either.Left -> {
                        mutablePresentation.value = presentation.value.copy(failed = true)
                    }
                    is Either.Right -> {
                        val snapshot = result.value
                        if (!snapshot.initialized) {
                            mutablePresentation.value = presentation.value.copy(snapshot = snapshot, failed = false)
                            return@collect
                        }
                        if (!opened) {
                            val anchor = if (target == null || snapshot.count == 0) null else {
                                when (val window = reader.window(query, direction, target)) {
                                    is Either.Left -> {
                                        mutablePresentation.value = presentation.value.copy(failed = true)
                                        return@collect
                                    }
                                    is Either.Right -> (window.value.current ?: window.value.after.firstOrNull()
                                        ?: window.value.before.lastOrNull())?.trashPosition
                                }
                            }
                            returnedExact = returning?.let { it.trashPosition != null && reader.exact(it.position.key).getOrNull() != null } ?: true
                            mutablePresentation.value = presentation.value.copy(snapshot = snapshot, failed = false,
                                pages = reader.paging(query, direction, anchor).cachedIn(pageScope),
                                anchor = anchor, pixelOffset = if (anchor?.key == target?.key) offset else 0)
                            opened = true
                        } else mutablePresentation.value = presentation.value.copy(snapshot = snapshot, failed = false)
                    }
                }
            }
        }
    }

    fun placed(generation: Long) {
        if (generation != presentation.value.generation) return
        mutablePresentation.value = presentation.value.copy(positioned = true)
        returning?.let {
            mutableReceipt.value = ViewerReturnReceipt(it.id,
                if (returnedExact) ViewerReturnOutcome.PLACED else ViewerReturnOutcome.TERMINAL_FALLBACK)
        }
    }

    fun terminalPlaced(generation: Long) {
        if (generation != presentation.value.generation) return
        mutablePresentation.value = presentation.value.copy(positioned = true)
        returning?.let {
            mutableReceipt.value = ViewerReturnReceipt(it.id, ViewerReturnOutcome.TERMINAL_FALLBACK)
        }
    }

    fun updateAnchor(position: TrashPosition, offset: Int) {
        if (!presentation.value.positioned || receipt.value == null && returning != null) return
        viewport = position
        viewportOffset = offset
        savedState[ANCHOR] = MediaKeyCodec().encode(position.key)
        savedState[DATE] = position.trashedAtMillis
        savedState[OFFSET] = offset
    }

    private fun readAnchor(): TrashPosition? {
        val key = savedState.get<ByteArray>(ANCHOR)?.let { MediaKeyCodec().decode(it).getOrNull() } ?: return null
        return TrashPosition(savedState[DATE], key)
    }

    private fun clearAnchor() {
        viewport = null
        viewportOffset = 0
        savedState.remove<ByteArray>(ANCHOR)
        savedState.remove<Long>(DATE)
        savedState.remove<Int>(OFFSET)
    }

    private companion object {
        const val QUERY = "trash.query"
        const val DIRECTION = "trash.direction"
        const val ANCHOR = "trash.anchor"
        const val DATE = "trash.date"
        const val OFFSET = "trash.offset"
        const val OPENED = "trash.opened"
    }
}
