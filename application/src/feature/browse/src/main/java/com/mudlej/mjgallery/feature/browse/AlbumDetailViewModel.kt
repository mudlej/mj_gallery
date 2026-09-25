package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.map
import androidx.paging.cachedIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.library.AlbumContentTarget
import com.mudlej.mjgallery.library.AlbumReader
import com.mudlej.mjgallery.library.AlbumReaderFailure
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.RefreshTrigger
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@HiltViewModel
internal class AlbumDetailViewModel private constructor(
    private val libraryStates: StateFlow<LibraryState>,
    private val reader: AlbumReader,
    private val warmupReader: com.mudlej.mjgallery.library.AlbumWarmupReader?,
    private val savedStateHandle: SavedStateHandle,
    private val retryLibrary: () -> Unit,
    private val requestRefresh: (RefreshTrigger) -> Unit,
) : ViewModel() {
    @Inject
    constructor(
        coordinator: LibraryCoordinator,
        reader: AlbumReader,
        warmupReader: com.mudlej.mjgallery.library.AlbumWarmupReader,
        savedStateHandle: SavedStateHandle,
    ) : this(
        coordinator.state,
        reader,
        warmupReader,
        savedStateHandle,
        coordinator::retry,
        coordinator::requestRefresh,
    )

    internal constructor(
        libraryStates: StateFlow<LibraryState>,
        reader: AlbumReader,
        savedStateHandle: SavedStateHandle,
    ) : this(libraryStates, reader, null, savedStateHandle, {}, {})

    suspend fun warmupNeighbors(album: AlbumId, revision: Long, anchor: TimelinePosition,
        side: com.mudlej.mjgallery.library.PreviewNeighborSide, limit: Int): List<com.mudlej.mjgallery.domain.media.MediaTile> =
        warmupReader?.neighbors(album, revision, anchor, side, limit)?.getOrNull().orEmpty()

    private val album = MutableStateFlow<AlbumId?>(null)
    private val timeZoneId = MutableStateFlow(ZoneId.systemDefault().id)
    private val retries = MutableStateFlow(0L)
    private val mutablePresentation = MutableStateFlow(EMPTY_DETAIL_PRESENTATION)
    val presentation = mutablePresentation.asStateFlow()
    val state = presentation.map { it.state }
    private var generationSequence = 0L
    private var openSequence = 0L
    private var pageLifetime: Job? = null
    private var anchor = savedStateHandle.readAlbumMediaAnchor()
    val viewerReturn = ViewerReturnPlacement()

    init {
        viewModelScope.launch {
            combine(libraryStates, album, timeZoneId, retries) { library, currentAlbum, zone, retry ->
                AlbumDetailOpenInput(library, currentAlbum, zone, retry)
            }.onEach { input ->
                val (library, currentAlbum, zone) = input
                val current = presentation.value.state as? AlbumDetailScreenState.Content
                if (library is LibraryState.Ready && current != null &&
                    current.identity.presentationRevision == library.presentationRevision &&
                    current.scope == library.scope && current.album == currentAlbum &&
                    current.identity.timeZoneId == zone && current.visibility == library.visibility
                ) {
                    mutablePresentation.value = presentation.value.copy(
                        state = current.copy(
                            refreshFailed = library.refreshFailed,
                            refreshing = library.refreshing,
                        ),
                    )
                }
            }.distinctUntilChanged { old, new ->
                old.album == new.album && old.timeZoneId == new.timeZoneId && old.retry == new.retry &&
                    old.library.sameExceptRefreshActivity(new.library)
            }.collectLatest { (library, currentAlbum, zone) ->
                if (currentAlbum != null) open(library, currentAlbum, zone)
            }
        }
    }

    fun attach(album: AlbumId) {
        if (this.album.value != album) {
            anchor = anchor?.takeIf { it.identity.album == album }
            this.album.value = album
        }
    }

    fun returnFromViewer(request: ViewerReturnRequest) {
        if (!viewerReturn.begin(request)) return
        val currentAlbum = album.value ?: return
        viewModelScope.launch { open(libraryStates.value, currentAlbum, timeZoneId.value, force = true) }
    }

    fun updateTimeZone(zone: String) {
        ZoneId.of(zone)
        timeZoneId.value = zone
    }

    private suspend fun open(library: LibraryState, album: AlbumId, zone: String, force: Boolean = false) {
        val request = ++openSequence
        if (library !is LibraryState.Ready) {
            pageLifetime?.cancel()
            mutablePresentation.value = EMPTY_DETAIL_PRESENTATION.copy(
                state = library.toAlbumDetailState(album),
            )
            if (library != LibraryState.Bootstrapping) viewerReturn.fallback()
            return
        }
        val current = presentation.value.state as? AlbumDetailScreenState.Content
        if (
            !force && viewerReturn.pending == null && current?.identity?.presentationRevision == library.presentationRevision &&
            current.identity.album == album && current.identity.timeZoneId == zone &&
            current.scope == library.scope && current.visibility == library.visibility
        ) {
            mutablePresentation.value = presentation.value.copy(
                state = current.copy(
                    scope = library.scope,
                    refreshFailed = library.refreshFailed,
                    refreshing = library.refreshing,
                ),
            )
            return
        }
        pageLifetime?.cancel()
        val retaining = current != null && current.visibility != null && current.visibility == library.visibility &&
            current.scope == library.scope && current.identity.album == album && current.identity.timeZoneId == zone
        mutablePresentation.value = if (retaining) presentation.value.copy(
            state = requireNotNull(current).copy(
                refreshing = true,
                refreshFailed = false,
                outdated = true,
            ),
        ) else EMPTY_DETAIL_PRESENTATION
        viewerReturn.resolving()
        val restoredAnchor = anchor
        val returning = viewerReturn.pending
        val target = returning?.position?.let { AlbumContentTarget.Media(it, 0) } ?: restoredAnchor?.let {
            AlbumContentTarget.Media(it.position, it.globalOrdinal)
        } ?: AlbumContentTarget.Start
        val placement = if (restoredAnchor == null && returning == null) {
            AlbumDetailPlacement.START_GROUP_HEADER
        } else {
            AlbumDetailPlacement.RESTORED_MEDIA
        }
        val opened = reader.openAlbum(album, zone, target)
        currentCoroutineContext().ensureActive()
        val latest = libraryStates.value as? LibraryState.Ready ?: return
        if (
            request != openSequence || !library.sameExceptRefreshActivity(latest) ||
            this.album.value != album || timeZoneId.value != zone
        ) return
        val generation = opened.getOrNull()
        if (
            generation == null || generation.presentationRevision != library.presentationRevision ||
            generation.album != album || generation.timeZoneId != zone
        ) {
            val failure = opened.leftOrNull()
            val retained = presentation.value.state as? AlbumDetailScreenState.Content
            val staleRead = failure == AlbumReaderFailure.STALE_GENERATION ||
                generation != null && generation.presentationRevision != library.presentationRevision
            if (returning == null && retaining && retained != null && staleRead) {
                mutablePresentation.value = presentation.value.copy(state = retained.copy(
                    refreshFailed = false,
                    refreshing = true,
                    outdated = true,
                ))
                return
            }
            mutablePresentation.value = if (returning == null && retaining && retained != null &&
                failure in RECOVERABLE_ALBUM_READ_FAILURES
            ) {
                presentation.value.copy(state = retained.copy(
                    refreshFailed = true,
                    refreshing = false,
                    outdated = true,
                ))
            } else EMPTY_DETAIL_PRESENTATION.copy(
                state = if (returning != null) AlbumDetailScreenState.Unavailable(album)
                else if (generation == null) failure.toAlbumDetailFailureState(album, library)
                else AlbumDetailScreenState.Unavailable(album),
            )
            viewerReturn.fallback()
            return
        }
        if (generation.itemCount == 0) {
            mutablePresentation.value = EMPTY_DETAIL_PRESENTATION.copy(
                state = if (library.refreshFailed) AlbumDetailScreenState.Unavailable(album)
                else AlbumDetailScreenState.Empty(album, library.scope),
            )
            viewerReturn.fallback()
            return
        }
        val resolved = requireNotNull(generation.resolvedTarget)
        val identity = AlbumContentIdentity(
            ++generationSequence,
            generation.presentationRevision,
            album,
            zone,
        )
        val resolvedAnchor = AlbumMediaAnchor(
            resolved.position,
            resolved.globalOrdinal,
            if (returning != null) 0 else anchor?.pixelOffset ?: 0,
            identity,
        )
        val lifetime = SupervisorJob(viewModelScope.coroutineContext[Job])
        pageLifetime = lifetime
        mutablePresentation.value = AlbumDetailUiPresentation(
            AlbumDetailScreenState.Content(
                album,
                library.scope,
                generation.itemCount,
                identity,
                resolvedAnchor,
                placement,
                library.refreshFailed,
                latest.refreshing,
                latest.visibility,
                initialItems = generation.initialItems.map { AlbumMediaPagingItem(identity, it) },
                previousViewport = if (returning != null) restoredAnchor?.takeIf {
                    it.identity.album == album && it.identity.timeZoneId == zone &&
                        it.identity.presentationRevision == library.presentationRevision
                } else null,
            ),
            generation.pages.map { page -> page.map { AlbumMediaPagingItem(identity, it) } }
                .cachedIn(CoroutineScope(viewModelScope.coroutineContext + lifetime)),
        )
        viewerReturn.resolved(identity.generationId, resolved.position.key)
    }

    fun updateAnchor(updated: AlbumMediaAnchor) {
        if (viewerReturn.pending != null) return
        val content = presentation.value.state as? AlbumDetailScreenState.Content ?: return
        if (updated.identity != content.identity || updated.globalOrdinal !in 0 until content.itemCount) return
        anchor = updated
        savedStateHandle.writeAlbumMediaAnchor(updated)
        mutablePresentation.value = presentation.value.copy(
            state = content.copy(
                resolvedAnchor = updated,
                placement = AlbumDetailPlacement.RESTORED_MEDIA,
            ),
        )
    }

    fun permissionResult() = requestRefresh(RefreshTrigger.PERMISSION_RESULT)
    fun retry() {
        retries.value++
        retryLibrary()
    }
}

private data class AlbumDetailOpenInput(
    val library: LibraryState,
    val album: AlbumId?,
    val timeZoneId: String,
    val retry: Long,
)

private fun LibraryState.toAlbumDetailState(album: AlbumId): AlbumDetailScreenState = when (this) {
    LibraryState.Bootstrapping -> AlbumDetailScreenState.Bootstrapping
    is LibraryState.Denied -> AlbumDetailScreenState.PermissionRequired(scope)
    is LibraryState.Unavailable -> AlbumDetailScreenState.Unavailable(album)
    is LibraryState.Ready -> AlbumDetailScreenState.Empty(album, scope)
}

private fun AlbumReaderFailure?.toAlbumDetailFailureState(
    album: AlbumId,
    library: LibraryState.Ready,
) = when (this) {
    AlbumReaderFailure.NOT_READY, AlbumReaderFailure.METADATA_BACKFILL_REQUIRED ->
        if (library.refreshFailed) AlbumDetailScreenState.Unavailable(album)
        else AlbumDetailScreenState.Bootstrapping
    else -> AlbumDetailScreenState.Unavailable(album)
}

private val EMPTY_DETAIL_PRESENTATION = AlbumDetailUiPresentation(
    AlbumDetailScreenState.Bootstrapping,
    flowOf(PagingData.empty()),
)

private val RECOVERABLE_ALBUM_READ_FAILURES = setOf(
    AlbumReaderFailure.DATABASE_BUSY,
    AlbumReaderFailure.DATABASE_IO,
    AlbumReaderFailure.DATABASE_FULL,
)

private const val DETAIL_VOLUME = "album.detail.volume"
private const val DETAIL_PATH = "album.detail.path"
private const val DETAIL_KIND = "album.detail.kind"
private const val DETAIL_ID = "album.detail.id"
private const val DETAIL_INSTANT = "album.detail.instant"
private const val DETAIL_ADDED = "album.detail.added"
private const val DETAIL_ORDINAL = "album.detail.ordinal"
private const val DETAIL_OFFSET = "album.detail.offset"

private fun SavedStateHandle.readAlbumMediaAnchor(): AlbumMediaAnchor? {
    val volume = get<String>(DETAIL_VOLUME) ?: return null
    val path = get<String>(DETAIL_PATH) ?: return null
    val kind = get<String>(DETAIL_KIND)?.let { runCatching { MediaKind.valueOf(it) }.getOrNull() }
        ?: return null
    val id = get<Long>(DETAIL_ID) ?: return null
    val instant = get<Long>(DETAIL_INSTANT) ?: return null
    val added = get<Long>(DETAIL_ADDED) ?: return null
    val ordinal = get<Int>(DETAIL_ORDINAL) ?: return null
    val offset = get<Int>(DETAIL_OFFSET) ?: return null
    val key = MediaKey.create(volume, kind, id).getOrNull() ?: return null
    if (ordinal < 0 || instant < 0 || added < 0) return null
    val album = AlbumId(volume, path)
    val identity = AlbumContentIdentity(0, 0, album, ZoneId.systemDefault().id)
    return AlbumMediaAnchor(TimelinePosition(instant, added, key), ordinal, offset, identity)
}

private fun SavedStateHandle.writeAlbumMediaAnchor(anchor: AlbumMediaAnchor) {
    val key = anchor.position.key
    this[DETAIL_VOLUME] = key.volumeName
    this[DETAIL_PATH] = anchor.identity.album.relativePath
    this[DETAIL_KIND] = key.kind.name
    this[DETAIL_ID] = key.mediaStoreId
    this[DETAIL_INSTANT] = anchor.position.timelineInstant
    this[DETAIL_ADDED] = anchor.position.dateAdded
    this[DETAIL_ORDINAL] = anchor.globalOrdinal
    this[DETAIL_OFFSET] = anchor.pixelOffset
}
