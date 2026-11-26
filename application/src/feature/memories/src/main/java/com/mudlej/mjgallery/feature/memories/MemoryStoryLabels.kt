package com.mudlej.mjgallery.feature.memories

import android.icu.text.DateFormat
import android.icu.text.NumberFormat
import android.icu.util.TimeZone
import android.icu.util.ULocale
import android.text.BidiFormatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.res.stringResource
import java.util.Date
import java.util.Locale

internal class MemoryStoryFormats(locale: Locale, twentyFourHour: Boolean) {
    private val calendarLocale = ULocale.forLocale(locale).setKeywordValue("calendar", "gregorian")
    private val numbers = NumberFormat.getIntegerInstance(locale)
    private val bidi = BidiFormatter.getInstance(locale)
    private val dates = format(DateFormat.YEAR_MONTH_DAY)
    private val times = format(if (twentyFourHour) DateFormat.HOUR24_MINUTE else DateFormat.HOUR_MINUTE)

    fun number(value: Int): String = numbers.format(value.toLong())

    fun date(instantMillis: Long): String = bidi.unicodeWrap(dates.format(Date(instantMillis)))

    fun time(instantMillis: Long): String = bidi.unicodeWrap(times.format(Date(instantMillis)))

    private fun format(skeleton: String) =
        DateFormat.getInstanceForSkeleton(skeleton, calendarLocale).apply { timeZone = TimeZone.GMT_ZONE }
}

@Immutable
internal data class MemoryStoryLabels(
    val milestone: String,
    val dateTime: String,
    val counter: String,
    val position: String,
    val media: String,
)

@Composable
internal fun memoryStoryLabels(state: MemoryStoryState, formats: MemoryStoryFormats, cards: MemoryFormats): MemoryStoryLabels {
    val milestone = state.cohort?.let { if (state.plainDay) cards.targetDate(it.targetDate) else memoryMilestoneLabel(it.milestone, cards) }
        .orEmpty()
    val item = state.item
    val dateTime = if (item == null || state.removed) "" else stringResource(
        R.string.memories_story_date_time, formats.date(item.timelineInstant), formats.time(item.timelineInstant),
    )
    val ordinal = formats.number((state.ordinal + 1).coerceIn(1, state.count.coerceAtLeast(1)))
    val count = formats.number(state.count.coerceAtLeast(1))
    val media = when {
        item == null -> ""
        state.unavailable -> stringResource(R.string.memories_story_unavailable)
        else -> stringResource(
            when (item.storyKind()) {
                StoryMediaKind.VIDEO -> R.string.memories_story_video
                StoryMediaKind.GIF -> R.string.memories_story_animation
                StoryMediaKind.STILL -> R.string.memories_story_photo
            },
            dateTime,
        )
    }
    return MemoryStoryLabels(
        milestone = milestone,
        dateTime = dateTime,
        counter = stringResource(R.string.memories_story_counter, ordinal, count),
        position = stringResource(R.string.memories_story_position, ordinal, count),
        media = media,
    )
}
