package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TrashPosition
import com.mudlej.mjgallery.domain.media.TrashSortField
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.domain.media.savedFields
import com.mudlej.mjgallery.domain.media.trashPositionFromSaved
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.MutationAction
import com.mudlej.mjgallery.library.RefreshTrigger
import com.mudlej.mjgallery.library.TrashDay
import com.mudlej.mjgallery.library.TrashItem
import com.mudlej.mjgallery.library.TrashReader
import com.mudlej.mjgallery.library.TrashSnapshot
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    val field: TrashSortField = TrashSortField.DATE_DELETED,
)

private typealias TrashOrder = Pair<TrashSortField, TimelineDirection>

@HiltViewModel
internal class TrashViewModel internal constructor(
    private val reader: TrashReader,
    private val savedState: SavedStateHandle,
    private val preferences: PreferenceStore,
    val libraryState: StateFlow<LibraryState>,
    private val retryLibrary: () -> Unit,
    private val refreshAccess: () -> Unit,
) : ViewModel() {
    @Inject constructor(reader: TrashReader, savedState: SavedStateHandle, coordinator: LibraryCoordinator, preferences: PreferenceStore) :
        this(reader, savedState, preferences, coordinator.state, coordinator::retry,
            { coordinator.requestRefresh(RefreshTrigger.PERMISSION_RESULT) })

    private val mutablePresentation = MutableStateFlow(TrashPresentation(query = savedState[QUERY] ?: ""))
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
    private var order: TrashOrder? = null
    private var storedOrder: TrashOrder? = null
    private var requestedOrder: TrashOrder? = null
    private var pendingTarget: Pair<TrashPosition?, Int> = viewport to viewportOffset
    private val writes = Mutex()

    init {
        viewModelScope.launch {
            preferences.state.collect { loaded ->
                if (loaded is PreferenceLoadState.Loading) return@collect
                val stored = (loaded as? PreferenceLoadState.Ready)?.preferences
                val next = (stored?.trashSortField ?: TrashSortField.DATE_DELETED) to
                    (stored?.trashSortDirection ?: TimelineDirection.NEWEST_FIRST)
                if (next == storedOrder) return@collect
                storedOrder = next
                if (!writes.isLocked) requestedOrder = next
                apply(next)
            }
        }
    }

    private val query get() = presentation.value.query

    fun sort(field: TrashSortField?, direction: TimelineDirection) {
        val requested = requestedOrder ?: return
        val target = (field ?: requested.first) to direction
        if (field == requested.first || target == requested) return
        requestedOrder = target
        viewModelScope.launch {
            writes.withLock {
                if (preferences.updateTrashSort(target.first, target.second) is Either.Left) apply(target)
            }
        }
    }

    private fun apply(next: TrashOrder) {
        val previous = order
        if (previous == next) return
        order = next
        if (previous == null) {
            val (target, offset) = pendingTarget
            restart(query, target, offset)
        } else {
            abandonReturn()
            clearAnchor()
            restart(query, null, 0)
        }
    }

    fun search(query: String) {
        if (query == presentation.value.query) return
        savedState[QUERY] = query
        abandonReturn()
        clearAnchor()
        restart(query, null, 0)
    }

    private fun abandonReturn() {
        returning?.let { mutableReceipt.value = ViewerReturnReceipt(it.id, ViewerReturnOutcome.TERMINAL_FALLBACK) }
        returning = null
    }

    fun retry() {
        retryLibrary()
        restart(query, viewport, viewportOffset)
    }

    fun permissionResult() = refreshAccess()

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
        restart(query, if (same || returned == null) viewport else returned, if (same || returned == null) viewportOffset else 0)
    }

    fun cancelReturn() {
        returning = null
        mutableReceipt.value = null
    }

    suspend fun tiles(day: TrashDay? = null): List<MediaTile>? {
        val (field, direction) = order ?: return null
        return reader.tiles(presentation.value.query, field, direction, day).getOrNull()
    }

    suspend fun dayCount(day: TrashDay): Int? = reader.count(presentation.value.query, day).getOrNull()

    fun emptyTrash(onMutation: (MutationAction, List<MediaTile>) -> Unit) {
        viewModelScope.launch {
            tiles()?.takeIf { it.isNotEmpty() }?.let { onMutation(MutationAction.PERMANENT_DELETE, it) }
        }
    }

    private fun restart(query: String, target: TrashPosition?, offset: Int) {
        val (field, direction) = order ?: run {
            pendingTarget = target to offset
            mutablePresentation.value = presentation.value.copy(query = query)
            return
        }
        observation?.cancel()
        pagingJob?.cancel()
        val pageJob = SupervisorJob(viewModelScope.coroutineContext[Job])
        pagingJob = pageJob
        val pageScope = CoroutineScope(viewModelScope.coroutineContext + pageJob)
        val generation = ++sequence
        mutablePresentation.value = TrashPresentation(generation, query, direction, anchor = target, pixelOffset = offset, field = field)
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
                                when (val window = reader.window(query, field, direction, target)) {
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
                                pages = reader.paging(query, field, direction, anchor).cachedIn(pageScope),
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
        savedState[POSITION] = position.savedFields()
        savedState[OFFSET] = offset
    }

    private fun readAnchor(): TrashPosition? {
        val key = savedState.get<ByteArray>(ANCHOR)?.let { MediaKeyCodec().decode(it).getOrNull() } ?: return null
        return trashPositionFromSaved(savedState.get<ArrayList<String>>(POSITION), key) ?: TrashPosition(null, key)
    }

    private fun clearAnchor() {
        viewport = null
        viewportOffset = 0
        savedState.remove<ByteArray>(ANCHOR)
        savedState.remove<ArrayList<String>>(POSITION)
        savedState.remove<Int>(OFFSET)
    }

    private companion object {
        const val QUERY = "trash.query"
        const val ANCHOR = "trash.anchor"
        const val POSITION = "trash.position"
        const val OFFSET = "trash.offset"
        const val OPENED = "trash.opened"
    }
}
