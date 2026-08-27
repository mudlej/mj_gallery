package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import kotlin.math.floor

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
    val gap = 4f
    val requested = configuration.choice.columns ?: maxOf(
        3,
        floor((availableWidthDp + gap) / (112f + gap)).toInt(),
    )
    val maximumSafe = maxOf(
        1,
        floor((availableWidthDp + gap) / (48f + gap)).toInt(),
    )
    return minOf(requested, configuration.profile.maximumColumns, maximumSafe)
}

sealed interface TimelineScreenState {
    data object Bootstrapping : TimelineScreenState
    data class PermissionRequired(val scope: MediaAccessScope) : TimelineScreenState
    data class Content(
        val scope: MediaAccessScope,
        val refreshFailed: Boolean = false,
    ) : TimelineScreenState

    data class Empty(val reason: TimelineEmptyReason, val scope: MediaAccessScope) : TimelineScreenState
    data object Unavailable : TimelineScreenState
}

data class TimelineCallbacks(
    val onRequestAccess: () -> Unit,
    val onChangeAccess: () -> Unit,
    val onRetry: () -> Unit,
    val onOpenSettings: () -> Unit,
    val onGridColumnsChanged: (TimelineGridProfile, TimelineGridColumnChoice) -> Unit,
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
