package com.mudlej.mjgallery.feature.browse

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import com.mudlej.mjgallery.design.ltrIsolated
import com.mudlej.mjgallery.domain.media.TakenTime
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DecimalStyle
import java.time.format.FormatStyle
import java.util.Locale
import kotlin.math.roundToLong

internal fun detailNumber(value: Double, locale: Locale, maxFraction: Int): String =
    NumberFormat.getNumberInstance(locale).apply {
        minimumFractionDigits = 0
        maximumFractionDigits = maxFraction
        isGroupingUsed = true
    }.format(value)

internal fun exposureText(seconds: Double, locale: Locale): String = if (seconds < 1.0) {
    val integers = NumberFormat.getIntegerInstance(locale)
    "${integers.format(1)}/${integers.format((1.0 / seconds).roundToLong())}"
} else detailNumber(seconds, locale, 1)

internal fun apertureText(fNumber: Double, locale: Locale): String = detailNumber(fNumber, locale, 1)

internal fun cameraName(make: String?, model: String?): String? = when {
    model == null -> make
    make == null || model.startsWith(make, ignoreCase = true) -> model
    else -> "$make $model"
}

internal fun detailsFormatter(pattern: String?, locale: Locale, fallback: DateTimeFormatter): DateTimeFormatter {
    val chosen = pattern?.let {
        try { DateTimeFormatter.ofPattern(it, locale) } catch (_: IllegalArgumentException) { null }
    } ?: fallback.withLocale(locale)
    return chosen.withDecimalStyle(DecimalStyle.of(locale))
}

internal fun localizedDigits(text: String, locale: Locale): String {
    val zero = DecimalStyle.of(locale).zeroDigit
    return if (zero == '0') text else text.map { if (it in '0'..'9') zero + (it - '0') else it }.joinToString("")
}

internal fun dateTimeText(epochMillis: Long, format: DateTimeFormatter, zone: ZoneId): String =
    format.format(Instant.ofEpochMilli(epochMillis).atZone(zone))

internal fun takenText(taken: TakenTime, format: DateTimeFormatter, zone: ZoneId): Pair<String, String?> = when (taken) {
    is TakenTime.Recorded -> format.format(taken.dateTime) to taken.offset?.id?.let { if (it == "Z") "+00:00" else it }
        ?.let { localizedDigits(it, format.locale) }
    is TakenTime.Instant -> dateTimeText(taken.epochMillis, format, zone) to null
}

internal fun albumDateRange(oldest: Long?, newest: Long?, format: DateTimeFormatter, zone: ZoneId): Pair<String, String?>? {
    if (oldest == null || newest == null) return null
    val first = Instant.ofEpochMilli(oldest).atZone(zone).toLocalDate()
    val last = Instant.ofEpochMilli(newest).atZone(zone).toLocalDate()
    return format.format(first) to last.takeIf { it != first }?.let(format::format)
}

internal fun folderText(relativePath: String): String = relativePath.trimEnd('/').ifEmpty { "/" }

@Composable
internal fun rememberDetailsDateTimeFormat(): DateTimeFormatter {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    val hours24 = DateFormat.is24HourFormat(context)
    return remember(locale, hours24) {
        detailsFormatter(DateFormat.getBestDateTimePattern(locale, if (hours24) "yMMMdHms" else "yMMMdhms"), locale,
            DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM))
    }
}

@Composable
internal fun rememberDetailsDateFormat(): DateTimeFormatter {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) {
        detailsFormatter(DateFormat.getBestDateTimePattern(locale, "yMMMd"), locale, DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))
    }
}

internal fun coordinatesText(latitude: Double, longitude: Double, locale: Locale = Locale.ROOT): String {
    val style = DecimalStyle.of(locale)
    if (style.zeroDigit == '0') return String.format(Locale.ROOT, "%.6f, %.6f", latitude, longitude)
    fun local(value: Double) =
        ltrIsolated(localizedDigits(String.format(Locale.ROOT, "%.6f", value), locale).replace('.', style.decimalSeparator))
    return "${local(latitude)}, ${local(longitude)}"
}
