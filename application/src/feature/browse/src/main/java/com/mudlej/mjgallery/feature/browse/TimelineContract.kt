package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineIndex
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import kotlin.math.floor
internal const val TIMELINE_GRID_HORIZONTAL_PADDING_DP = 4f
internal const val TIMELINE_GRID_ITEM_GAP_DP = 4f
internal const val TIMELINE_GRID_AUTOMATIC_TARGET_EDGE_DP = 112f
internal const val TIMELINE_GRID_SAFE_EDGE_DP = 48f


enum class TimelineEmptyReason { NO_ACCESSIBLE_MEDIA, SELECTED_SET_EMPTY }

@Immutable
data class TimelineGridConfiguration(
    val profile: TimelineGridProfile,
    val choice: TimelineGridColumnChoice,
) {
    init {
        require(choice.isValidFor(profile))
    }
}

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
    )
    return minOf(
        requested,
        resolveTimelineMaximumColumnCount(availableWidthDp, configuration.profile),
    )
}

internal fun resolveTimelineMaximumColumnCount(
    availableWidthDp: Float,
    profile: TimelineGridProfile,
): Int {
    require(availableWidthDp.isFinite() && availableWidthDp >= 0f)
    return minOf(
        profile.maximumColumns,
        fitTimelineColumns(
            availableWidthDp = availableWidthDp,
            targetEdgeDp = TIMELINE_GRID_SAFE_EDGE_DP,
        ),
    )
}

private fun fitTimelineColumns(
    availableWidthDp: Float,
    targetEdgeDp: Float,
): Int {
    val contentWidth = maxOf(
        0f,
        availableWidthDp - 2f * TIMELINE_GRID_HORIZONTAL_PADDING_DP,
    )
    return maxOf(
        1,
        floor(
            (contentWidth + TIMELINE_GRID_ITEM_GAP_DP) /
                (targetEdgeDp + TIMELINE_GRID_ITEM_GAP_DP),
        ).toInt(),
    )
}

sealed interface TimelineScreenState {
    data object Bootstrapping : TimelineScreenState
    data class PermissionRequired(val scope: MediaAccessScope) : TimelineScreenState
    data class Content(
        val scope: MediaAccessScope,
        val timelineIndex: TimelineIndex,
        val refreshFailed: Boolean = false,
    ) : TimelineScreenState

    data class Empty(val reason: TimelineEmptyReason, val scope: MediaAccessScope) : TimelineScreenState
    data object Unavailable : TimelineScreenState
}
enum class TimelineGridPreferenceWriteResult { SAVED, FAILED }


data class TimelineCallbacks(
    val onRequestAccess: () -> Unit,
    val onChangeAccess: () -> Unit,
    val onRetry: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onGridColumnsChanged:
        suspend (TimelineGridProfile, TimelineGridColumnChoice) -> TimelineGridPreferenceWriteResult,
)

fun interface TimelinePreview {
    @Composable
    operator fun invoke(
        tile: MediaTile,
        contentDescription: String,
        failureDescription: String,
        modifier: Modifier,
    )
}
