package com.mudlej.mjgallery.feature.browse

import android.os.SystemClock
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.LocalHorizontalNavigationGesture
import com.mudlej.mjgallery.design.excludeHorizontalNavigation
import kotlin.math.roundToInt

internal enum class TimelineScrollInteractionMode { HANDLE, YEAR, MONTH, DAY }

@Composable
internal fun TimelineScrollHandle(
    activeFraction: TimelineFractionMillionths,
    navigation: TimelineNavigation,
    bottomOverlayClearanceDp: Float,
    onPositionSelected: (TimelineNavigationPosition, Float, Float?) -> TimelineNavigationRequest?,
    modifier: Modifier = Modifier,
    navigationRequest: TimelineNavigationRequest? = null,
    viewportInputEpoch: Long = 0L,
    onInteractionStarted: () -> Unit = {},
    onInteractionFinished: () -> Unit = {},
    viewportFraction: () -> Float = { activeFraction.asProgress() },
    activeDay: Int = -1,
) {
    val direction = navigation.direction
    val density = LocalDensity.current
    val navigationGesture = LocalHorizontalNavigationGesture.current
    val monthWidth = TimelineMonthWheelWidth + (16f * (density.fontScale - 1f).coerceAtLeast(0f)).dp
    val wheelGeometry = TimelineDateWheelGeometry(
        yearWidth = TimelineYearWheelWidth,
        monthWidth = monthWidth,
        dayWidth = TimelineDayWheelWidth,
    )
    val wheelHitTargets = remember { TimelineDateWheelHitTargets() }
    val thumbTarget = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val locale = LocalConfiguration.current.locales[0]
    val inputModeManager = LocalInputModeManager.current
    val interactionSource = remember { MutableInteractionSource() }
    val focused by interactionSource.collectIsFocusedAsState()
    val handleFocusRequester = remember { FocusRequester() }
    val currentOnPositionSelected = rememberUpdatedState(onPositionSelected)
    val currentOnInteractionStarted = rememberUpdatedState(onInteractionStarted)
    val currentOnInteractionFinished = rememberUpdatedState(onInteractionFinished)
    val currentNavigation by rememberUpdatedState(navigation)
    val currentViewportFraction by rememberUpdatedState(viewportFraction)
    var gestureRequest by remember(navigation.days, direction) { mutableStateOf<TimelineNavigationRequest?>(null) }
    var pinnedSelection by remember(navigation.days, direction) { mutableStateOf<TimelineNavigationRequest?>(null) }
    var restoredSelection by remember(navigation.days, direction) { mutableStateOf<TimelineNavigationRequest?>(null) }
    var restoredEpochDay by remember(navigation.days, direction) { mutableStateOf<Long?>(null) }
    var activeFractionAtDismiss by remember { mutableStateOf<Float?>(null) }
    val currentOwnerRequest by rememberUpdatedState(navigationRequest)
    var draggedFraction by remember { mutableStateOf<Float?>(null) }
    var draggedMode by remember { mutableStateOf<TimelineScrollInteractionMode?>(null) }
    var pinned by rememberSaveable { mutableStateOf(false) }
    var pinnedWheelOffsetDp by rememberSaveable { mutableStateOf(0f) }
    var pinnedEpochDay by rememberSaveable { mutableStateOf<Long?>(null) }
    var pinnedModeOrdinal by rememberSaveable { mutableStateOf(TimelineScrollInteractionMode.HANDLE.ordinal) }
    var handleGestureActive by remember { mutableStateOf(false) }
    var pressedThumbFraction by remember { mutableStateOf<Float?>(null) }
    var restoreHandleFocus by remember { mutableStateOf(false) }
    val validPinnedDay = pinnedEpochDay?.let(navigation::indexOf)?.takeIf { it >= 0 }
    val validRestoredDay = restoredEpochDay?.let(navigation::indexOf)?.takeIf { it >= 0 }

    fun retainAccepted(request: TimelineNavigationRequest?): Boolean {
        val accepted = request ?: return false
        val latestId = listOfNotNull(gestureRequest, pinnedSelection, restoredSelection, currentOwnerRequest)
            .maxOfOrNull(TimelineNavigationRequest::requestId) ?: 0L
        if (accepted.requestId < latestId) return false
        gestureRequest = accepted
        if (restoredSelection == null || accepted.requestId > requireNotNull(restoredSelection).requestId) {
            restoredSelection = null
            restoredEpochDay = null
            activeFractionAtDismiss = null
        }
        if (pinned) {
            pinnedSelection = accepted
            pinnedEpochDay = accepted.position.epochDay
        }
        return true
    }
    val requested = listOfNotNull(
        pinnedSelection?.takeIf { pinned },
        restoredSelection?.takeIf { !pinned },
        gestureRequest,
        navigationRequest?.takeUnless { it.status == TimelineNavigationStatus.PLACED },
    ).maxByOrNull(TimelineNavigationRequest::requestId)
    val exactDisplayedDay = requested?.position?.epochDay?.let(navigation::indexOf)?.takeIf { it >= 0 }
        ?: if (pinned) validPinnedDay else validRestoredDay
    val displayedFraction = requested?.let {
        it.contentFraction ?: navigation.viewportFraction(
            it.position.globalOrdinal,
            it.position.header,
            it.position.scrollOffset.toFloat(),
        )
    } ?: exactDisplayedDay?.let(navigation::fraction)
        ?: activeFraction.asProgress()
    val displayedDay = exactDisplayedDay ?: activeDay.takeIf { requested == null && it in 0 until navigation.days.size }
        ?: navigation.indexOf(navigation.target(displayedFraction).epochDay)
    val displayedDate = navigation.date(displayedDay)
    val currentDisplayedFraction by rememberUpdatedState(displayedFraction)
    val currentDisplayedEpochDay by rememberUpdatedState(navigation.epochDay(displayedDay))
    val thumbWidth = 32.dp
    val thumbHeight = 44.dp
    val handleDescription = stringResource(if (navigation.grouped) R.string.browse_timeline_scroll_handle else R.string.browse_scroll_handle)
    val earlierYear = stringResource(R.string.browse_timeline_earlier_year)
    val laterYear = stringResource(R.string.browse_timeline_later_year)
    val earlierMonth = stringResource(R.string.browse_timeline_earlier_month)
    val laterMonth = stringResource(R.string.browse_timeline_later_month)
    val earlierDay = stringResource(R.string.browse_timeline_earlier_day)
    val laterDay = stringResource(R.string.browse_timeline_later_day)
    val dismissWheels = stringResource(R.string.browse_timeline_dismiss_date_wheels)

    LaunchedEffect(navigationRequest?.requestId, navigationRequest?.status) {
        if (gestureRequest?.requestId == navigationRequest?.requestId) gestureRequest = null
    }
    LaunchedEffect(activeFraction, pinned) {
        val dismissedAt = activeFractionAtDismiss ?: return@LaunchedEffect
        if (!pinned && activeFraction.asProgress() != dismissedAt) {
            restoredSelection = null
            restoredEpochDay = null
            activeFractionAtDismiss = null
        }
    }
    LaunchedEffect(viewportInputEpoch) {
        if (viewportInputEpoch == 0L) return@LaunchedEffect
        pinnedSelection = null
        pinnedEpochDay = null
        restoredSelection = null
        restoredEpochDay = null
        activeFractionAtDismiss = null
        gestureRequest = null
    }
    LaunchedEffect(pinned, restoreHandleFocus) {
        if (!pinned && restoreHandleFocus) {
            handleFocusRequester.requestFocus()
            restoreHandleFocus = false
        }
    }

    fun dismissPinned(shouldRestoreFocus: Boolean) {
        if (!pinned) return
        restoredSelection = pinnedSelection
        restoredEpochDay = pinnedEpochDay
        activeFractionAtDismiss = activeFraction.asProgress()
        pinnedSelection = null
        pinnedEpochDay = null
        pinned = false
        draggedMode = null
        pinnedModeOrdinal = TimelineScrollInteractionMode.HANDLE.ordinal
        restoreHandleFocus = shouldRestoreFocus
    }

    BackHandler(enabled = pinned) { dismissPinned(true) }
    LaunchedEffect(navigation.grouped) { if (!navigation.grouped) dismissPinned(false) }

    fun selectPhysicalStops(mode: TimelineScrollInteractionMode, physicalStops: Int): Int {
        val model = currentNavigation
        val exactDay = listOfNotNull(
            gestureRequest,
            pinnedSelection,
            restoredSelection,
            currentOwnerRequest?.takeUnless { it.status == TimelineNavigationStatus.PLACED },
        ).filter { model.indexOf(it.position.epochDay) >= 0 }
            .maxByOrNull(TimelineNavigationRequest::requestId)?.position?.epochDay
            ?: pinnedEpochDay?.takeIf { model.indexOf(it) >= 0 }
            ?: restoredEpochDay?.takeIf { model.indexOf(it) >= 0 }
        val from = model.indexOf(
            exactDay ?: currentDisplayedEpochDay,
        )
        val (next, applied) = model.move(mode, from, physicalStops)
        if (applied == 0) return 0
        val position = model.dateTarget(next)
        if (!retainAccepted(currentOnPositionSelected.value(position, model.fraction(next), null))) return 0
        return applied
    }

    fun moveChronologically(mode: TimelineScrollInteractionMode, delta: Int): Boolean {
        currentOnInteractionStarted.value()
        return try {
            selectPhysicalStops(mode, resolveTimelineChronologicalStopDelta(direction, delta)) != 0
        } finally {
            currentOnInteractionFinished.value()
        }
    }

    fun movePhysically(mode: TimelineScrollInteractionMode, delta: Int): Boolean {
        currentOnInteractionStarted.value()
        return try {
            selectPhysicalStops(mode, delta) != 0
        } finally {
            currentOnInteractionFinished.value()
        }
    }

    fun moveFraction(delta: Float): Boolean {
        val fraction = (currentDisplayedFraction + delta).coerceIn(0f, 1f)
        if (fraction == currentDisplayedFraction) return false
        currentOnInteractionStarted.value()
        return try {
            retainAccepted(currentOnPositionSelected.value(currentNavigation.target(fraction), fraction, null))
        } finally {
            currentOnInteractionFinished.value()
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .onPreviewKeyEvent { event ->
                if (pinned && event.type == KeyEventType.KeyDown && event.key == Key.Escape) {
                    dismissPinned(true)
                    true
                } else {
                    false
                }
            }
            .fillMaxHeight()
            .width(
                MjSizes.minimumTouchTarget * 2 + TimelineDateLevelsGap + 4.dp +
                    wheelGeometry.yearWidth + wheelGeometry.monthWidth + wheelGeometry.dayWidth,
            )
            .padding(top = 8.dp, bottom = (bottomOverlayClearanceDp + 8f).dp),
    ) {
        val levelsGap = (maxWidth - MjSizes.minimumTouchTarget * 2 - 4.dp -
            wheelGeometry.yearWidth - wheelGeometry.monthWidth - wheelGeometry.dayWidth)
            .coerceIn(0.dp, TimelineDateLevelsGap)
        val travel = (maxHeight - thumbHeight).coerceAtLeast(0.dp)
        val travelPx = with(density) { travel.toPx() }
        val currentRenderedTravel by rememberUpdatedState(travelPx)
        val displayedHandleFraction = draggedFraction ?: displayedFraction
        val thumbOffset = travel * displayedHandleFraction
        val wheelHeight = minOf(maxHeight, 160.dp * maxOf(1f, density.fontScale))
        val movingWheelOffset = (thumbOffset + thumbHeight / 2f - wheelHeight / 2f).coerceIn(
            0.dp,
            (maxHeight - wheelHeight).coerceAtLeast(0.dp),
        )
        val pinnedWheelOffset = pinnedWheelOffsetDp.dp.coerceIn(
            0.dp,
            (maxHeight - wheelHeight).coerceAtLeast(0.dp),
        )
        val wheelOffset = if (pinned) pinnedWheelOffset else movingWheelOffset
        val currentMovingWheelTopPx by rememberUpdatedState(with(density) { movingWheelOffset.toPx() })
        if (navigation.grouped && (draggedFraction != null || pinned)) {
            TimelineDateWheel(
                date = displayedDate,
                navigation = navigation,
                locale = locale,
                interactionMode = draggedMode ?: TimelineScrollInteractionMode.entries
                    .getOrElse(pinnedModeOrdinal) { TimelineScrollInteractionMode.HANDLE },
                wheelHeight = wheelHeight,
                geometry = wheelGeometry,
                hitTargets = wheelHitTargets,
                onInteractionModeChanged = {
                    draggedMode = it
                    if (pinned) pinnedModeOrdinal = it.ordinal
                },
                onPhysicalStops = ::selectPhysicalStops,
                onMoveChronologically = ::moveChronologically,
                onMovePhysically = ::movePhysically,
                onInteractionStarted = { currentOnInteractionStarted.value() },
                onInteractionFinished = { currentOnInteractionFinished.value() },
                modifier = Modifier
                    .excludeHorizontalNavigation(navigationGesture)
                    .align(Alignment.TopEnd)
                    .offset(x = -(MjSizes.minimumTouchTarget + levelsGap), y = wheelOffset),
            )
        }

        Surface(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .graphicsLayer {
                    translationY = travelPx * (draggedFraction ?: currentViewportFraction())
                }
                .width(thumbWidth)
                .height(thumbHeight)
                .border(
                    if (focused) 2.dp else 0.dp,
                    MaterialTheme.colorScheme.onSecondaryContainer,
                    RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp),
                )
                .testTag("timeline-scroll-thumb"),
            shape = RoundedCornerShape(topStart = 22.dp, bottomStart = 22.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            shadowElevation = 1.dp,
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
                            .background(MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.55f), CircleShape),
                    )
                }
            }
        }
        if (pinned) {
            IconButton(
                onClick = { dismissPinned(inputModeManager.inputMode == InputMode.Keyboard) },
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(y = wheelOffset + (wheelHeight - MjSizes.minimumTouchTarget) / 2)
                    .size(MjSizes.minimumTouchTarget)
                    .testTag("timeline-date-wheel-dismiss")
                    .semantics { contentDescription = dismissWheels },
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = null,
                    modifier = Modifier.size(32.dp)
                        .background(MaterialTheme.colorScheme.primary, CircleShape)
                        .padding(7.dp),
                    tint = MaterialTheme.colorScheme.onPrimary,
                )
            }
        }
        var handleModifier = Modifier
            .align(Alignment.TopEnd)
            .fillMaxHeight()
            .width(MjSizes.minimumTouchTarget)
            .onGloballyPositioned { wheelHitTargets.handleCoordinates = it }
        if (!pinned) {
            handleModifier = handleModifier
                    .testTag("timeline-scroll-handle")
                    .semantics {
                    contentDescription = handleDescription
                    stateDescription = if (navigation.grouped) formatTimelineDate(displayedDate, locale, "MMM d yyyy")
                        else java.text.NumberFormat.getPercentInstance(locale).format(displayedFraction.toDouble())
                    progressBarRangeInfo = ProgressBarRangeInfo(displayedFraction, 0f..1f)
                    setProgress { progress ->
                        if (!progress.isFinite()) return@setProgress false
                        currentOnInteractionStarted.value()
                        try {
                            val contentFraction = progress.coerceIn(0f, 1f)
                            retainAccepted(
                                currentOnPositionSelected.value(
                                    currentNavigation.target(contentFraction),
                                    contentFraction,
                                    null,
                                ),
                            )
                        } finally {
                            currentOnInteractionFinished.value()
                        }
                    }
                    if (navigation.grouped) customActions = listOf(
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
                    if (event.type != KeyEventType.KeyDown) false else if (!currentNavigation.grouped) when (event.key) {
                        Key.DirectionUp -> moveFraction(-UNGROUPED_KEY_STEP)
                        Key.DirectionDown -> moveFraction(UNGROUPED_KEY_STEP)
                        Key.PageUp -> moveFraction(-UNGROUPED_PAGE_STEP)
                        Key.PageDown -> moveFraction(UNGROUPED_PAGE_STEP)
                        else -> false
                    } else when {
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
                    .focusRequester(handleFocusRequester)
                    .focusable(interactionSource = interactionSource)
        }
        Box(handleModifier)
        val touchInsetPx = with(density) { ((MjSizes.minimumTouchTarget - thumbHeight) / 2).toPx() }
        Box(
            Modifier
                .align(Alignment.TopEnd)
                .offset {
                    IntOffset(0, (travelPx * (pressedThumbFraction ?: draggedFraction ?: currentViewportFraction()) - touchInsetPx).roundToInt())
                }
                .size(MjSizes.minimumTouchTarget)
                .onGloballyPositioned { thumbTarget[0] = it }
                .systemGestureExclusion()
                .testTag("timeline-scroll-thumb-target")
                .excludeHorizontalNavigation(navigationGesture)
                .pointerInput(direction) {
                    fun inHandle(position: Offset): Offset {
                        val target = thumbTarget[0]?.takeIf { it.isAttached } ?: return position
                        return wheelHitTargets.handleCoordinates?.takeIf { it.isAttached }
                            ?.localPositionOf(target, position) ?: position
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        dismissPinned(false)
                        handleGestureActive = true
                        val renderedTravelPx = currentRenderedTravel.coerceAtLeast(1f)
                        val startingFraction = currentViewportFraction()
                        pressedThumbFraction = startingFraction
                        val start = inHandle(down.position)
                        val grabOffsetPx = (start.y - renderedTravelPx * startingFraction).coerceIn(0f, thumbHeight.toPx())
                        val stepDistance = TimelineWheelStepDistance.toPx()
                        val slop = viewConfiguration.touchSlop
                        var mode = TimelineScrollInteractionMode.HANDLE
                        var remainder = 0f
                        var previousY = start.y
                        var lastPosition = start
                        var dwell: Pair<TimelineScrollInteractionMode, Offset>? = null
                        var dwellDeadline = 0L

                        fun selectHandle(pointerY: Float) {
                            val progress = ((pointerY - grabOffsetPx) / renderedTravelPx).coerceIn(0f, 1f)
                            if (progress != draggedFraction) {
                                val model = currentNavigation
                                val accepted = currentOnPositionSelected.value(model.target(progress), progress, progress)
                                if (retainAccepted(accepted)) {
                                    draggedMode = TimelineScrollInteractionMode.HANDLE
                                    draggedFraction = progress
                                }
                            }
                        }

                        fun enterWheels(wheel: TimelineScrollInteractionMode) {
                            pinnedWheelOffsetDp = with(density) { currentMovingWheelTopPx.toDp().value }
                            pinnedSelection = listOfNotNull(gestureRequest, currentOwnerRequest)
                                .filter { currentNavigation.indexOf(it.position.epochDay) >= 0 }
                                .maxByOrNull(TimelineNavigationRequest::requestId)
                            pinnedEpochDay = pinnedSelection?.position?.epochDay
                                ?: currentDisplayedEpochDay
                            pinned = true
                            mode = wheel
                            draggedMode = wheel
                            pinnedModeOrdinal = wheel.ordinal
                            remainder = 0f
                        }

                        try {
                            currentOnInteractionStarted.value()
                            draggedFraction = startingFraction
                            draggedMode = TimelineScrollInteractionMode.HANDLE
                            while (true) {
                                val waiting = dwell?.takeIf { !pinned }
                                val waitMillis = if (waiting == null) 16L else dwellDeadline - SystemClock.uptimeMillis()
                                val event = if (pinned) awaitPointerEvent() else if (waitMillis <= 0L) null
                                    else withTimeoutOrNull(waitMillis) { awaitPointerEvent() }
                                if (event == null) {
                                    val hit = if (currentNavigation.grouped) wheelHitTargets.hit(lastPosition) else null
                                    when {
                                        hit == null -> dwell = null
                                        waiting?.first == hit -> enterWheels(hit)
                                        else -> {
                                            dwell = hit to lastPosition
                                            dwellDeadline = SystemClock.uptimeMillis() + TimelineWheelHoldMillis
                                        }
                                    }
                                    continue
                                }
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                change.consume()
                                val position = inHandle(change.position)
                                lastPosition = position
                                val deltaY = position.y - previousY
                                previousY = position.y
                                val wheelHit = if (currentNavigation.grouped) wheelHitTargets.hit(position) else null
                                if (!pinned) {
                                    val held = dwell
                                    if (wheelHit == null) dwell = null
                                    else if (held == null || held.first != wheelHit || (position - held.second).getDistance() > slop) {
                                        dwell = wheelHit to position
                                        dwellDeadline = SystemClock.uptimeMillis() + TimelineWheelHoldMillis
                                    }
                                    if (wheelHit == null) selectHandle(position.y)
                                } else {
                                    if (wheelHit != null && wheelHit != mode) {
                                        mode = wheelHit
                                        draggedMode = wheelHit
                                        remainder = 0f
                                        continue
                                    }
                                    remainder -= deltaY
                                    val physicalStops = (remainder / stepDistance).toInt()
                                    if (physicalStops != 0) {
                                        val applied = selectPhysicalStops(mode, physicalStops)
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
                            handleGestureActive = false
                            pressedThumbFraction = null
                            currentOnInteractionFinished.value()
                        }
                    }
                },
        )
    }
}

private const val UNGROUPED_KEY_STEP = 0.02f
private const val UNGROUPED_PAGE_STEP = 0.1f
