package com.mudlej.mjgallery.feature.browse

import android.text.format.DateFormat as AndroidDateFormat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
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

private class TimelineDateColumn(
    val column: TimelineNavigationColumn,
    val locale: Locale,
    val pattern: String,
) {
    val selectedIndex get() = column.selectedIndex
    fun label(index: Int) = formatTimelineDate(column.date(index), locale, pattern)
}

@Composable
internal fun TimelineDateWheel(
    date: LocalDate,
    navigation: TimelineNavigation,
    locale: Locale,
    interactionMode: TimelineScrollInteractionMode,
    wheelHeight: Dp,
    geometry: TimelineDateWheelGeometry,
    modifier: Modifier,
) {
    val year = actualDateColumn(date, navigation, TimelineScrollInteractionMode.YEAR, locale)
    val month = actualDateColumn(date, navigation, TimelineScrollInteractionMode.MONTH, locale)
    val day = actualDateColumn(date, navigation, TimelineScrollInteractionMode.DAY, locale)
    val modeDescription = stringResource(
        when (interactionMode) {
            TimelineScrollInteractionMode.HANDLE -> R.string.browse_timeline_scroll_mode_handle
            TimelineScrollInteractionMode.YEAR -> R.string.browse_timeline_scroll_mode_year
            TimelineScrollInteractionMode.MONTH -> R.string.browse_timeline_scroll_mode_month
            TimelineScrollInteractionMode.DAY -> R.string.browse_timeline_scroll_mode_day
        },
    )
    Row(
        modifier = modifier
            .testTag("timeline-date-labels")
            .semantics { stateDescription = modeDescription }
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
        )
        TimelineDateWheelColumn(
            month,
            TimelineScrollInteractionMode.MONTH,
            interactionMode,
            geometry.monthWidth,
            wheelHeight,
            "timeline-month-wheel",
        )
        TimelineDateWheelColumn(
            year,
            TimelineScrollInteractionMode.YEAR,
            interactionMode,
            geometry.yearWidth,
            wheelHeight,
            "timeline-year-wheel",
        )
    }
}

private fun actualDateColumn(
    selected: LocalDate,
    navigation: TimelineNavigation,
    precision: TimelineScrollInteractionMode,
    locale: Locale,
): TimelineDateColumn {
    val pattern = when (precision) {
        TimelineScrollInteractionMode.YEAR -> "y"
        TimelineScrollInteractionMode.MONTH -> "MMM"
        TimelineScrollInteractionMode.DAY -> "d"
        else -> error("Handle has no column")
    }
    return TimelineDateColumn(
        navigation.column(precision, navigation.indexOf(selected.toEpochDay())),
        locale,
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
) {
    key(column.column.identity) {
        val animatedIndex by animateFloatAsState(
            column.selectedIndex.toFloat(),
            tween(180),
            label = "$testTag-position",
        )
        val density = LocalDensity.current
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
                },
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 2.dp)
                    .height((rowHeight - 4.dp).coerceAtLeast(36.dp)),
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
                        },
                )
            }
        }
    }
}

internal fun formatTimelineDate(date: LocalDate, locale: Locale, skeleton: String): String {
    val formatter = SimpleDateFormat(AndroidDateFormat.getBestDateTimePattern(locale, skeleton), locale)
    val instant = date.atStartOfDay(ZoneId.systemDefault()).toInstant()
    return formatter.format(Date.from(instant))
}
