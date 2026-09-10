package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.domain.media.TimelineDirection

internal enum class TimelineScrollInteractionMode { HANDLE, YEAR, MONTH, DAY }

internal fun resolveTimelineChronologicalStopDelta(
    direction: TimelineDirection,
    physicalStopDelta: Int,
): Int = when (direction) {
    TimelineDirection.NEWEST_FIRST -> -physicalStopDelta
    TimelineDirection.OLDEST_FIRST -> physicalStopDelta
}

internal fun resolveTimelineScrollInteractionMode(
    currentMode: TimelineScrollInteractionMode,
    inwardDistancePx: Float,
    yearStartPx: Float,
    monthStartPx: Float,
    dayStartPx: Float,
    hysteresisPx: Float,
): TimelineScrollInteractionMode {
    val distance = inwardDistancePx.coerceAtLeast(0f)
    val candidate = when {
        distance < yearStartPx -> TimelineScrollInteractionMode.HANDLE
        distance < monthStartPx -> TimelineScrollInteractionMode.YEAR
        distance < dayStartPx -> TimelineScrollInteractionMode.MONTH
        else -> TimelineScrollInteractionMode.DAY
    }
    if (candidate == currentMode) return currentMode
    val boundary = if (candidate.ordinal > currentMode.ordinal) {
        when (candidate) {
            TimelineScrollInteractionMode.YEAR -> yearStartPx
            TimelineScrollInteractionMode.MONTH -> monthStartPx
            TimelineScrollInteractionMode.DAY -> dayStartPx
            TimelineScrollInteractionMode.HANDLE -> error("Invalid inward mode")
        }
    } else {
        when (currentMode) {
            TimelineScrollInteractionMode.YEAR -> yearStartPx
            TimelineScrollInteractionMode.MONTH -> monthStartPx
            TimelineScrollInteractionMode.DAY -> dayStartPx
            TimelineScrollInteractionMode.HANDLE -> error("Invalid outward mode")
        }
    }
    return when {
        candidate.ordinal > currentMode.ordinal && distance >= boundary + hysteresisPx -> candidate
        candidate.ordinal < currentMode.ordinal && distance <= boundary - hysteresisPx -> candidate
        else -> currentMode
    }
}

private val TimelineWheelStepDistance = 24.dp
private val TimelineDateLevelsGap = 16.dp
private val TimelineYearWheelWidth = 68.dp
private val TimelineMonthWheelWidth = 84.dp
private val TimelineDayWheelWidth = 52.dp
private val TimelineLaneHysteresis = 6.dp

@Composable
internal fun TimelineScrollHandle(
    activeFraction: TimelineFractionMillionths,
    navigation: TimelineNavigation,
    bottomOverlayClearanceDp: Float,
    onPositionSelected: (TimelineNavigationPosition, Float, Float?) -> TimelineNavigationRequest?,
    modifier: Modifier = Modifier,
    navigationRequest: TimelineNavigationRequest? = null,
    onInteractionStarted: () -> Unit = {},
    onInteractionFinished: () -> Unit = {},
) {
    val direction = navigation.direction
    val density = LocalDensity.current
    val monthWidth = TimelineMonthWheelWidth + (16f * (density.fontScale - 1f).coerceAtLeast(0f)).dp
    val wheelGeometry = TimelineDateWheelGeometry(
        yearWidth = TimelineYearWheelWidth,
        monthWidth = monthWidth,
        dayWidth = TimelineDayWheelWidth,
    )
    val currentMonthWidth by rememberUpdatedState(monthWidth)
    val layoutDirection = LocalLayoutDirection.current
    val locale = LocalConfiguration.current.locales[0]
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val currentOnPositionSelected = rememberUpdatedState(onPositionSelected)
    val currentOnInteractionStarted = rememberUpdatedState(onInteractionStarted)
    val currentOnInteractionFinished = rememberUpdatedState(onInteractionFinished)
    val currentNavigation by rememberUpdatedState(navigation)
    var gestureRequest by remember(navigation.days, direction) { mutableStateOf<TimelineNavigationRequest?>(null) }
    val currentOwnerRequest by rememberUpdatedState(navigationRequest)
    val requested = gestureRequest ?: navigationRequest?.takeIf { it.status == TimelineNavigationStatus.PENDING }
    var draggedFraction by remember { mutableStateOf<Float?>(null) }
    var draggedMode by remember { mutableStateOf<TimelineScrollInteractionMode?>(null) }
    val displayedFraction = requested?.let {
        it.contentFraction ?: navigation.viewportFraction(
            it.position.globalOrdinal,
            it.position.header,
            it.position.scrollOffset.toFloat(),
        )
    } ?: activeFraction.asProgress()
    val displayedDay = navigation.indexOf(requested?.position?.epochDay ?: navigation.target(displayedFraction).epochDay)
    val displayedDate = navigation.date(displayedDay)
    val currentDisplayedFraction by rememberUpdatedState(displayedFraction)
    val thumbWidth = 32.dp
    val thumbHeight = 44.dp
    val handleDescription = stringResource(R.string.browse_timeline_scroll_handle)
    val earlierYear = stringResource(R.string.browse_timeline_earlier_year)
    val laterYear = stringResource(R.string.browse_timeline_later_year)
    val earlierMonth = stringResource(R.string.browse_timeline_earlier_month)
    val laterMonth = stringResource(R.string.browse_timeline_later_month)
    val earlierDay = stringResource(R.string.browse_timeline_earlier_day)
    val laterDay = stringResource(R.string.browse_timeline_later_day)

    LaunchedEffect(navigationRequest?.requestId, navigationRequest?.status) {
        if (gestureRequest?.requestId == navigationRequest?.requestId) gestureRequest = null
    }

    fun moveChronologically(mode: TimelineScrollInteractionMode, delta: Int): Boolean {
        val model = currentNavigation
        val from = model.indexOf(
            (gestureRequest ?: currentOwnerRequest?.takeIf { it.status == TimelineNavigationStatus.PENDING })
                ?.position?.epochDay ?: model.target(currentDisplayedFraction).epochDay,
        )
        val (next, applied) = model.move(mode, from, resolveTimelineChronologicalStopDelta(direction, delta))
        if (applied == 0) return false
        currentOnInteractionStarted.value()
        try {
            val position = model.dateTarget(next)
            return currentOnPositionSelected.value(position, model.fraction(next), null) != null
        } finally {
            currentOnInteractionFinished.value()
        }
    }

    fun movePhysically(mode: TimelineScrollInteractionMode, delta: Int): Boolean =
        moveChronologically(mode, resolveTimelineChronologicalStopDelta(direction, delta))

    BoxWithConstraints(
        modifier = modifier
            .fillMaxHeight()
            .width(
                MjSizes.minimumTouchTarget + TimelineDateLevelsGap +
                    wheelGeometry.yearWidth + wheelGeometry.monthWidth + wheelGeometry.dayWidth,
            )
            .padding(top = 8.dp, bottom = (bottomOverlayClearanceDp + 8f).dp),
    ) {
        val travel = (maxHeight - thumbHeight).coerceAtLeast(0.dp)
        val travelPx = with(density) { travel.toPx() }
        val currentRenderedTravel by rememberUpdatedState(travelPx)
        val detentPx = with(density) { 12.dp.toPx() }
        val displayedHandleFraction = draggedFraction ?: requested?.handleFraction
            ?: navigation.handleFraction(displayedFraction, travelPx, detentPx)
        val currentHandleFraction by rememberUpdatedState(displayedHandleFraction)
        val thumbOffset = travel * displayedHandleFraction
        if (draggedFraction != null) {
            val wheelHeight = minOf(maxHeight, 160.dp * maxOf(1f, density.fontScale))
            val wheelOffset = (thumbOffset + thumbHeight / 2f - wheelHeight / 2f).coerceIn(
                0.dp,
                (maxHeight - wheelHeight).coerceAtLeast(0.dp),
            )
            TimelineDateWheel(
                date = displayedDate,
                navigation = navigation,
                locale = locale,
                interactionMode = draggedMode ?: TimelineScrollInteractionMode.HANDLE,
                wheelHeight = wheelHeight,
                geometry = wheelGeometry,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .offset(x = -(MjSizes.minimumTouchTarget + TimelineDateLevelsGap), y = wheelOffset),
            )
        }

        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset(y = thumbOffset)
                .width(thumbWidth)
                .height(thumbHeight)
                .border(
                    if (focused) 2.dp else 0.dp,
                    MaterialTheme.colorScheme.onPrimaryContainer,
                    RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp),
                )
                .testTag("timeline-scroll-thumb"),
            shape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp),
            color = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
            tonalElevation = 3.dp,
            shadowElevation = 3.dp,
        ) {
            Column(
                verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                repeat(3) {
                    Box(
                        Modifier
                            .width(10.dp)
                            .height(2.dp)
                            .background(
                                MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.55f),
                                CircleShape,
                            ),
                    )
                }
            }
        }
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .fillMaxHeight()
                .width(MjSizes.minimumTouchTarget)
                .testTag("timeline-scroll-handle")
                .systemGestureExclusion { coordinates ->
                    val height = with(density) { MjSizes.minimumTouchTarget.toPx() }
                    val top = ((coordinates.size.height - with(density) { thumbHeight.toPx() }) * displayedHandleFraction)
                        .coerceIn(0f, (coordinates.size.height - height).coerceAtLeast(0f))
                    androidx.compose.ui.geometry.Rect(0f, top, coordinates.size.width.toFloat(), top + height)
                }
                .semantics {
                    contentDescription = handleDescription
                    stateDescription = formatTimelineDate(displayedDate, locale, "MMM d yyyy")
                    progressBarRangeInfo = ProgressBarRangeInfo(displayedFraction, 0f..1f)
                    setProgress { progress ->
                        if (!progress.isFinite()) return@setProgress false
                        currentOnInteractionStarted.value()
                        try {
                            val contentFraction = progress.coerceIn(0f, 1f)
                            currentOnPositionSelected.value(
                                currentNavigation.target(contentFraction),
                                contentFraction,
                                null,
                            ) != null
                        } finally {
                            currentOnInteractionFinished.value()
                        }
                    }
                    customActions = listOf(
                        CustomAccessibilityAction(earlierYear) {
                            moveChronologically(TimelineScrollInteractionMode.YEAR, -1)
                        },
                        CustomAccessibilityAction(laterYear) {
                            moveChronologically(TimelineScrollInteractionMode.YEAR, 1)
                        },
                        CustomAccessibilityAction(earlierMonth) {
                            moveChronologically(TimelineScrollInteractionMode.MONTH, -1)
                        },
                        CustomAccessibilityAction(laterMonth) {
                            moveChronologically(TimelineScrollInteractionMode.MONTH, 1)
                        },
                        CustomAccessibilityAction(earlierDay) {
                            moveChronologically(TimelineScrollInteractionMode.DAY, -1)
                        },
                        CustomAccessibilityAction(laterDay) {
                            moveChronologically(TimelineScrollInteractionMode.DAY, 1)
                        },
                    )
                }
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) false else when {
                        event.key == Key.DirectionUp -> movePhysically(TimelineScrollInteractionMode.DAY, -1)
                        event.key == Key.DirectionDown -> movePhysically(TimelineScrollInteractionMode.DAY, 1)
                        event.key == Key.PageUp && event.isCtrlPressed ->
                            movePhysically(TimelineScrollInteractionMode.YEAR, -1)
                        event.key == Key.PageDown && event.isCtrlPressed ->
                            movePhysically(TimelineScrollInteractionMode.YEAR, 1)
                        event.key == Key.PageUp -> movePhysically(TimelineScrollInteractionMode.MONTH, -1)
                        event.key == Key.PageDown -> movePhysically(TimelineScrollInteractionMode.MONTH, 1)
                        else -> false
                    }
                }
                .focusable(interactionSource = interactionSource)
                .pointerInput(layoutDirection, direction) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        val thumbWidthPx = thumbWidth.toPx()
                        val thumbHeightPx = thumbHeight.toPx()
                        val renderedTravelPx = currentRenderedTravel.coerceAtLeast(1f)
                        val startingFraction = currentHandleFraction
                        val thumbTopPx = renderedTravelPx * startingFraction
                        val thumbStartPx = when (layoutDirection) {
                            LayoutDirection.Ltr -> size.width - thumbWidthPx
                            LayoutDirection.Rtl -> 0f
                        }
                        val grabbedThumb = down.position.x in thumbStartPx..(thumbStartPx + thumbWidthPx) &&
                            down.position.y in thumbTopPx..(thumbTopPx + thumbHeightPx)
                        val grabOffsetPx = if (grabbedThumb) down.position.y - thumbTopPx else thumbHeightPx / 2f
                        val yearStart = TimelineDateLevelsGap.toPx()
                        val monthStart = yearStart + TimelineYearWheelWidth.toPx()
                        val dayStart = monthStart + currentMonthWidth.toPx()
                        val hysteresis = TimelineLaneHysteresis.toPx()
                        val stepDistance = TimelineWheelStepDistance.toPx()
                        var mode = TimelineScrollInteractionMode.HANDLE
                        var remainder = 0f
                        var previousY = down.position.y

                        fun selectHandle(pointerY: Float, force: Boolean = false) {
                            val progress = ((pointerY - grabOffsetPx) / renderedTravelPx).coerceIn(0f, 1f)
                            if (force || progress != draggedFraction) {
                                val model = currentNavigation
                                val contentFraction = model.contentFraction(progress, renderedTravelPx, 12.dp.toPx())
                                val accepted = currentOnPositionSelected.value(
                                    model.target(contentFraction),
                                    contentFraction,
                                    progress,
                                )
                                if (accepted != null) {
                                    draggedMode = TimelineScrollInteractionMode.HANDLE
                                    draggedFraction = progress
                                    gestureRequest = accepted
                                }
                            }
                        }

                        try {
                            currentOnInteractionStarted.value()
                            if (grabbedThumb) {
                                draggedFraction = startingFraction
                                draggedMode = TimelineScrollInteractionMode.HANDLE
                            } else {
                                selectHandle(down.position.y)
                            }
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                change.consume()
                                val deltaY = change.position.y - previousY
                                previousY = change.position.y
                                val inward = when (layoutDirection) {
                                    LayoutDirection.Ltr -> -change.position.x
                                    LayoutDirection.Rtl -> change.position.x - size.width
                                }.coerceAtLeast(0f)
                                val nextMode = resolveTimelineScrollInteractionMode(
                                    mode,
                                    inward,
                                    yearStart,
                                    monthStart,
                                    dayStart,
                                    hysteresis,
                                )
                                if (nextMode != mode) {
                                    mode = nextMode
                                    remainder = 0f
                                    if (mode == TimelineScrollInteractionMode.HANDLE) {
                                        selectHandle(change.position.y, force = true)
                                    } else {
                                        draggedMode = mode
                                    }
                                } else if (mode == TimelineScrollInteractionMode.HANDLE) {
                                    selectHandle(change.position.y)
                                } else {
                                    remainder += deltaY
                                    val physicalStops = (remainder / stepDistance).toInt()
                                    if (physicalStops != 0) {
                                        val model = currentNavigation
                                        val from = model.indexOf(
                                            (gestureRequest ?: currentOwnerRequest?.takeIf {
                                                it.status == TimelineNavigationStatus.PENDING
                                            })?.position?.epochDay ?: model.target(currentDisplayedFraction).epochDay,
                                        )
                                        val (next, applied) = model.move(mode, from, physicalStops)
                                        if (applied != 0) {
                                            currentOnPositionSelected.value(
                                                model.dateTarget(next),
                                                model.fraction(next),
                                                null,
                                            )?.let { gestureRequest = it }
                                        }
                                        remainder = if (applied == physicalStops) {
                                            remainder - physicalStops * stepDistance
                                        } else {
                                            0f
                                        }
                                    }
                                }
                            }
                        } finally {
                            draggedFraction = null
                            draggedMode = null
                            currentOnInteractionFinished.value()
                        }
                    }
                },
        )
    }
}
