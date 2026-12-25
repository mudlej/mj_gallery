package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.cachedIn
import androidx.paging.map
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaCollection
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.ViewerReturnRequest
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.MediaAccessKind
import com.mudlej.mjgallery.library.RefreshTrigger
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineTarget
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.PreferenceUpdateFailure
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.ZoneId
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@HiltViewModel
internal class TimelineViewModel private constructor(
    private val libraryStates: StateFlow<LibraryState>,
    private val timelineReader: TimelineReader,
    internal val warmupReader: com.mudlej.mjgallery.library.TimelineWarmupReader?,
    private val savedStateHandle: SavedStateHandle,
    private val requestRefresh: (RefreshTrigger) -> Unit,
    private val retryLibrary: () -> Unit,
    writeGridColumns: suspend (TimelineGridProfile, TimelineGridColumnChoice) -> Either<PreferenceUpdateFailure, Unit>,
    private val membership: MediaCollectionMembership = MediaCollectionMembership.Timeline,
    private val notReadyGraceMillis: Long = TIMELINE_NOT_READY_GRACE_MILLIS,
) : ViewModel() {
    @Inject
    constructor(
        coordinator: LibraryCoordinator,
        timelineReader: TimelineReader,
        warmupReader: com.mudlej.mjgallery.library.TimelineWarmupReader,
        albumReader: com.mudlej.mjgallery.library.AlbumReader,
        albumWarmupReader: com.mudlej.mjgallery.library.AlbumWarmupReader,
        savedStateHandle: SavedStateHandle,
        preferenceStore: PreferenceStore,
    ) : this(TimelineSource.of(savedStateHandle, timelineReader, warmupReader, albumReader,
        albumWarmupReader, preferenceStore), savedStateHandle, coordinator)

    private constructor(source: TimelineSource, savedStateHandle: SavedStateHandle, coordinator: LibraryCoordinator) : this(
        coordinator.state, source.reader, source.warmup, savedStateHandle, coordinator::requestRefresh,
        coordinator::retry, source.writeGridColumns, source.membership)

    internal constructor(libraryStates: StateFlow<LibraryState>, timelineReader: TimelineReader, savedStateHandle: SavedStateHandle,
        membership: MediaCollectionMembership = MediaCollectionMembership.Timeline, grace: Long = TIMELINE_NOT_READY_GRACE_MILLIS) :
        this(libraryStates, timelineReader, null, savedStateHandle, {}, {}, { _, _ -> Unit.right() }, membership, grace)

    private var anchor = savedStateHandle.readTimelineAnchor()
    private val query = MutableStateFlow(anchor?.generationIdentity?.query
        ?: TimelineQuery(savedStateHandle.timelineSortDirection(), ZoneId.systemDefault().id, savedStateHandle.timelineSortField()))
    private val mutablePresentation = MutableStateFlow(EMPTY_TIMELINE_PRESENTATION.copy(
        state = if (libraryStates.value is LibraryState.Ready) TimelineScreenState.Opening else libraryStates.value.toScreenState(),
    ))
    val presentation = mutablePresentation.asStateFlow()
    val state = presentation.map { it.state }.stateIn(viewModelScope, SharingStarted.Eagerly, TimelineScreenState.Bootstrapping)

    private var generationSequence = 0L
    private var intentSequence = 0L
    private var placementSequence = 0L
    private var latestAcceptedRequestId = 0L
    private var openJob: Job? = null
    private var pageLifetime: Job? = null
    private var preparation: Job? = null
    private var navigationIndex: TimelineDayIndex? = null
    private var preparationFailed = false
    private var target: TimelineTarget = anchor?.toReaderTarget() ?: TimelineTarget.Start
    private var targetPixelOffset: Int? = anchor?.pixelOffset
    private var readerSnapshot: TimelineReaderSnapshot? = null
    private var routeWasAttached = false
    private var routeAttachmentSequence = 0L
    private var currentRouteAttachmentId: Long? = null
    private val demand = TimelineDemandGuard()
    private val gridPreferences = TimelineGridPreferenceWriter(writeGridColumns)
    private val returnPlacement = ViewerReturnPlacement()
    val viewerReturn = returnPlacement.state

    init {
        viewModelScope.launch {
            combine(libraryStates, query) { library, query -> library to query }
                .onEach { (library, capturedQuery) ->
                    val content = presentation.value.state as? TimelineScreenState.Content
                    if (content?.matches(library) == true && content.generationIdentity.query == capturedQuery && library is LibraryState.Ready) {
                        updateContent { it.copy(
                            scope = library.scope,
                            refreshFailed = library.refreshFailed,
                            refreshing = library.refreshing,
                        ) }
                    }
                }
                .distinctUntilChanged { old, new -> old.second == new.second && old.first.sameOpenGeneration(new.first) }
                .collectLatest { (library, capturedQuery) ->
                    coroutineScope {
                    openJob?.cancel()
                    preparation?.cancel()
                    navigationIndex = null
                    preparationFailed = false
                    preparation = null
                    readerSnapshot = null
                    demand.clear()
                    pageLifetime?.cancel()
                    pageLifetime = null
                    if (library !is LibraryState.Ready || library.itemCount == 0) {
                        mutablePresentation.value = EMPTY_TIMELINE_PRESENTATION.copy(state = library.toScreenState())
                        if (library != LibraryState.Bootstrapping) returnPlacement.fallback()
                        return@coroutineScope
                    }
                    val previous = presentation.value.state as? TimelineScreenState.Content
                    target = previous?.navigationRequest?.takeUnless { it.status == TimelineNavigationStatus.PLACED }
                        ?.position?.takeIf { capturedQuery.field.grouped }?.let { TimelineTarget.Date(it.epochDay) }
                        ?: anchor?.revisionTarget() ?: target
                    returnPlacement.pending?.let { target = TimelineTarget.Media(it.position.key, it.position) }
                    val retaining = previous != null && previous.visibility != null &&
                        previous.visibility == library.visibility && previous.scope == library.scope &&
                        previous.generationIdentity.query.sameExceptSort(capturedQuery)
                    mutablePresentation.value = if (retaining) presentation.value.copy(state = requireNotNull(previous).copy(
                        refreshing = previous.refreshing || previous.generationIdentity.query == capturedQuery, contentOutdated = true, navigationIndex = null,
                        navigationRequest = null, settledPlacement = null, navigationUnavailable = false,
                    )) else EMPTY_TIMELINE_PRESENTATION.copy(state = TimelineScreenState.Opening)
                    preparation = launch {
                        prepareNavigation(library, capturedQuery)
                    }
                    open(target, null, if (target == TimelineTarget.Start) 0 else targetPixelOffset)
                    awaitCancellation()
                    }
                }
        }
    }

    fun navigate(request: TimelineNavigationRequest): TimelineNavigationRequest? = navigateFromRoute(null, request)

    fun returnFromViewer(request: ViewerReturnRequest) {
        if (!returnPlacement.begin(request)) return
        if (request.collection != MediaCollection(membership, query.value.direction, query.value.field)) {
            returnPlacement.fallback()
            return
        }
        val library = libraryStates.value
        if (library != LibraryState.Bootstrapping && (library !is LibraryState.Ready || library.itemCount == 0)) {
            returnPlacement.fallback()
            return
        }
        open(TimelineTarget.Media(request.position.key, request.position), null, 0, false)
    }

    fun cancelViewerReturn() = returnPlacement.cancel()

    internal fun navigateFromRoute(
        attachmentId: Long?,
        request: TimelineNavigationRequest,
    ): TimelineNavigationRequest? {
        if (!attachmentId.matchesTimelineRoute(currentRouteAttachmentId)) return null
        if (returnPlacement.pending != null) return null
        val content = presentation.value.state as? TimelineScreenState.Content ?: return null
        if (!content.matches(libraryStates.value)) return null
        if (request.presentationRevision != content.presentationRevision ||
            request.generationIdentity.query != content.generationIdentity.query) return null
        if (request.status != TimelineNavigationStatus.PENDING || request.requestId <= latestAcceptedRequestId) return null
        val fromCurrentWindow = request.generationIdentity == content.generationIdentity
        val handoff = content.navigationRequest?.takeIf { it.status == TimelineNavigationStatus.PENDING }
        if (!fromCurrentWindow && (handoff == null ||
                request.generationIdentity.generationId !in handoff.generationIdentity.generationId..content.generationIdentity.generationId ||
                request.requestId <= handoff.requestId)) return null
        val index = content.navigationIndex ?: return null
        if (index.indexOf(request.position.epochDay) < 0 || request.position.globalOrdinal !in 0 until content.itemCount) return null
        val local = request.localAnchor?.takeIf { fromCurrentWindow }
        if (local != null) {
            if (!presentation.value.matchesAnchor(local, libraryStates.value)) return null
            latestAcceptedRequestId = request.requestId
            intentSequence++
            openJob?.cancel()
            demand.clear()
            target = local.toReaderTarget()
            targetPixelOffset = -request.position.scrollOffset
            updateContent {
                it.copy(
                    navigationRequest = request,
                    acceptedRequestCursor = request.requestId,
                    settledPlacement = if (request.handleFraction != null) null else TimelineSettledPlacement(
                        placementId = ++placementSequence,
                        position = TimelinePlacementTarget(
                            local.position,
                            request.position.globalOrdinal,
                            request.presentationRevision,
                        ),
                        pixelOffset = -request.position.scrollOffset,
                        navigationRequestId = request.requestId,
                        header = request.position.header,
                    ),
                    navigationFailed = false,
                )
            }
        } else {
            val accepted = request.copy(localAnchor = null)
            val snapshot = readerSnapshot?.forContent(content) ?: return null
            latestAcceptedRequestId = request.requestId
            open(
                TimelineTarget.Ordinal(
                    accepted.position.globalOrdinal,
                    snapshot,
                ),
                accepted,
            )
        }
        return request
    }

    internal fun acknowledgeLocalNavigationFromRoute(
        attachmentId: Long?,
        requestId: Long,
        measuredAnchor: TimelineViewportAnchor,
    ): Boolean {
        if (!attachmentId.matchesTimelineRoute(currentRouteAttachmentId) ||
            !presentation.value.matchesAnchor(measuredAnchor, libraryStates.value)) return false
        val content = presentation.value.state as? TimelineScreenState.Content ?: return false
        val request = content.navigationRequest ?: return false
        if (!content.matches(libraryStates.value) || !request.matchesLocalPlacement(requestId, measuredAnchor)) return false
        confirmAnchor(measuredAnchor)
        updateContent { it.copy(settledPlacement = null,
            navigationRequest = request.copy(status = TimelineNavigationStatus.PLACED), navigationFailed = false) }
        return true
    }

    internal fun beginDirectScroll(attachmentId: Long) {
        if (returnPlacement.pending != null) return
        if (!attachmentId.matchesTimelineRoute(currentRouteAttachmentId)) return
        if ((presentation.value.state as? TimelineScreenState.Content)?.contentOutdated == true) return
        if (demand.ordinal == null) {
            intentSequence++
            openJob?.cancel()
        }
        updateContent { it.copy(navigationRequest = null, settledPlacement = null) }
    }

    internal fun demandMedia(attachmentId: Long, ordinal: Int, identity: TimelineGenerationIdentity, revision: Long, loaded: IntRange? = null) {
        if (returnPlacement.pending != null) return
        if (!attachmentId.matchesTimelineRoute(currentRouteAttachmentId)) return
        val content = presentation.value.state as? TimelineScreenState.Content ?: return
        if (!demand.accepts(content, libraryStates.value, ordinal, identity, revision, openJob?.isActive == true, loaded)) return
        val snapshot = readerSnapshot?.forContent(content) ?: return
        demand.demanded(ordinal)
        open(TimelineTarget.Ordinal(ordinal, snapshot), null, viewportOnly = true)
    }

    private fun open(
        destination: TimelineTarget,
        navigation: TimelineNavigationRequest?,
        pixelOffset: Int? = null,
        header: Boolean? = null,
        viewportOnly: Boolean = false,
    ) {
        if (!viewportOnly) {
            demand.clear()
            target = destination
            targetPixelOffset = pixelOffset
        }
        val intent = ++intentSequence
        val capturedQuery = query.value
        val library = libraryStates.value as? LibraryState.Ready ?: return
        returnPlacement.resolving()
        if (navigation != null && navigation.presentationRevision != library.presentationRevision) return
        openJob?.cancel()
        updateContent {
            it.copy(
                navigationRequest = navigation,
                settledPlacement = null,
                navigationFailed = false,
                acceptedRequestCursor = maxOf(
                    it.acceptedRequestCursor,
                    navigation?.requestId ?: 0L,
                ),
            )
        }
        openJob = viewModelScope.launch {
            val capturedAnchor = anchor
            val opened = timelineReader.open(capturedQuery, destination)
            if (intent != intentSequence || capturedQuery != query.value || !library.sameOpenGeneration(libraryStates.value)) return@launch
            val retained = presentation.value.state as? TimelineScreenState.Content
            if (returnPlacement.pending == null && retained?.contentOutdated == true && capturedAnchor != anchor) {
                anchor?.let { open(it.revisionTarget(), null, if (it.atTimelineStart()) 0 else it.pixelOffset) }
                return@launch
            }
            val generation = opened.getOrNull()
            val resolved = generation?.resolvedTarget
            if (generation?.matchesOpening(library, capturedQuery, membership, navigation) == true && generation.itemCount == 0) {
                pageLifetime?.cancel()
                pageLifetime = null
                readerSnapshot = generation.snapshot
                returnPlacement.fallback()
                mutablePresentation.value = EMPTY_TIMELINE_PRESENTATION.copy(state = library.emptyTimelineState())
                return@launch
            }
            if (generation == null || resolved == null || !generation.matchesOpening(library, capturedQuery, membership, navigation)) {
                returnPlacement.fallback()
                val current = presentation.value.state as? TimelineScreenState.Content
                if (current?.generationIdentity?.query == capturedQuery && opened.leftOrNull() !in setOf(TimelineReaderFailure.NOT_READY, TimelineReaderFailure.DATABASE_UNAVAILABLE)) updateContent { it.copy(
                    navigationRequest = navigation?.copy(status = TimelineNavigationStatus.FAILED),
                    settledPlacement = null, navigationFailed = true, refreshing = false,
                ) }
                else {
                    pageLifetime?.cancel()
                    pageLifetime = null
                    val preparing = opened.leftOrNull() == TimelineReaderFailure.NOT_READY
                    val unavailable = EMPTY_TIMELINE_PRESENTATION.copy(state = TimelineScreenState.Unavailable)
                    mutablePresentation.value = if (preparing) unavailable.copy(state = TimelineScreenState.Opening) else unavailable
                    if (preparing) { kotlinx.coroutines.delay(notReadyGraceMillis); mutablePresentation.value = unavailable }
                }
                return@launch
            }
            val identity = TimelineGenerationIdentity(++generationSequence, capturedQuery)
            demand.opened(identity.generationId, viewportOnly)
            returnPlacement.resolved(identity.generationId, resolved.position.key)
            readerSnapshot = generation.snapshot
            pageLifetime?.cancel()
            val lifetime = SupervisorJob(viewModelScope.coroutineContext[Job])
            pageLifetime = lifetime
            mutablePresentation.value = TimelineUiPresentation(
                generation.timelineContent(
                    library, identity,
                    placement = if (viewportOnly) null else resolved.timelinePlacement(
                        ++placementSequence, navigation, pixelOffset,
                        header ?: (destination is TimelineTarget.Date || destination == TimelineTarget.Start),
                        viewerReturn = returnPlacement.pending != null,
                        previousViewport = capturedAnchor?.takeIf { it.presentationRevision == library.presentationRevision && it.generationIdentity.query == capturedQuery },
                    ),
                    libraryStates.value as? LibraryState.Ready, navigationIndex, preparationFailed,
                    navigation, latestAcceptedRequestId,
                ),
                generation.pages.map { paging -> paging.map { TimelinePagingItem(identity, it) } }
                    .cachedIn(CoroutineScope(viewModelScope.coroutineContext + lifetime)),
                identity.generationId,
            )
        }
    }

    fun restoreMedia(anchor: TimelineViewportAnchor) {
        if (returnPlacement.pending != null) return
        if (!presentation.value.matchesAnchor(anchor, libraryStates.value)) return
        open(anchor.toReaderTarget(), null, anchor.pixelOffset)
    }

    fun routeAttached(): TimelineRouteAttachment {
        check(routeAttachmentSequence < Long.MAX_VALUE) { "Timeline route attachment identity exhausted" }
        val attachmentId = ++routeAttachmentSequence
        currentRouteAttachmentId = attachmentId
        if (!routeWasAttached) {
            routeWasAttached = true
            return TimelineRouteAttachment(attachmentId)
        }
        val content = presentation.value.state as? TimelineScreenState.Content
            ?: return TimelineRouteAttachment(attachmentId)
        if (content.contentOutdated) return TimelineRouteAttachment(attachmentId)
        val placement = content.settledPlacement
        if (placement != null) {
            updateContent { it.copy(settledPlacement = placement.copy(placementId = ++placementSequence)) }
            return TimelineRouteAttachment(attachmentId)
        }
        val interruptedPlacement = content.navigationRequest?.recreatedLocalPlacement(placementSequence + 1L)
        if (interruptedPlacement != null) {
            placementSequence = interruptedPlacement.placementId
            updateContent { it.copy(settledPlacement = interruptedPlacement) }
            return TimelineRouteAttachment(attachmentId)
        }
        if (returnPlacement.pending != null) return TimelineRouteAttachment(attachmentId, presentation.value.generationId)
        if (
            content.navigationRequest?.status?.let { it != TimelineNavigationStatus.PLACED } == true ||
            content.navigationFailed
        ) {
            return TimelineRouteAttachment(attachmentId, presentation.value.generationId)
        }
        val confirmed = anchor?.takeIf { presentation.value.matchesAnchor(it, libraryStates.value) }
            ?: return TimelineRouteAttachment(attachmentId)
        val ordinal = confirmed.globalOrdinal
        if (ordinal != null) {
            updateContent { it.copy(settledPlacement = TimelineSettledPlacement(
                ++placementSequence,
                TimelinePlacementTarget(confirmed.position, ordinal, content.presentationRevision),
                confirmed.pixelOffset,
            )) }
            return TimelineRouteAttachment(attachmentId)
        }
        val previousGeneration = presentation.value.generationId
        open(confirmed.toReaderTarget(), null, confirmed.pixelOffset)
        return TimelineRouteAttachment(attachmentId, previousGeneration)
    }

    fun routeDetached(attachmentId: Long) {
        if (currentRouteAttachmentId == attachmentId) currentRouteAttachmentId = null
    }

    fun requestReflow(reflow: TimelineReflowTarget): Boolean = requestReflowFromRoute(null, reflow)

    internal fun requestReflowFromRoute(
        attachmentId: Long?,
        reflow: TimelineReflowTarget,
    ): Boolean {
        if (!attachmentId.matchesTimelineRoute(currentRouteAttachmentId)) return false
        if (returnPlacement.pending != null) return false
        val anchor = reflow.anchor
        if (!presentation.value.matchesAnchor(anchor, libraryStates.value)) return false
        val content = presentation.value.state as? TimelineScreenState.Content ?: return false
        if (reflow.globalOrdinal !in 0 until content.itemCount) return false
        intentSequence++
        openJob?.cancel()
        demand.clear()
        target = anchor.toReaderTarget()
        targetPixelOffset = anchor.pixelOffset
        updateContent { current ->
            current.copy(
                navigationRequest = null,
                settledPlacement = TimelineSettledPlacement(
                    placementId = ++placementSequence,
                    position = TimelinePlacementTarget(
                        anchor.position,
                        reflow.globalOrdinal,
                        anchor.presentationRevision,
                    ),
                    pixelOffset = anchor.pixelOffset,
                ),
                navigationFailed = false,
            )
        }
        return true
    }

    fun updateViewportAnchor(anchor: TimelineViewportAnchor) = updateViewportAnchorFromRoute(null, anchor)

    internal fun updateViewportAnchorFromRoute(
        attachmentId: Long?,
        anchor: TimelineViewportAnchor,
    ) {
        if (returnPlacement.pending != null || anchor.generationIdentity.query != query.value) return
        if (!attachmentId.matchesTimelineRoute(currentRouteAttachmentId)) return
        if (
            attachmentId != null &&
            (presentation.value.state as? TimelineScreenState.Content)?.settledPlacement != null
        ) return
        val content = presentation.value.state as? TimelineScreenState.Content ?: return
        val library = libraryStates.value as? LibraryState.Ready
        val retainedAnchor = content.contentOutdated && content.visibility != null &&
            content.visibility == library?.visibility && content.scope == library.scope &&
            anchor.generationIdentity == content.generationIdentity && anchor.presentationRevision == content.presentationRevision
        if (!presentation.value.matchesAnchor(anchor, libraryStates.value) && !retainedAnchor) return
        confirmAnchor(anchor)
    }

    internal fun acknowledgePlacementFromRoute(
        attachmentId: Long?,
        placementId: Long,
        measuredAnchor: TimelineViewportAnchor,
    ): Boolean {
        if (!attachmentId.matchesTimelineRoute(currentRouteAttachmentId) ||
            !presentation.value.matchesAnchor(measuredAnchor, libraryStates.value)) return false
        val content = presentation.value.state as? TimelineScreenState.Content ?: return false
        val placement = content.settledPlacement?.takeIf { it.placementId == placementId } ?: return false
        if (!content.matches(libraryStates.value) || !measuredAnchor.matches(placement.position)) return false
        if (returnPlacement.pending != null && viewerReturn.value?.generation != content.generationIdentity.generationId) return false
        returnPlacement.pending?.let {
            returnPlacement.placed(it.id, content.generationIdentity.generationId, placement.position.position.key)
        }
        confirmAnchor(measuredAnchor)
        updateContent { it.copy(settledPlacement = null,
            navigationRequest = it.navigationRequest?.copy(status = TimelineNavigationStatus.PLACED), navigationFailed = false) }
        return true
    }

    fun rejectPlacement(placementId: Long) = rejectPlacementFromRoute(null, placementId)

    internal fun rejectPlacementFromRoute(attachmentId: Long?, placementId: Long) {
        if (!attachmentId.matchesTimelineRoute(currentRouteAttachmentId)) return
        val content = presentation.value.state as? TimelineScreenState.Content ?: return
        if (!content.matches(libraryStates.value) || content.settledPlacement?.placementId != placementId) return
        returnPlacement.fallback()
        updateContent { it.copy(
            settledPlacement = null,
            navigationRequest = it.navigationRequest?.copy(status = TimelineNavigationStatus.FAILED),
            navigationFailed = true,
        ) }
    }

    fun updateQuery(query: TimelineQuery, fromStart: Boolean = false) {
        if (query == this.query.value) return
        returnPlacement.fallback()
        if (fromStart) {
            anchor = null
            savedStateHandle.clearTimelineAnchor()
            target = TimelineTarget.Start
            targetPixelOffset = 0
        } else target = anchor?.toReaderTarget() ?: target
        readerSnapshot = null
        updateContent { it.copy(navigationIndex = null, navigationRequest = null, settledPlacement = null) }
        this.query.value = query
    }

    fun updateTimeZone(timeZoneId: String) = query.value.copy(timeZoneId = timeZoneId).let { if (it.dayZoneId != query.value.dayZoneId) updateQuery(it) }

    fun updateSort(field: MediaSortField, direction: TimelineDirection) {
        savedStateHandle.writeTimelineSort(field, direction)
        updateQuery(query.value.copy(direction = direction, field = field, timeZoneId = ZoneId.systemDefault().id), fromStart = true)
    }

    fun requestAccessKinds(): Set<MediaAccessKind> = state.value.requiredAccessKinds()
    fun changeAccessKinds(): Set<MediaAccessKind> = setOf(MediaAccessKind.IMAGE, MediaAccessKind.VIDEO)
    fun permissionResult() = requestRefresh(RefreshTrigger.PERMISSION_RESULT)
    suspend fun updateGridColumns(profile: TimelineGridProfile, choice: TimelineGridColumnChoice) =
        gridPreferences.update(profile, choice)
    fun retry() {
        val library = libraryStates.value as? LibraryState.Ready
        val content = presentation.value.state as? TimelineScreenState.Content
        val demanded = demand.ordinal
        if (content?.navigationFailed == true && demanded != null) {
            readerSnapshot?.forContent(content)?.let { open(TimelineTarget.Ordinal(demanded, it), null, viewportOnly = true) }
            return
        }
        if ((navigationIndex == null || content?.navigationUnavailable == true) && library != null) {
            preparationFailed = false
            preparation?.cancel()
            val capturedQuery = query.value
            preparation = viewModelScope.launch { prepareNavigation(library, capturedQuery) }
        }
        val requested = content?.navigationRequest?.takeIf {
            it.status != TimelineNavigationStatus.PLACED && it.presentationRevision == library?.presentationRevision &&
                it.generationIdentity.query == query.value
        }?.copy(status = TimelineNavigationStatus.PENDING, localAnchor = null)
        when {
            requested != null -> readerSnapshot?.forContent(requireNotNull(content))?.let { snapshot ->
                open(
                    TimelineTarget.Ordinal(requested.position.globalOrdinal, snapshot),
                    requested,
                )
            }
            content == null || content.navigationFailed || content.settledPlacement != null -> open(target, null, targetPixelOffset)
        }
        if (content == null || content.refreshFailed) retryLibrary()
    }

    private suspend fun prepareNavigation(library: LibraryState.Ready, capturedQuery: TimelineQuery) {
        val index = timelineReader.prepareNavigation(capturedQuery).getOrNull()?.takeIf {
            it.matchesOpening(library, capturedQuery, membership)
        }
        currentCoroutineContext().ensureActive()
        if (capturedQuery != query.value || !library.sameOpenGeneration(libraryStates.value)) return
        navigationIndex = index
        preparationFailed = index == null
        updateContent {
            if (it.presentationRevision == library.presentationRevision && it.generationIdentity.query == capturedQuery)
                it.withNavigationIndex(index) else it
        }
    }

    private fun confirmAnchor(anchor: TimelineViewportAnchor) {
        val placement = (presentation.value.state as? TimelineScreenState.Content)?.settledPlacement?.position
        val confirmed = anchor.copy(globalOrdinal = anchor.globalOrdinal ?: placement?.takeIf { it.position == anchor.position }?.globalOrdinal)
        this.anchor = confirmed
        target = confirmed.toReaderTarget()
        targetPixelOffset = confirmed.pixelOffset
        savedStateHandle.writeTimelineAnchor(confirmed)
    }

    private fun updateContent(transform: (TimelineScreenState.Content) -> TimelineScreenState.Content) {
        val current = mutablePresentation.value
        val content = current.state as? TimelineScreenState.Content ?: return
        mutablePresentation.value = current.copy(state = transform(content))
    }
}
