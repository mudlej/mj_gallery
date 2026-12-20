package com.mudlej.mjgallery.feature.browse

import android.text.format.DateFormat as AndroidDateFormat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
import com.mudlej.mjgallery.domain.media.TimelineDirection
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

internal data class TimelineDateWheelGeometry(
    val yearWidth: Dp,
    val monthWidth: Dp,
    val dayWidth: Dp,
)

internal class TimelineDateWheelHitTargets {
    var handleCoordinates: LayoutCoordinates? = null
    private val targets = mutableMapOf<Any, Pair<TimelineScrollInteractionMode, LayoutCoordinates>>()

    fun hit(position: Offset): TimelineScrollInteractionMode? {
        val handle = handleCoordinates?.takeIf { it.isAttached } ?: return null
        val rootPosition = handle.localToRoot(position)
        return targets.values.firstOrNull { (_, coordinates) ->
            coordinates.isAttached && coordinates.boundsInRoot().contains(rootPosition)
        }?.first
    }

    @Composable
    fun modifier(mode: TimelineScrollInteractionMode): Modifier {
        val key = remember { Any() }
        DisposableEffect(key) { onDispose { targets.remove(key) } }
        return Modifier.onGloballyPositioned { targets[key] = mode to it }
    }
}

private class TimelineDateColumn(
    val column: TimelineNavigationColumn,
    val dateFormatter: TimelineDateFormatter,
    val pattern: String,
) {
    val selectedIndex get() = column.selectedIndex
    fun label(index: Int) = dateFormatter.format(column.date(index), pattern)
}

@Composable
internal fun TimelineDateWheel(
    date: LocalDate,
    navigation: TimelineNavigation,
    dateFormatter: TimelineDateFormatter,
    interactionMode: TimelineScrollInteractionMode,
    wheelHeight: Dp,
    geometry: TimelineDateWheelGeometry,
    hitTargets: TimelineDateWheelHitTargets,
    onInteractionModeChanged: (TimelineScrollInteractionMode) -> Unit,
    onPhysicalStops: (TimelineScrollInteractionMode, Int) -> Int,
    onMoveChronologically: (TimelineScrollInteractionMode, Int) -> Boolean,
    onMovePhysically: (TimelineScrollInteractionMode, Int) -> Boolean,
    onInteractionStarted: () -> Unit,
    onInteractionFinished: () -> Unit,
    modifier: Modifier,
) {
    val year = actualDateColumn(date, navigation, TimelineScrollInteractionMode.YEAR, dateFormatter)
    val month = actualDateColumn(date, navigation, TimelineScrollInteractionMode.MONTH, dateFormatter)
    val day = actualDateColumn(date, navigation, TimelineScrollInteractionMode.DAY, dateFormatter)
    val modeDescription = stringResource(
        when (interactionMode) {
            TimelineScrollInteractionMode.HANDLE -> R.string.browse_timeline_scroll_mode_handle
            TimelineScrollInteractionMode.YEAR -> R.string.browse_timeline_scroll_mode_year
            TimelineScrollInteractionMode.MONTH -> R.string.browse_timeline_scroll_mode_month
            TimelineScrollInteractionMode.DAY -> R.string.browse_timeline_scroll_mode_day
        },
    )
    val dateDescription = dateFormatter.format(date, "MMM d yyyy")
    Row(
        modifier = modifier
            .testTag("timeline-date-labels")
            .semantics {
                contentDescription = dateDescription
                stateDescription = modeDescription
            }
            .width(geometry.yearWidth + geometry.monthWidth + geometry.dayWidth)
            .height(wheelHeight)
            .clipToBounds(),
    ) {
        TimelineDateWheelColumn(
            day,
            TimelineScrollInteractionMode.DAY,
            interactionMode,
            geometry.dayWidth,
            wheelHeight,
            "timeline-day-wheel",
            hitTargets,
            onInteractionModeChanged,
            onPhysicalStops,
            onMoveChronologically,
            onMovePhysically,
            onInteractionStarted,
            onInteractionFinished,
        )
        TimelineDateWheelColumn(
            month,
            TimelineScrollInteractionMode.MONTH,
            interactionMode,
            geometry.monthWidth,
            wheelHeight,
            "timeline-month-wheel",
            hitTargets,
            onInteractionModeChanged,
            onPhysicalStops,
            onMoveChronologically,
            onMovePhysically,
            onInteractionStarted,
            onInteractionFinished,
        )
        TimelineDateWheelColumn(
            year,
            TimelineScrollInteractionMode.YEAR,
            interactionMode,
            geometry.yearWidth,
            wheelHeight,
            "timeline-year-wheel",
            hitTargets,
            onInteractionModeChanged,
            onPhysicalStops,
            onMoveChronologically,
            onMovePhysically,
            onInteractionStarted,
            onInteractionFinished,
        )
    }
}

private fun actualDateColumn(
    selected: LocalDate,
    navigation: TimelineNavigation,
    precision: TimelineScrollInteractionMode,
    dateFormatter: TimelineDateFormatter,
): TimelineDateColumn {
    val pattern = when (precision) {
        TimelineScrollInteractionMode.YEAR -> "y"
        TimelineScrollInteractionMode.MONTH -> "MMM"
        TimelineScrollInteractionMode.DAY -> "d"
        else -> error("Handle has no column")
    }
    return TimelineDateColumn(
        navigation.column(precision, navigation.indexOf(selected.toEpochDay())),
        dateFormatter,
        pattern,
    )
}

@Composable
private fun TimelineDateWheelColumn(
    column: TimelineDateColumn,
    mode: TimelineScrollInteractionMode,
    interactionMode: TimelineScrollInteractionMode,
    width: Dp,
    wheelHeight: Dp,
    testTag: String,
    hitTargets: TimelineDateWheelHitTargets,
    onInteractionModeChanged: (TimelineScrollInteractionMode) -> Unit,
    onPhysicalStops: (TimelineScrollInteractionMode, Int) -> Int,
    onMoveChronologically: (TimelineScrollInteractionMode, Int) -> Boolean,
    onMovePhysically: (TimelineScrollInteractionMode, Int) -> Boolean,
    onInteractionStarted: () -> Unit,
    onInteractionFinished: () -> Unit,
) {
        val density = LocalDensity.current
        val interactionSource = remember { MutableInteractionSource() }
        val focused by interactionSource.collectIsFocusedAsState()
        val currentOnModeChanged = rememberUpdatedState(onInteractionModeChanged)
        val currentOnPhysicalStops = rememberUpdatedState(onPhysicalStops)
        val currentOnInteractionStarted = rememberUpdatedState(onInteractionStarted)
        val currentOnInteractionFinished = rememberUpdatedState(onInteractionFinished)
        val rowHeight = 32.dp * maxOf(1f, density.fontScale)
        val rowHeightPx = with(density) { rowHeight.toPx() }
        val active = interactionMode == TimelineScrollInteractionMode.HANDLE || interactionMode == mode
        val description = stringResource(
            when (mode) {
                TimelineScrollInteractionMode.YEAR -> R.string.browse_timeline_scroll_mode_year
                TimelineScrollInteractionMode.MONTH -> R.string.browse_timeline_scroll_mode_month
                else -> R.string.browse_timeline_scroll_mode_day
            },
        )
        val earlierDescription = stringResource(
            when (mode) {
                TimelineScrollInteractionMode.YEAR -> R.string.browse_timeline_earlier_year
                TimelineScrollInteractionMode.MONTH -> R.string.browse_timeline_earlier_month
                else -> R.string.browse_timeline_earlier_day
            },
        )
        val laterDescription = stringResource(
            when (mode) {
                TimelineScrollInteractionMode.YEAR -> R.string.browse_timeline_later_year
                TimelineScrollInteractionMode.MONTH -> R.string.browse_timeline_later_month
                else -> R.string.browse_timeline_later_day
            },
        )
        val visibleDistance = ((with(density) { wheelHeight.toPx() } - rowHeightPx) / (2f * rowHeightPx))
            .coerceAtLeast(0f)
        Box(
            modifier = Modifier
                .width(width)
                .fillMaxHeight()
                .testTag(testTag)
                .semantics {
                    contentDescription = description
                    stateDescription = column.label(column.selectedIndex)
                    customActions = listOf(
                        CustomAccessibilityAction(earlierDescription) {
                            onMoveChronologically(mode, -1)
                        },
                        CustomAccessibilityAction(laterDescription) {
                            onMoveChronologically(mode, 1)
                        },
                    )
                }
                .onKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) false else when (event.key) {
                        Key.DirectionUp -> onMovePhysically(mode, -1)
                        Key.DirectionDown -> onMovePhysically(mode, 1)
                        else -> false
                    }
                }
                .focusable(interactionSource = interactionSource)
                .pointerInput(mode) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        down.consume()
                        currentOnModeChanged.value(mode)
                        currentOnInteractionStarted.value()
                        var previousY = down.position.y
                        var remainder = 0f
                        val stepDistance = TimelineWheelStepDistance.toPx()
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (!change.pressed) break
                                change.consume()
                                remainder -= change.position.y - previousY
                                previousY = change.position.y
                                val physicalStops = (remainder / stepDistance).toInt()
                                if (physicalStops != 0) {
                                    val applied = currentOnPhysicalStops.value(mode, physicalStops)
                                    remainder = if (applied == physicalStops) {
                                        remainder - physicalStops * stepDistance
                                    } else {
                                        0f
                                    }
                                }
                            }
                        } finally {
                            currentOnInteractionFinished.value()
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            key(column.column.identity) {
                val animatedIndex by animateFloatAsState(
                    column.selectedIndex.toFloat(),
                    spring(dampingRatio = 1f, stiffness = 700f),
                    label = "$testTag-position",
                )
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp)
                    .height((rowHeight - 4.dp).coerceAtLeast(36.dp))
                    .then(hitTargets.modifier(mode)),
                border = if (focused) {
                    androidx.compose.foundation.BorderStroke(2.dp, MaterialTheme.colorScheme.onPrimaryContainer)
                } else {
                    null
                },
                shape = RoundedCornerShape(percent = 50),
                color = if (active) MaterialTheme.colorScheme.primaryContainer else Color.Black.copy(alpha = 0.76f),
            ) {}
            val first = (animatedIndex.toInt() - 3).coerceAtLeast(0)
            val last = (ceil(animatedIndex).toInt() + 3).coerceAtMost(column.column.size - 1)
            for (index in first..last) {
                val distance = index - animatedIndex
                if (abs(distance) > visibleDistance + 0.0001f) continue
                Text(
                    text = column.label(index),
                    color = if (index == column.selectedIndex && active) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        Color.White
                    },
                    style = (if (index == column.selectedIndex) {
                        MaterialTheme.typography.labelLarge
                    } else {
                        MaterialTheme.typography.labelMedium
                    }).copy(
                        fontWeight = if (index == column.selectedIndex) FontWeight.SemiBold else FontWeight.Medium,
                    ),
                    maxLines = 1,
                    modifier = Modifier
                        .offset { IntOffset(0, (distance * rowHeightPx).roundToInt()) }
                        .testTag("$testTag-step-$index")
                        .then(
                            if (index == column.selectedIndex) Modifier else Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(Color.Black.copy(alpha = 0.76f))
                                .padding(horizontal = 6.dp, vertical = 3.dp),
                        )
                        .graphicsLayer {
                            alpha = 1f - 0.08f * abs(distance).coerceAtMost(2f)
                            scaleX = 1.04f - 0.08f * abs(distance).coerceAtMost(2f)
                            scaleY = scaleX
                        }
                        .then(if (index == column.selectedIndex) Modifier else hitTargets.modifier(mode)),
                )
            }
            }
        }
}

internal class TimelineDateFormatter(
    private val locale: Locale,
    private val bestPattern: (Locale, String) -> String = { target, skeleton ->
        AndroidDateFormat.getBestDateTimePattern(target, skeleton)
    },
    private val newFormatter: (String, Locale) -> SimpleDateFormat = { pattern, target ->
        SimpleDateFormat(pattern, target)
    },
) {
    private val formatters = HashMap<String, SimpleDateFormat>()

    fun format(date: LocalDate, skeleton: String): String {
        val formatter = formatters.getOrPut(skeleton) {
            newFormatter(bestPattern(locale, skeleton), locale)
        }
        return formatter.format(Date.from(date.atStartOfDay(ZoneId.systemDefault()).toInstant()))
    }
}

internal fun resolveTimelineChronologicalStopDelta(
    direction: TimelineDirection,
    physicalStopDelta: Int,
): Int = when (direction) {
    TimelineDirection.NEWEST_FIRST -> -physicalStopDelta
    TimelineDirection.OLDEST_FIRST -> physicalStopDelta
}

internal val TimelineWheelStepDistance = 24.dp
internal const val TimelineWheelHoldMillis = 250L
internal val TimelineDateLevelsGap = 16.dp
internal val TimelineYearWheelWidth = 68.dp
internal val TimelineMonthWheelWidth = 84.dp
internal val TimelineDayWheelWidth = 52.dp
