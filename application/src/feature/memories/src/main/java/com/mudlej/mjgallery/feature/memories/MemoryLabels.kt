package com.mudlej.mjgallery.feature.memories

import android.icu.text.DateFormat
import android.icu.text.NumberFormat
import android.icu.util.TimeZone
import android.icu.util.ULocale
import android.text.BidiFormatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit
import com.mudlej.mjgallery.library.MemoryCard
import java.time.LocalDate
import java.util.Date
import java.util.Locale

internal enum class MemoryMark { NONE, SEEN, CONTINUE }

internal fun MemoryCard.mark(): MemoryMark = when {
    resume != null -> MemoryMark.CONTINUE
    seen -> MemoryMark.SEEN
    else -> MemoryMark.NONE
}

internal fun MemoryCard.resumeItemNumber(): Int? = resume?.let { (it.ordinal + 1).coerceIn(1, count) }

internal fun MemoryCard.progressFraction(): Float? = resumeItemNumber()?.let { it.toFloat() / count }

internal class MemoryFormats(locale: Locale) {
    private val calendarLocale = ULocale.forLocale(locale).setKeywordValue("calendar", "gregorian")
    private val numbers = NumberFormat.getIntegerInstance(locale)
    private val bidi = BidiFormatter.getInstance(locale)
    private val targetDates = dateFormat(DateFormat.YEAR_MONTH_WEEKDAY_DAY)
    private val shortTargetDates = dateFormat(DateFormat.YEAR_ABBR_MONTH_DAY)
    private val todayDates = dateFormat(DateFormat.MONTH_WEEKDAY_DAY)

    fun number(value: Int): String = numbers.format(value.toLong())

    fun targetDate(date: LocalDate): String = bidi.unicodeWrap(targetDates.format(date.atUtcMidnight()))

    fun shortTargetDate(date: LocalDate): String = bidi.unicodeWrap(shortTargetDates.format(date.atUtcMidnight()))

    fun today(date: LocalDate): String = bidi.unicodeWrap(todayDates.format(date.atUtcMidnight()))

    private fun dateFormat(skeleton: String) =
        DateFormat.getInstanceForSkeleton(skeleton, calendarLocale).apply { timeZone = TimeZone.GMT_ZONE }

    private fun LocalDate.atUtcMidnight() = Date(toEpochDay() * MILLIS_PER_DAY)

    private companion object {
        const val MILLIS_PER_DAY = 86_400_000L
    }
}

@Immutable
internal data class MemoryCardLabels(
    val milestone: String,
    val date: String,
    val count: String,
    val status: String?,
    val description: String,
)

@Composable
internal fun memoryMilestoneLabel(milestone: MemoryMilestone, formats: MemoryFormats): String =
    pluralStringResource(milestone.unit.agoPlural(), milestone.amount, formats.number(milestone.amount))

internal fun MemoryMilestoneUnit.agoPlural(): Int = when (this) {
    MemoryMilestoneUnit.MONTHS -> R.plurals.memories_months_ago
    MemoryMilestoneUnit.YEARS -> R.plurals.memories_years_ago
    MemoryMilestoneUnit.HALF_YEARS -> R.plurals.memories_half_years_ago
}

@Composable
internal fun memoryCardLabels(card: MemoryCard, formats: MemoryFormats): MemoryCardLabels {
    val milestone = memoryMilestoneLabel(card.cohort.milestone, formats)
    val spokenDate = formats.targetDate(card.cohort.targetDate)
    val total = formats.number(card.count)
    val count = pluralStringResource(R.plurals.memories_item_count, card.count, total)
    val resumeNumber = card.resumeItemNumber()?.let(formats::number)
    val status = when (card.mark()) {
        MemoryMark.CONTINUE -> stringResource(R.string.memories_continue, resumeNumber.orEmpty(), total)
        MemoryMark.SEEN -> stringResource(R.string.memories_seen)
        MemoryMark.NONE -> null
    }
    val spokenStatus = when (card.mark()) {
        MemoryMark.CONTINUE -> stringResource(R.string.memories_continue_description, resumeNumber.orEmpty(), total)
        else -> status
    }
    val description = if (spokenStatus == null) {
        stringResource(R.string.memories_card_description, milestone, spokenDate, count)
    } else {
        stringResource(R.string.memories_card_description_status, milestone, spokenDate, count, spokenStatus)
    }
    return MemoryCardLabels(milestone, formats.shortTargetDate(card.cohort.targetDate), count, status, description)
}
