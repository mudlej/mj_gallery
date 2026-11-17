package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.paging.map
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.library.AlbumCatalogTarget
import com.mudlej.mjgallery.library.AlbumCatalogGeneration
import com.mudlej.mjgallery.library.AlbumReader
import com.mudlej.mjgallery.library.AlbumReaderFailure
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.RefreshTrigger
import dagger.hilt.android.lifecycle.HiltViewModel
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob

@HiltViewModel
internal class AlbumsViewModel private constructor(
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

    suspend fun warmupPage(
        album: AlbumId,
        revision: Long,
        direction: TimelineDirection = TimelineDirection.NEWEST_FIRST,
        field: com.mudlej.mjgallery.domain.media.MediaSortField = com.mudlej.mjgallery.domain.media.MediaSortField.DATE_TAKEN,
    ): List<com.mudlej.mjgallery.domain.media.MediaTile> =
        warmupReader?.firstPage(album, revision, direction, field)?.getOrNull().orEmpty()

    private val mutablePresentation = MutableStateFlow(
        EMPTY_PRESENTATION.copy(state = if (libraryStates.value is LibraryState.Ready) {
            AlbumsScreenState.Opening
        } else AlbumsScreenState.Bootstrapping),
    )
    val presentation = mutablePresentation.asStateFlow()
    private var generationSequence = 0L
    private var openSequence = 0L
    private var anchor = savedStateHandle.readAlbumLandingAnchor()
    private var pageLifetime: Job? = null
    private val retries = MutableStateFlow(0L)

    init {
        viewModelScope.launch {
            combine(libraryStates, retries) { library, retry -> library to retry }.onEach { (library, _) ->
                val current = presentation.value.state as? AlbumsScreenState.Content
                if (library is LibraryState.Ready && current != null &&
                    current.identity.presentationRevision == library.presentationRevision &&
                    current.scope == library.scope
                ) {
                    mutablePresentation.value = presentation.value.copy(
                        state = current.copy(refreshing = library.refreshing),
                    )
                }
            }.distinctUntilChanged { old, new ->
                old.second == new.second && old.first.sameExceptRefreshActivity(new.first)
            }.collectLatest { (library, _) -> open(library) }
        }
    }

    private suspend fun open(library: LibraryState) {
        val request = ++openSequence
        if (library !is LibraryState.Ready) {
            pageLifetime?.cancel()
            pageLifetime = null
            mutablePresentation.value = EMPTY_PRESENTATION.copy(state = library.toAlbumsState())
            return
        }
        val current = presentation.value.state as? AlbumsScreenState.Content
        if (current?.identity?.presentationRevision == library.presentationRevision &&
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
        pageLifetime = null
        val retaining = current != null && current.visibility != null &&
            current.visibility == library.visibility && current.scope == library.scope
        mutablePresentation.value = if (retaining) presentation.value.copy(
            state = requireNotNull(current).copy(refreshing = true, catalogOutdated = true),
        ) else EMPTY_PRESENTATION.copy(state = AlbumsScreenState.Opening)
        var requestedAnchor: AlbumLandingAnchor?
        val opened = run {
            var result: Either<AlbumReaderFailure, AlbumCatalogGeneration>
            do {
                requestedAnchor = anchor
                result = reader.openCatalog(requestedAnchor?.takeUnless { it.atCatalogStart() }?.let {
                    AlbumCatalogTarget(it.album, it.globalOrdinal, it.catalogPosition)
                })
                currentCoroutineContext().ensureActive()
            } while (retaining && result.isRight() && requestedAnchor?.album != anchor?.album)
            result
        }
        currentCoroutineContext().ensureActive()
        val latest = libraryStates.value as? LibraryState.Ready ?: return
        if (request != openSequence || !library.sameExceptRefreshActivity(latest)) return
        val generation = opened.getOrNull()
        if (opened.leftOrNull() == AlbumReaderFailure.STALE_GENERATION ||
            (generation != null && generation.presentationRevision != library.presentationRevision)
        ) {
            return
        }
        if (generation == null) {
            if (retaining && opened.leftOrNull() in setOf(
                    AlbumReaderFailure.DATABASE_BUSY, AlbumReaderFailure.DATABASE_IO, AlbumReaderFailure.DATABASE_FULL,
                )
            ) {
                val retained = presentation.value.state as? AlbumsScreenState.Content ?: return
                mutablePresentation.value = presentation.value.copy(
                    state = retained.copy(refreshFailed = true, refreshing = false, catalogOutdated = true),
                )
                return
            }
            mutablePresentation.value = EMPTY_PRESENTATION.copy(
                state = opened.leftOrNull().toAlbumsFailureState(library),
            )
            return
        }
        if (generation.itemCount == 0) {
            mutablePresentation.value = EMPTY_PRESENTATION.copy(
                state = if (library.refreshFailed) AlbumsScreenState.Unavailable
                else AlbumsScreenState.Empty(library.scope),
            )
            return
        }
        val resolved = requireNotNull(generation.resolvedTarget)
        val identity = AlbumCatalogIdentity(++generationSequence, generation.presentationRevision)
        val resolvedAnchor = AlbumLandingAnchor(
            resolved.summary.id,
            resolved.globalOrdinal,
            anchor?.pixelOffset ?: 0,
            identity,
            resolved.catalogPosition,
        )
        val lifetime = SupervisorJob(viewModelScope.coroutineContext[Job])
        pageLifetime = lifetime
        val pages = generation.pages.map { page ->
            page.map { AlbumCatalogPagingItem(identity, it) }
        }.cachedIn(CoroutineScope(viewModelScope.coroutineContext + lifetime))
        mutablePresentation.value = AlbumsUiPresentation(
            AlbumsScreenState.Content(
                library.scope,
                generation.itemCount,
                identity,
                resolvedAnchor,
                library.refreshFailed,
                latest.refreshing,
                generation.initialItems.map { AlbumCatalogPagingItem(identity, it) },
                library.visibility,
                nameCollisions = current?.nameCollisions.orEmpty(),
            ),
            pages,
        )
        CoroutineScope(viewModelScope.coroutineContext + lifetime).launch {
            val colliding = collidingAlbums(reader.catalogAlbumIds(generation.presentationRevision).getOrNull() ?: return@launch)
            val shown = presentation.value.state as? AlbumsScreenState.Content ?: return@launch
            if (shown.identity == identity && shown.nameCollisions != colliding) {
                mutablePresentation.value = presentation.value.copy(state = shown.copy(nameCollisions = colliding))
            }
        }
    }

    fun updateAnchor(updated: AlbumLandingAnchor) {
        val content = presentation.value.state as? AlbumsScreenState.Content ?: return
        if (updated.identity != content.identity || updated.globalOrdinal !in 0 until content.itemCount) return
        anchor = updated
        savedStateHandle.writeAlbumLandingAnchor(updated)
        mutablePresentation.value = presentation.value.copy(
            state = content.copy(resolvedAnchor = updated),
        )
    }

    fun permissionResult() = requestRefresh(RefreshTrigger.PERMISSION_RESULT)
    fun retry() {
        retries.value++
        retryLibrary()
    }
}

private fun AlbumLandingAnchor.atCatalogStart() = globalOrdinal == 0 && pixelOffset >= 0

private fun LibraryState.toAlbumsState(): AlbumsScreenState = when (this) {
    LibraryState.Bootstrapping -> AlbumsScreenState.Bootstrapping
    is LibraryState.Denied -> AlbumsScreenState.PermissionRequired(scope)
    is LibraryState.Unavailable -> AlbumsScreenState.Unavailable
    is LibraryState.Ready -> if (itemCount == 0 && !refreshFailed) AlbumsScreenState.Empty(scope)
    else AlbumsScreenState.Unavailable
}

private fun AlbumReaderFailure?.toAlbumsFailureState(library: LibraryState.Ready) = when (this) {
    AlbumReaderFailure.NOT_READY, AlbumReaderFailure.METADATA_BACKFILL_REQUIRED ->
        if (library.refreshFailed) AlbumsScreenState.Unavailable else AlbumsScreenState.Bootstrapping
    else -> AlbumsScreenState.Unavailable
}

private val EMPTY_PRESENTATION = AlbumsUiPresentation(
    AlbumsScreenState.Bootstrapping,
    flowOf(PagingData.empty()),
)

private const val ALBUM_ANCHOR_VOLUME = "albums.anchor.volume"
private const val ALBUM_ANCHOR_PATH = "albums.anchor.path"
private const val ALBUM_ANCHOR_ORDINAL = "albums.anchor.ordinal"
private const val ALBUM_ANCHOR_OFFSET = "albums.anchor.offset"
private const val ALBUM_ANCHOR_PIN = "albums.anchor.pin"
private const val ALBUM_ANCHOR_ACTIVITY = "albums.anchor.activity"

private fun SavedStateHandle.readAlbumLandingAnchor(): AlbumLandingAnchor? {
    val volume = get<String>(ALBUM_ANCHOR_VOLUME) ?: return null
    val path = get<String>(ALBUM_ANCHOR_PATH) ?: return null
    val ordinal = get<Int>(ALBUM_ANCHOR_ORDINAL) ?: return null
    val offset = get<Int>(ALBUM_ANCHOR_OFFSET) ?: return null
    if (ordinal < 0) return null
    val album = AlbumId(volume, path)
    val pin = get<Int>(ALBUM_ANCHOR_PIN)
    val activity = get<Long>(ALBUM_ANCHOR_ACTIVITY)
    val position = if (pin != null && activity != null && activity >= 0) {
        com.mudlej.mjgallery.library.AlbumCatalogPosition(pin, activity, album)
    } else null
    return AlbumLandingAnchor(album, ordinal, offset, AlbumCatalogIdentity(0, 0), position)
}

private fun SavedStateHandle.writeAlbumLandingAnchor(anchor: AlbumLandingAnchor) {
    this[ALBUM_ANCHOR_VOLUME] = anchor.album.volumeName
    this[ALBUM_ANCHOR_PATH] = anchor.album.relativePath
    this[ALBUM_ANCHOR_ORDINAL] = anchor.globalOrdinal
    this[ALBUM_ANCHOR_OFFSET] = anchor.pixelOffset
    this[ALBUM_ANCHOR_PIN] = anchor.catalogPosition?.pinRank
    this[ALBUM_ANCHOR_ACTIVITY] = anchor.catalogPosition?.newestTimelineInstant
}
