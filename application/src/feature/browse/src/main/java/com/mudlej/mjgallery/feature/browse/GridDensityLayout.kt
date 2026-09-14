package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import kotlinx.coroutines.launch

internal data class GridDensityLayout(
    val columns: Int,
    val inputModifier: Modifier,
)

internal data class GridDensityAnchor(
    val key: String,
    val index: Int,
    val pixelOffset: Int,
)

private class GridDensitySession {
    var provisionalColumns by mutableStateOf<Int?>(null)
    var generation by mutableLongStateOf(0L)
    var reflowRequest by mutableStateOf<GridReflowRequest?>(null)
}

private data class GridReflowRequest(
    val generation: Long,
    val anchor: GridDensityAnchor,
)

@Composable
internal fun rememberGridDensityLayout(
    configuration: TimelineGridConfiguration,
    contentGeneration: Any,
    availableWidthDp: Float,
    anchorAt: (Offset) -> GridDensityAnchor?,
    gestureAllowed: () -> Boolean,
    onReflow: suspend (GridDensityAnchor) -> Unit,
    onPersist: suspend (
        profile: TimelineGridProfile,
        choice: TimelineGridColumnChoice,
    ) -> TimelineGridPreferenceWriteResult,
): GridDensityLayout {
    val session = remember(configuration.profile, contentGeneration) { GridDensitySession() }
    val scope = rememberCoroutineScope()
    val maximum = resolveTimelineMaximumColumnCount(availableWidthDp, configuration.profile)
    val configured = resolveTimelineColumnCount(availableWidthDp, configuration)
    val columns = session.provisionalColumns?.coerceAtMost(maximum) ?: configured
    val currentSession = rememberUpdatedState(session)
    val currentConfiguration = rememberUpdatedState(configuration)
    val currentColumns = rememberUpdatedState(columns)
    val currentMaximum = rememberUpdatedState(maximum)
    val currentAnchorAt = rememberUpdatedState(anchorAt)
    val currentGestureAllowed = rememberUpdatedState(gestureAllowed)
    val currentPersist = rememberUpdatedState(onPersist)

    LaunchedEffect(configuration) {
        if (configuration.choice.columns == session.provisionalColumns) {
            session.provisionalColumns = null
        }
    }
    LaunchedEffect(session.reflowRequest) {
        val request = session.reflowRequest ?: return@LaunchedEffect
        onReflow(request.anchor)
        if (session.reflowRequest === request) session.reflowRequest = null
    }
    val input = Modifier.pointerInput(session) {
        detectDiscreteGridZoom(
            profileAtStart = { currentConfiguration.value.profile },
            renderedColumns = { currentColumns.value },
            maximumColumns = { currentMaximum.value },
            anchorAt = { currentAnchorAt.value(it) },
            gestureAllowed = { currentGestureAllowed.value() },
            onStep = { steppedColumns, anchor ->
                session.provisionalColumns = steppedColumns
                val generation = ++session.generation
                if (anchor != null) session.reflowRequest = GridReflowRequest(generation, anchor)
                generation
            },
            onFinished = { profile, finalColumns, anchor, finishedGeneration ->
                scope.launch {
                    val choice = TimelineGridColumnChoice.fixed(finalColumns)
                        ?: return@launch
                    val result = currentPersist.value(profile, choice)
                    if (currentSession.value !== session || session.generation != finishedGeneration) {
                        return@launch
                    }
                    if (result == TimelineGridPreferenceWriteResult.FAILED) {
                        session.provisionalColumns = null
                        if (anchor != null) {
                            session.reflowRequest = GridReflowRequest(finishedGeneration, anchor)
                        }
                    }
                }
            },
        )
    }
    return GridDensityLayout(columns, input)
}
