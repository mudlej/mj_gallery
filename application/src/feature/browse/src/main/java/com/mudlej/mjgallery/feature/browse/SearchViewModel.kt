package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.ViewerReturnOutcome
import com.mudlej.mjgallery.domain.media.ViewerReturnReceipt
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.RefreshTrigger
import com.mudlej.mjgallery.library.SearchCollections
import com.mudlej.mjgallery.library.SearchMediaSnapshot
import com.mudlej.mjgallery.library.SearchReader
import com.mudlej.mjgallery.library.TimelineReaderFailure
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class SearchPresentation(
    val generation: Long = 0,
    val query: String = "",
    val activeQuery: String = "",
    val snapshot: SearchMediaSnapshot? = null,
    val collections: SearchCollectionMatches? = null,
    val failed: Boolean = false,
    val pages: Flow<PagingData<MediaTile>> = flowOf(PagingData.empty()),
    val anchor: TimelinePosition? = null,
    val pixelOffset: Int = 0,
    val positioned: Boolean = false,
    val albumsExpanded: Boolean = false,
    val foldersExpanded: Boolean = false,
) {
    val started: Boolean get() = activeQuery.isNotEmpty()
    val settled: Boolean get() = started && snapshot != null && collections != null
    val noMatch: Boolean get() = settled && snapshot!!.count == 0 && collections!!.isEmpty
    val waiting: Boolean get() = started && !noMatch && (snapshot?.count ?: 0) == 0 && collections?.isEmpty != false
    val resultCount: Int get() = (snapshot?.count ?: 0) + (collections?.let { it.albums.size + it.folders.size } ?: 0)
}

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
internal class SearchViewModel internal constructor(
    private val reader: SearchReader,
    private val savedState: SavedStateHandle,
    val libraryState: StateFlow<LibraryState>,
    private val retryLibrary: () -> Unit,
    private val refreshAccess: () -> Unit,
    private val debounce: suspend () -> Unit = { delay(SEARCH_DEBOUNCE_MILLIS) },
    private val rankContext: CoroutineContext = Dispatchers.Default,
) : ViewModel() {
    @Inject constructor(reader: SearchReader, savedState: SavedStateHandle, coordinator: LibraryCoordinator) :
        this(reader, savedState, coordinator.state, coordinator::retry,
            { coordinator.requestRefresh(RefreshTrigger.PERMISSION_RESULT) })

    private val restoredQuery = savedState.get<String>(QUERY).orEmpty().take(SEARCH_QUERY_LIMIT)
    private val mutablePresentation = MutableStateFlow(SearchPresentation(query = restoredQuery))
    val presentation = mutablePresentation.asStateFlow()
    private val mutableReceipt = MutableStateFlow<ViewerReturnReceipt?>(null)
    val receipt = mutableReceipt.asStateFlow()
    private val shown = MutableStateFlow(true)
    private val naming = MutableStateFlow<SearchNaming?>(null)
    private val catalog = MutableStateFlow<Either<TimelineReaderFailure, SearchCollections>?>(null)
    private val active = MutableStateFlow(restoredQuery.trim())
    private val catalogRetries = MutableStateFlow(0)
    private var ranked: Pair<String, SearchCollectionMatches?>? = null
    private var collectionsFailed = false
    private var mediaFailed = false
    private var observation: Job? = null
    private var pagingJob: Job? = null
    private var pendingQuery: Job? = null
    private var sequence = 0L
    private var returning: ViewerReturnRequest? = null
    private var returnedExact = false
    private var viewport = readAnchor()
    private var viewportOffset = savedState.get<Int>(OFFSET) ?: 0
    private var lastOpened = savedState.get<ByteArray>(OPENED)?.let { MediaKeyCodec().decode(it).getOrNull() }
    private var albumsExpanded = savedState.get<Boolean>(ALBUMS_EXPANDED) ?: false
    private var foldersExpanded = savedState.get<Boolean>(FOLDERS_EXPANDED) ?: false

    init {
        viewModelScope.launch {
            combine(shown, catalogRetries) { visible, _ -> visible }
                .flatMapLatest { visible -> if (visible) reader.collections() else emptyFlow() }
                .collect { catalog.value = it }
        }
        viewModelScope.launch {
            combine(active, catalog, naming) { query, read, names -> Triple(query, read, names) }
                .mapLatest { (query, read, names) -> query to rank(query, read, names) }
                .collect { (query, result) -> publishCollections(query, result) }
        }
        restart(viewport, viewportOffset)
    }

    private val activeQuery get() = active.value

    fun search(text: String) {
        val query = text.take(SEARCH_QUERY_LIMIT)
        if (query == presentation.value.query) return
        savedState[QUERY] = query
        mutablePresentation.value = presentation.value.copy(query = query)
        pendingQuery?.cancel()
        val next = query.trim()
        if (next == activeQuery) return
        if (next.isEmpty()) activate(next)
        else pendingQuery = viewModelScope.launch { debounce(); activate(next) }
    }

    fun submit() {
        pendingQuery?.cancel()
        activate(presentation.value.query.trim())
    }

    fun setNaming(value: SearchNaming) { naming.value = value }

    fun setShown(value: Boolean) { shown.value = value }

    fun retry() {
        retryLibrary()
        catalogRetries.value++
        restart(viewport, viewportOffset)
    }

    fun permissionResult() = refreshAccess()

    fun opened(item: MediaTile) {
        lastOpened = item.key
        savedState[OPENED] = MediaKeyCodec().encode(item.key)
    }

    fun returnFromViewer(request: ViewerReturnRequest) {
        if (returning?.id == request.id || receipt.value?.requestId == request.id) return
        if ((request.collection.membership as? MediaCollectionMembership.Search)?.query?.trim() != activeQuery) {
            returning = null
            mutableReceipt.value = ViewerReturnReceipt(request.id, ViewerReturnOutcome.TERMINAL_FALLBACK)
            return
        }
        returning = request
        mutableReceipt.value = null
        val returned = request.position
        val same = returned.key == lastOpened && viewport != null
        restart(if (same) viewport else returned, if (same) viewportOffset else 0)
    }

    fun cancelReturn() {
        returning = null
        mutableReceipt.value = null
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
        returning?.let { mutableReceipt.value = ViewerReturnReceipt(it.id, ViewerReturnOutcome.TERMINAL_FALLBACK) }
    }

    fun toggle(section: SearchSection) {
        if (section == SearchSection.ALBUMS) albumsExpanded = !albumsExpanded
        if (section == SearchSection.FOLDERS) foldersExpanded = !foldersExpanded
        saveExpansion()
    }

    fun updateAnchor(position: TimelinePosition?, offset: Int) {
        if (!presentation.value.positioned || receipt.value == null && returning != null) return
        if (position == null) {
            clearAnchor()
            return
        }
        viewport = position
        viewportOffset = offset
        savedState[ANCHOR] = MediaKeyCodec().encode(position.key)
        savedState[POSITION] = longArrayOf(position.timelineInstant, position.dateAdded)
        savedState[OFFSET] = offset
    }

    private fun activate(next: String) {
        if (next == activeQuery) return
        abandonReturn()
        clearAnchor()
        albumsExpanded = false
        foldersExpanded = false
        saveExpansion()
        active.value = next
        restart(null, 0)
    }

    private fun abandonReturn() {
        returning?.let { mutableReceipt.value = ViewerReturnReceipt(it.id, ViewerReturnOutcome.TERMINAL_FALLBACK) }
        returning = null
    }

    private fun restart(target: TimelinePosition?, offset: Int) {
        observation?.cancel()
        pagingJob?.cancel()
        val query = activeQuery
        val generation = ++sequence
        mediaFailed = false
        val collections = ranked?.takeIf { it.first == query }?.second
        mutablePresentation.value = SearchPresentation(generation, presentation.value.query, query,
            collections = if (query.isEmpty()) SearchCollectionMatches() else collections, failed = collectionsFailed && query.isNotEmpty(),
            anchor = target, pixelOffset = offset, albumsExpanded = albumsExpanded, foldersExpanded = foldersExpanded)
        if (query.isEmpty()) return
        val pageJob = SupervisorJob(viewModelScope.coroutineContext[Job])
        pagingJob = pageJob
        val pageScope = CoroutineScope(viewModelScope.coroutineContext + pageJob)
        observation = viewModelScope.launch {
            var opened = false
            shown.flatMapLatest { visible -> if (visible) reader.observe(query) else emptyFlow() }.collect { result ->
                if (sequence != generation) return@collect
                when (result) {
                    is Either.Left -> if (result.value !in PENDING) {
                        mediaFailed = true
                        mutablePresentation.value = presentation.value.copy(failed = true)
                    }
                    is Either.Right -> {
                        val snapshot = result.value
                        mediaFailed = false
                        if (opened) {
                            mutablePresentation.value = presentation.value.copy(snapshot = snapshot, failed = collectionsFailed)
                            return@collect
                        }
                        val anchor = if (target == null || snapshot.count == 0) null else {
                            when (val window = reader.window(query, target)) {
                                is Either.Left -> {
                                    if (window.value !in PENDING) {
                                        mediaFailed = true
                                        mutablePresentation.value = presentation.value.copy(failed = true)
                                    }
                                    return@collect
                                }
                                is Either.Right -> (window.value.current ?: window.value.after.firstOrNull()
                                    ?: window.value.before.lastOrNull())?.searchPosition()
                            }
                        }
                        returnedExact = returning?.let { reader.exact(query, it.position.key).getOrNull() != null } ?: true
                        if (sequence != generation) return@collect
                        mutablePresentation.value = presentation.value.copy(snapshot = snapshot, failed = collectionsFailed,
                            pages = reader.paging(query, anchor).cachedIn(pageScope),
                            anchor = anchor, pixelOffset = if (anchor?.key == target?.key) offset else 0)
                        opened = true
                    }
                }
            }
        }
    }

    private suspend fun rank(query: String, read: Either<TimelineReaderFailure, SearchCollections>?, names: SearchNaming?):
        Either<TimelineReaderFailure, SearchCollectionMatches>? = when {
        query.isEmpty() -> Either.Right(SearchCollectionMatches())
        read == null || names == null -> null
        read is Either.Left -> read
        else -> withContext(rankContext) {
            Either.Right(rankSearchCollections(query, (read as Either.Right).value, names))
        }
    }

    private fun publishCollections(query: String, result: Either<TimelineReaderFailure, SearchCollectionMatches>?) {
        val matches = (result as? Either.Right)?.value
        val failed = (result as? Either.Left)?.value?.let { it !in PENDING } == true
        ranked = query to matches
        collectionsFailed = failed
        if (query != activeQuery) return
        mutablePresentation.value = presentation.value.copy(collections = matches, failed = failed || mediaFailed)
    }

    private fun readAnchor(): TimelinePosition? {
        val key = savedState.get<ByteArray>(ANCHOR)?.let { MediaKeyCodec().decode(it).getOrNull() } ?: return null
        val fields = savedState.get<LongArray>(POSITION)?.takeIf { it.size == 2 && it[0] >= 0 && it[1] >= 0 } ?: return null
        return TimelinePosition(fields[0], fields[1], key)
    }

    private fun saveExpansion() {
        savedState[ALBUMS_EXPANDED] = albumsExpanded
        savedState[FOLDERS_EXPANDED] = foldersExpanded
        mutablePresentation.value = presentation.value.copy(albumsExpanded = albumsExpanded, foldersExpanded = foldersExpanded)
    }

    private fun clearAnchor() {
        viewport = null
        viewportOffset = 0
        savedState.remove<ByteArray>(ANCHOR)
        savedState.remove<LongArray>(POSITION)
        savedState.remove<Int>(OFFSET)
    }

    private companion object {
        const val QUERY = "search.query"
        const val ANCHOR = "search.anchor"
        const val POSITION = "search.position"
        const val OFFSET = "search.offset"
        const val OPENED = "search.opened"
        const val ALBUMS_EXPANDED = "search.albumsExpanded"
        const val FOLDERS_EXPANDED = "search.foldersExpanded"
        val PENDING = setOf(TimelineReaderFailure.NOT_READY, TimelineReaderFailure.STALE_GENERATION)
    }
}

internal fun MediaTile.searchPosition() = TimelinePosition(timelineInstant, dateAdded, key)

internal const val SEARCH_QUERY_LIMIT = 100
internal const val SEARCH_DEBOUNCE_MILLIS = 150L
