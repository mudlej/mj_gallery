package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.map
import arrow.core.Either
import com.mudlej.mjgallery.library.FolderGeneration
import com.mudlej.mjgallery.library.FolderQuery
import com.mudlej.mjgallery.library.FolderReader
import com.mudlej.mjgallery.library.FolderReaderFailure
import com.mudlej.mjgallery.library.FolderTarget
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.Pins
import com.mudlej.mjgallery.library.RefreshTrigger
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.domain.media.FolderId
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
internal class FoldersViewModel private constructor(
    private val libraryStates: StateFlow<LibraryState>,
    private val reader: FolderReader,
    private val savedState: SavedStateHandle,
    private val retryLibrary: () -> Unit,
    private val permissionChanged: () -> Unit,
    private val pinChanges: Flow<Unit>,
    private val scopedPinChanges: ((FolderId?) -> Flow<Unit>)?,
) : ViewModel() {
    @Inject constructor(coordinator: LibraryCoordinator, reader: FolderReader, savedState: SavedStateHandle, pins: Pins) :
        this(coordinator.state, reader, savedState, coordinator::retry, { coordinator.requestRefresh(RefreshTrigger.PERMISSION_RESULT) },
            emptyFlow(), { parent ->
                val folders = pins.observeFolderPinIdentities(parent).identityChanges()
                if (parent == null) merge(folders, pins.observeShortcutIdentities().identityChanges()) else folders
            })

    internal constructor(library: StateFlow<LibraryState>, reader: FolderReader, savedState: SavedStateHandle,
        pinChanges: Flow<Unit> = emptyFlow()) : this(library, reader, savedState, {}, {}, pinChanges, null)

    private data class Attachment(val query: FolderQuery, val active: Boolean)
    private val attachment = MutableStateFlow<Attachment?>(null)
    private val retries = MutableStateFlow(0L)
    private val pinOrder = MutableStateFlow(0L)
    private var openedPinOrder = 0L
    private val mutablePresentation = MutableStateFlow(EMPTY_FOLDERS)
    val presentation = mutablePresentation.asStateFlow()
    private var sequence = 0L
    private var anchor = savedState.folderViewport()
    private var pageLifetime: Job? = null
    val viewerReturn = ViewerReturnPlacement()
    private var returnTarget: FolderViewport? = null

    init {
        viewModelScope.launch { pinChanges.collect { pinOrder.value++ } }
        viewModelScope.launch {
            attachment.map { it?.query?.folder to (it != null) }.distinctUntilChanged().flatMapLatest { (parent, attached) ->
                if (attached) scopedPinChanges?.invoke(parent) ?: emptyFlow() else emptyFlow()
            }.collect { pinOrder.value++ }
        }
        viewModelScope.launch {
            combine(libraryStates, attachment, retries, pinOrder) { library, attached, retry, pins -> Triple(library, attached, retry to pins) }
                .onEach { (library, _, _) ->
                    val current = presentation.value.state as? FoldersState.Content
                    if (library is LibraryState.Ready && current != null && current.identity.revision == library.presentationRevision &&
                        current.visibility == library.visibility && current.scope == library.scope
                    ) mutablePresentation.value = presentation.value.copy(state = current.copy(refreshing = library.refreshing,
                        refreshFailed = library.refreshFailed))
                }.distinctUntilChanged { old, new ->
                    old.second == new.second && old.third == new.third && old.first.sameExceptRefreshActivity(new.first) &&
                        presentation.value.state != FoldersState.Loading
                }.collectLatest { (library, _, _) -> open(library, attachment.value) }
        }
    }

    fun attach(query: FolderQuery) {
        val shown = attachment.value?.query?.let { it.field to it.direction }
        if (shown != null && shown != (query.field to query.direction) && anchor?.target is FolderTarget.Media) {
            anchor = null
            savedState.clearFolderViewport()
        }
        attachment.value = Attachment(query, true)
    }
    fun detach() { attachment.value = attachment.value?.copy(active = false) }
    fun permissionResult() = permissionChanged()
    fun retry() { retries.value++; retryLibrary() }
    fun resolutionFailed() { mutablePresentation.value = EMPTY_FOLDERS.copy(state = FoldersState.Unavailable) }

    fun returnFromViewer(request: ViewerReturnRequest) {
        if (!viewerReturn.begin(request)) return
        returnTarget = FolderViewport(FolderTarget.Media(request.position, 0), 0)
        val content = presentation.value.state as? FoldersState.Content
        if (content != null) mutablePresentation.value = presentation.value.copy(state = content.copy(outdated = true))
        retries.value++
    }

    private suspend fun open(library: LibraryState, attached: Attachment?) {
        if (!library.sameExceptRefreshActivity(libraryStates.value)) return
        if (library !is LibraryState.Ready) {
            retire()
            mutablePresentation.value = EMPTY_FOLDERS.copy(state = when (library) {
                LibraryState.Bootstrapping -> FoldersState.Loading
                is LibraryState.Denied -> FoldersState.PermissionRequired(library.scope)
                else -> FoldersState.Unavailable
            })
            if (library != LibraryState.Bootstrapping) viewerReturn.fallback()
            return
        }
        val current = presentation.value.state as? FoldersState.Content
        val sameQuery = current?.identity?.query == attached?.query
        val retaining = current != null && current.visibility != null && current.visibility == library.visibility &&
            current.scope == library.scope && attached != null &&
            current.identity.query.copy(direction = attached.query.direction, field = attached.query.field) == attached.query
        val order = pinOrder.value
        val unchanged = retaining && sameQuery && viewerReturn.pending == null && current.identity.revision == library.presentationRevision &&
            !current.outdated && !current.refreshFailed
        if (unchanged && openedPinOrder == order) return
        if (unchanged && anchor?.target?.fallbackOrdinal == 0) anchor = null
        retire()
        mutablePresentation.value = if (retaining) presentation.value.copy(state = current.copy(outdated = true,
            refreshing = if (unchanged || !sameQuery) current.refreshing else attached.active)) else EMPTY_FOLDERS
        if (attached?.active != true) return
        viewerReturn.resolving()
        var requested: FolderViewport?
        var result: Either<FolderReaderFailure, FolderGeneration>
        do {
            requested = if (viewerReturn.pending != null) returnTarget else anchor
            result = reader.open(attached.query, requested?.target)
            currentCoroutineContext().ensureActive()
        } while (retaining && result.isRight() && requested?.target?.stableKey !=
            (if (viewerReturn.pending != null) returnTarget else anchor)?.target?.stableKey)
        val latest = libraryStates.value as? LibraryState.Ready ?: return
        if (attachment.value != attached || !library.sameExceptRefreshActivity(latest)) return
        val opened = result.getOrNull()
        if (result.leftOrNull() == FolderReaderFailure.STALE_GENERATION ||
            opened != null && opened.presentationRevision != library.presentationRevision) {
            if (viewerReturn.pending != null) {
                mutablePresentation.value = EMPTY_FOLDERS.copy(state = FoldersState.Unavailable)
                viewerReturn.fallback()
            }
            return
        }
        if (opened == null) {
            val kept = presentation.value.state as? FoldersState.Content
            mutablePresentation.value = if (viewerReturn.pending != null) EMPTY_FOLDERS.copy(state = FoldersState.Unavailable)
            else if (retaining && sameQuery && kept != null && result.leftOrNull() in setOf(
                    FolderReaderFailure.DATABASE_BUSY, FolderReaderFailure.DATABASE_IO, FolderReaderFailure.DATABASE_FULL,
                )) presentation.value.copy(state = kept.copy(refreshFailed = true, refreshing = false, outdated = true))
            else EMPTY_FOLDERS.copy(state = if (result.leftOrNull() == FolderReaderFailure.NOT_READY && !library.refreshFailed)
                FoldersState.Loading else FoldersState.Unavailable)
            viewerReturn.fallback()
            return
        }
        if (opened.query != attached.query) {
            mutablePresentation.value = EMPTY_FOLDERS.copy(state = if (library.refreshFailed) FoldersState.Unavailable
                else FoldersState.Redirect(opened.query.folder, ++sequence))
            viewerReturn.fallback()
            return
        }
        if (opened.itemCount == 0) {
            mutablePresentation.value = EMPTY_FOLDERS.copy(state = if (library.refreshFailed) FoldersState.Unavailable
                else FoldersState.Empty(library.scope))
            viewerReturn.fallback()
            return
        }
        openedPinOrder = order
        val identity = FolderIdentity(++sequence, attached.query, opened.presentationRevision)
        val resolved = requireNotNull(opened.resolvedTarget)
        val returning = viewerReturn.pending != null
        val resolvedAnchor = FolderViewport(resolved.target(), if (returning) 0 else anchor?.pixelOffset ?: 0,
            if (returning) false else anchor?.dayHeader
                ?: ((resolved.entry as? com.mudlej.mjgallery.library.FolderEntry.Media)?.item?.startsEpochDay == true))
        val lifetime = SupervisorJob(viewModelScope.coroutineContext[Job])
        pageLifetime = lifetime
        val pages = opened.pages.map { page -> page.map { FolderPagingItem(identity, it) } }
            .cachedIn(CoroutineScope(viewModelScope.coroutineContext + lifetime))
        mutablePresentation.value = FoldersPresentation(FoldersState.Content(identity, library.scope, library.visibility,
            opened.itemCount, resolvedAnchor, opened.initialItems.map { FolderPagingItem(identity, it) },
            latest.refreshing, refreshFailed = latest.refreshFailed,
            previousViewport = anchor?.takeIf { returning && current?.identity?.revision == library.presentationRevision &&
                current.identity.query == attached.query }), pages)
        viewerReturn.resolved(identity.sequence, (resolvedAnchor.target as? FolderTarget.Media)?.position?.key)
    }

    fun updateAnchor(identity: FolderIdentity, updated: FolderViewport) {
        if (viewerReturn.pending != null) return
        val current = presentation.value.state as? FoldersState.Content ?: return
        if (current.identity != identity || identity.query != attachment.value?.query ||
            updated.target.fallbackOrdinal !in 0 until current.itemCount) return
        anchor = updated
        savedState.writeFolderViewport(updated)
        mutablePresentation.value = presentation.value.copy(state = current.copy(anchor = updated))
    }

    private fun retire() { pageLifetime?.cancel(); pageLifetime = null }
}

internal fun <E, T> Flow<Either<E, T>>.identityChanges(): Flow<Unit> =
    distinctUntilChanged().drop(1).mapNotNull { it.getOrNull() }.map { }

private val EMPTY_FOLDERS = FoldersPresentation(FoldersState.Opening, flowOf(PagingData.empty()))
