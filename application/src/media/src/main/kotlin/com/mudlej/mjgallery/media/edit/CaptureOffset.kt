package com.mudlej.mjgallery.media.edit

import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

internal object CaptureOffset {
    private const val QUARTER_HOUR = 15 * 60_000L
    private const val MIN_OFFSET = -12 * 3_600_000L
    private const val MAX_OFFSET = 14 * 3_600_000L
    private val exifFormat = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    fun localMillis(dateTimeOriginal: String?): Long? = try {
        dateTimeOriginal?.trim()?.takeIf { it.length == 19 }
            ?.let { LocalDateTime.parse(it, exifFormat).toInstant(ZoneOffset.UTC).toEpochMilli() }
    } catch (_: DateTimeParseException) {
        null
    }

    fun infer(dateTimeOriginal: String?, dateTakenMillis: Long?): String? {
        val local = localMillis(dateTimeOriginal) ?: return null
        val taken = dateTakenMillis?.takeIf { it > 0L } ?: return null
        val difference = local - taken
        val offset = difference + Math.floorMod(-difference, 1000L)
        if (offset % QUARTER_HOUR != 0L || offset !in MIN_OFFSET..MAX_OFFSET) return null
        return format(offset)
    }

    fun millis(offset: String?): Long? {
        val match = offset?.trim()?.let { Regex("([+-])(\\d{2}):(\\d{2})").matchEntire(it) } ?: return null
        val (sign, hours, minutes) = match.destructured
        val value = (hours.toLong() * 60 + minutes.toLong()) * 60_000L
        return if (sign == "-") -value else value
    }

    private fun format(offset: Long): String {
        val minutes = Math.abs(offset) / 60_000L
        val sign = if (offset < 0) "-" else "+"
        return sign + (minutes / 60).toString().padStart(2, '0') + ":" + (minutes % 60).toString().padStart(2, '0')
    }
}
