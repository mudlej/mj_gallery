package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.LocalPreviewDemandActive
import com.mudlej.mjgallery.media.PreviewViewportDemand
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.flow.flowOf

internal class TimelineScreenFixture(
    val compose: ComposeContentTestRule,
) {
    fun setTimeline(
        state: TimelineScreenState,
        values: List<TimelinePageItem> = emptyList(),
        callbacks: TimelineCallbacks = callbacks(),
        gridConfiguration: TimelineGridConfiguration = GRID,
        modifier: Modifier = Modifier,
        density: Density? = null,
        layoutDirection: LayoutDirection? = null,
        layoutRegions: List<MjRootLayoutRegion> = emptyList(),
        preview: TimelinePreview = EMPTY_PREVIEW,
        previewPrefetchLifecycle: PreviewPrefetchLifecycle = EMPTY_PREFETCH,
        renderIdentityMarkers: Boolean = false,
        observableState: androidx.compose.runtime.State<TimelineScreenState>? = null,
        neighborLookup: PreviewNeighborLookup? = null,
        demandActive: Boolean = true,
    ) {
        show {
            val currentState = observableState?.value ?: state
            val generationIdentity = (currentState as? TimelineScreenState.Content)
                ?.generationIdentity ?: GENERATION
            val items = remember(values, generationIdentity) {
                flowOf(PagingData.from(values.map { TimelinePagingItem(generationIdentity, it) }))
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(
                LocalDensity provides (density ?: LocalDensity.current),
                LocalLayoutDirection provides (layoutDirection ?: LocalLayoutDirection.current),
                LocalPreviewDemandActive provides demandActive,
            ) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = currentState,
                        items = items,
                        pagingGenerationIdentity = generationIdentity,
                        gridConfiguration = gridConfiguration,
                        callbacks = callbacks,
                        preview = preview,
                        previewPrefetchLifecycle = previewPrefetchLifecycle,
                        modifier = modifier,
                        layoutRegions = layoutRegions,
                        renderIdentityMarkers = renderIdentityMarkers,
                        neighborLookup = neighborLookup,
                    )
                }
            }
        }
    }

    private val shown = mutableStateOf<Pair<Int, @Composable () -> Unit>?>(null)

    private fun show(body: @Composable () -> Unit) {
        val previous = shown.value
        if (previous == null) {
            shown.value = 0 to body
            compose.setContent {
                shown.value?.let { (generation, content) -> key(generation) { content() } }
            }
        } else {
            compose.runOnIdle { shown.value = previous.first + 1 to body }
            compose.waitForIdle()
        }
    }

    fun content(
        scope: MediaAccessScope = FULL,
        itemCount: Int,
        revision: Long = REVISION,
        placement: TimelineSettledPlacement? = null,
        direction: TimelineDirection = TimelineDirection.NEWEST_FIRST,
        generationId: Long = GENERATION.generationId,
        epochDay: Long = DEFAULT_DAY,
        navigationRequest: TimelineNavigationRequest? = null,
    ) = TimelineScreenState.Content(
        scope = scope,
        itemCount = itemCount,
        presentationRevision = revision,
        generationIdentity = GENERATION.copy(
            generationId = generationId,
            query = GENERATION.query.copy(direction = direction),
        ),
        navigationIndex = TimelineDayIndex.Builder(revision, "UTC").apply {
            append(epochDay, itemCount)
        }.build(),
        settledPlacement = placement,
        navigationRequest = navigationRequest,
    )

    fun callbacks(
        request: () -> Unit = {},
        change: () -> Unit = {},
        retry: () -> Unit = {},
        navigation: (TimelineNavigationRequest) -> Unit = {},
        date: (TimelineDateTarget) -> Unit = {},
        restore: (TimelineViewportAnchor) -> Unit = {},
        anchor: (TimelineViewportAnchor) -> Unit = {},
        acknowledged: (Long) -> Unit = {},
        rejected: (Long) -> Unit = {},
    ) = TimelineCallbacks(
        onRequestAccess = request,
        onChangeAccess = change,
        onRetry = retry,
        onOpenSettings = {},
        onGridColumnsChanged = { _, _ -> TimelineGridPreferenceWriteResult.SAVED },
        onNavigationRequested = {
            navigation(it)
            date(TimelineDateTarget(it.position.epochDay))
            it
        },
        onReflowRequested = {
            restore(it.anchor)
            true
        },
        onViewportAnchorChanged = anchor,
        onPlacementAcknowledged = { id, _ -> acknowledged(id) },
        onPlacementRejected = rejected,
    )

    fun item(
        id: Long,
        ordinal: Int,
        revision: Long = REVISION,
        epochDay: Long = DEFAULT_DAY,
        startsDay: Boolean = false,
    ): TimelinePageItem {
        val kind = if (id == 7L) MediaKind.VIDEO else MediaKind.IMAGE
        val key = requireNotNull(MediaKey.create("external_primary", kind, id).getOrNull())
        val instant = LocalDate.ofEpochDay(epochDay)
            .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val tile = MediaTile(
            key = key,
            displayName = id.toString(),
            mimeType = if (kind == MediaKind.IMAGE) "image/jpeg" else "video/mp4",
            width = 10,
            height = 10,
            durationMillis = if (kind == MediaKind.VIDEO) 65_000 else 0,
            timelineInstant = instant,
            dateAdded = id,
            generationModified = 1,
            size = 1,
        )
        return TimelinePageItem(
            media = tile,
            position = TimelinePosition(tile.timelineInstant, tile.dateAdded, key),
            globalOrdinal = ordinal,
            presentationRevision = revision,
            epochDay = epochDay,
            startsEpochDay = startsDay,
        )
    }

}

internal class RecordingPrefetchLifecycle(
    private val onChanged: (PreviewViewportDemand?, Boolean) -> Unit = { _, _ -> },
    private val onDisposed: () -> Unit = {},
) : PreviewPrefetchLifecycle {
    private var initialized = false
    private var lastDemand: PreviewViewportDemand? = null
    private var lastEligible = false

    @Composable
    override fun invoke(demand: PreviewViewportDemand?, inputEligible: Boolean) {
        DisposableEffect(this) { onDispose(onDisposed) }
        SideEffect {
            if (!initialized || demand != lastDemand || inputEligible != lastEligible) {
                initialized = true
                lastDemand = demand
                lastEligible = inputEligible
                onChanged(demand, inputEligible)
            }
        }
    }
}

internal const val REVISION = 7L
internal val DEFAULT_DAY: Long = LocalDate.of(2026, 8, 30).toEpochDay()
internal val DAY_STOPS = listOf(DEFAULT_DAY - 1, DEFAULT_DAY, DEFAULT_DAY + 1)
internal val GRID = TimelineGridConfiguration(
    TimelineGridProfile.COMPACT,
    TimelineGridColumnChoice.AUTOMATIC,
)
internal val DENIED = MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED)
internal val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
internal val SELECTED = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
internal val GENERATION = TimelineGenerationIdentity(
    1L,
    TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
)
internal val EMPTY_PREVIEW = TimelinePreview { _, _, _, _, modifier -> Box(modifier) }
internal val EMPTY_PREFETCH = PreviewPrefetchLifecycle { _, _ -> }
internal val WHITE_PREVIEW = TimelinePreview { _, _, _, _, modifier ->
    Box(modifier.background(Color.White))
}
