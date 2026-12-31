package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.paging.PagingData
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.preferences.GRID_SAFE_EDGE_DP
import com.mudlej.mjgallery.preferences.MEDIA_GRID_GAP_DP
import com.mudlej.mjgallery.preferences.MEDIA_GRID_PADDING_DP
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import com.mudlej.mjgallery.preferences.fittingGridColumns
import java.time.LocalDate
import kotlinx.coroutines.flow.Flow
internal const val TIMELINE_GRID_HORIZONTAL_PADDING_DP = MEDIA_GRID_PADDING_DP
internal const val TIMELINE_GRID_ITEM_GAP_DP = MEDIA_GRID_GAP_DP
internal const val TIMELINE_GRID_AUTOMATIC_TARGET_EDGE_DP = 112f
internal const val TIMELINE_GRID_SAFE_EDGE_DP = GRID_SAFE_EDGE_DP
internal const val TIMELINE_NOT_READY_GRACE_MILLIS = 30_000L


enum class TimelineEmptyReason { NO_ACCESSIBLE_MEDIA, SELECTED_SET_EMPTY }

@JvmInline
value class TimelineFractionMillionths(val value: Int) {
    init {
        require(value in 0..MAX_VALUE)
    }

    fun asProgress(): Float = value.toFloat() / MAX_VALUE

    companion object {
        const val MAX_VALUE = 1_000_000
    }
}

@JvmInline
value class TimelineDateTarget(val epochDay: Long) {
    init {
        LocalDate.ofEpochDay(epochDay)
    }
}

@Immutable
data class TimelineViewportAnchor(
    val position: TimelinePosition,
    val presentationRevision: Long,
    val pixelOffset: Int,
    val generationIdentity: TimelineGenerationIdentity,
    val globalOrdinal: Int? = null,
) {
    init {
        require(presentationRevision >= 0L)
        require(globalOrdinal == null || globalOrdinal >= 0)
    }
}

@Immutable
data class TimelineReflowTarget(
    val anchor: TimelineViewportAnchor,
    val globalOrdinal: Int,
) {
    init {
        require(globalOrdinal >= 0)
    }
}

@Immutable
data class TimelineGenerationIdentity(
    val generationId: Long,
    val query: TimelineQuery,
) {
    init {
        require(generationId > 0L)
    }
}

@Immutable
internal data class TimelineCollectionIdentity(
    val attachmentId: Long,
    val generationIdentity: TimelineGenerationIdentity,
) {
    init {
        require(attachmentId > 0L)
    }
}

@Immutable
data class TimelinePagingItem(
    val generationIdentity: TimelineGenerationIdentity,
    val item: TimelinePageItem,
)

@Immutable
data class TimelinePlacementTarget(
    val position: TimelinePosition,
    val globalOrdinal: Int,
    val presentationRevision: Long,
) {
    init {
        require(globalOrdinal >= 0)
        require(presentationRevision >= 0L)
    }
}

@Immutable
data class TimelineSettledPlacement(
    val placementId: Long,
    val position: TimelinePlacementTarget,
    val pixelOffset: Int,
    val navigationRequestId: Long? = null,
    val header: Boolean = false,
    val viewerReturn: Boolean = false,
    val previousViewport: TimelineViewportAnchor? = null,
) {
    init {
        require(placementId > 0L)
    }
}

@Immutable
data class TimelineGridConfiguration(
    val profile: TimelineGridProfile,
    val choice: TimelineGridColumnChoice,
    val maximumColumns: Int = profile.maximumColumns,
) {
    init {
        require((choice.columns ?: 0) <= maximumColumns)
    }
}

internal fun albumContentGridConfiguration(profile: TimelineGridProfile, choice: TimelineGridColumnChoice) =
    TimelineGridConfiguration(profile, choice, MediaGridDensity.TEN.columns!!)

@Immutable
data class MediaGridConfiguration(val density: MediaGridDensity)

fun resolveTimelineColumnCount(
    availableWidthDp: Float,
    configuration: TimelineGridConfiguration,
): Int {
    require(availableWidthDp.isFinite() && availableWidthDp >= 0f)
    val requested = configuration.choice.columns ?: maxOf(
        3,
        fitTimelineColumns(
            availableWidthDp = availableWidthDp,
            targetEdgeDp = TIMELINE_GRID_AUTOMATIC_TARGET_EDGE_DP,
        ),
    ).coerceAtMost(configuration.profile.maximumColumns)
    return minOf(
        requested,
        resolveTimelineMaximumColumnCount(availableWidthDp, configuration),
    )
}

fun resolveMediaGridColumnCount(
    availableWidthDp: Float,
    configuration: MediaGridConfiguration,
    horizontalPaddingDp: Float = TIMELINE_GRID_HORIZONTAL_PADDING_DP,
    itemGapDp: Float = TIMELINE_GRID_ITEM_GAP_DP,
): Int {
    require(availableWidthDp.isFinite() && availableWidthDp >= 0f)
    val requested = configuration.density.columns ?: maxOf(
        3,
        fitTimelineColumns(availableWidthDp, TIMELINE_GRID_AUTOMATIC_TARGET_EDGE_DP, horizontalPaddingDp, itemGapDp),
    )
    return minOf(
        requested,
        fitTimelineColumns(availableWidthDp, TIMELINE_GRID_SAFE_EDGE_DP, horizontalPaddingDp, itemGapDp),
        MediaGridDensity.TEN.columns!!,
    )
}

internal fun resolveTimelineTileEdgePx(
    availableWidthPx: Int,
    columns: Int,
    horizontalPaddingPx: Int,
    itemGapPx: Int,
): Int {
    require(availableWidthPx >= 0)
    require(columns > 0)
    require(horizontalPaddingPx >= 0)
    require(itemGapPx >= 0)
    val cellsWidth = (
        availableWidthPx.toLong() - 2L * horizontalPaddingPx -
            (columns - 1L) * itemGapPx
        ).coerceAtLeast(1L)
    return ((cellsWidth + columns - 1L) / columns)
        .coerceAtMost(Int.MAX_VALUE.toLong())
        .toInt()
}

internal fun resolveTimelineMaximumColumnCount(
    availableWidthDp: Float,
    configuration: TimelineGridConfiguration,
): Int {
    require(availableWidthDp.isFinite() && availableWidthDp >= 0f)
    return minOf(
        configuration.maximumColumns,
        fitTimelineColumns(
            availableWidthDp = availableWidthDp,
            targetEdgeDp = TIMELINE_GRID_SAFE_EDGE_DP,
        ),
    )
}

private fun fitTimelineColumns(
    availableWidthDp: Float,
    targetEdgeDp: Float,
    horizontalPaddingDp: Float = TIMELINE_GRID_HORIZONTAL_PADDING_DP,
    itemGapDp: Float = TIMELINE_GRID_ITEM_GAP_DP,
): Int {
    require(horizontalPaddingDp.isFinite() && horizontalPaddingDp >= 0f)
    require(itemGapDp.isFinite() && itemGapDp >= 0f)
    return fittingGridColumns(availableWidthDp, targetEdgeDp, horizontalPaddingDp, itemGapDp)
}

sealed interface TimelineScreenState {
    data object Bootstrapping : TimelineScreenState
    data object Loading : TimelineScreenState
    data object Opening : TimelineScreenState
    data class PermissionRequired(val scope: MediaAccessScope) : TimelineScreenState
    data class Content(
        val scope: MediaAccessScope,
        val itemCount: Int,
        val presentationRevision: Long,
        val generationIdentity: TimelineGenerationIdentity,
        val settledPlacement: TimelineSettledPlacement?,
        val refreshFailed: Boolean = false,
        val navigationIndex: TimelineDayIndex? = null,
        val navigationUnavailable: Boolean = false,
        val navigationFailed: Boolean = false,
        val navigationRequest: TimelineNavigationRequest? = null,
        val acceptedRequestCursor: Long = 0L,
        val refreshing: Boolean = false,
        val initialItems: List<TimelinePagingItem> = emptyList(),
        val visibility: LibraryVisibility? = null,
        val contentOutdated: Boolean = false,
        val libraryItemCount: Int = itemCount,
    ) : TimelineScreenState {
        init {
            require(itemCount > 0)
            require(presentationRevision >= 0L)
            require(acceptedRequestCursor >= 0L)
            require(navigationIndex == null || (
                navigationIndex.presentationRevision == presentationRevision &&
                    navigationIndex.timeZoneId == generationIdentity.query.dayZoneId &&
                    navigationIndex.itemCount == itemCount
                ))
            require(
                settledPlacement == null ||
                    settledPlacement.position.presentationRevision == presentationRevision,
            )
        }
    }

    data class Empty(val reason: TimelineEmptyReason, val scope: MediaAccessScope) : TimelineScreenState
    data object Unavailable : TimelineScreenState
}

internal data class TimelineUiPresentation(
    val state: TimelineScreenState,
    val pages: Flow<PagingData<TimelinePagingItem>>,
    val generationId: Long,
)

internal data class TimelineRouteAttachment(
    val attachmentId: Long,
    val waitForGenerationAfter: Long? = null,
) {
    init {
        require(attachmentId > 0L)
        require(waitForGenerationAfter == null || waitForGenerationAfter >= 0L)
    }
}

enum class TimelineGridPreferenceWriteResult { SAVED, FAILED }


data class TimelineCallbacks(
    val onRequestAccess: () -> Unit,
    val onChangeAccess: () -> Unit,
    val onRetry: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onGridColumnsChanged:
        suspend (TimelineGridProfile, TimelineGridColumnChoice) -> TimelineGridPreferenceWriteResult,
    val onReflowRequested: (TimelineReflowTarget) -> Boolean,
    val onViewportAnchorChanged: (TimelineViewportAnchor) -> Unit,
    val onPlacementAcknowledged: (Long, TimelineViewportAnchor) -> Unit,
    val onPlacementRejected: (Long) -> Unit,
    val onNavigationRequested: (TimelineNavigationRequest) -> TimelineNavigationRequest?,
    val onLocalNavigationPlaced: (Long, TimelineViewportAnchor) -> Unit = { _, _ -> },
    val onViewportDemand: (Int, TimelineGenerationIdentity, Long, IntRange?) -> Unit = { _, _, _, _ -> },
    val onScrollStarted: () -> Unit = {},
    val onViewerReturnViewportPlaced: (TimelineViewportAnchor) -> Unit = {},
    val visibleMedia: TimelineVisibleMedia? = null,
)


fun interface TimelinePreview {
    val ownsSemantics: Boolean get() = false
    @Composable
    operator fun invoke(
        tile: MediaTile,
        contentDescription: String,
        failureDescription: String,
        settledTileEdgePx: Int,
        modifier: Modifier,
    )
}
