package com.mudlej.mjgallery.domain.media

import java.time.DateTimeException
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle

data class ExifDateTags(
    val original: String? = null,
    val originalOffset: String? = null,
    val digitized: String? = null,
    val digitizedOffset: String? = null,
    val modified: String? = null,
    val modifiedOffset: String? = null,
)

private val exifDateTime = DateTimeFormatter.ofPattern("uuuu:MM:dd HH:mm:ss").withResolverStyle(ResolverStyle.STRICT)
private val wallClockDefault = LocalDateTime.of(2002, 12, 8, 12, 0, 0)

fun parseExifDateTime(dateTime: String?, offset: String?): TakenTime.Recorded? {
    val local = try {
        LocalDateTime.parse(dateTime?.trim()?.take(19) ?: return null, exifDateTime)
    } catch (_: DateTimeParseException) {
        return null
    }
    val zone = offset?.trim()?.takeIf { it.isNotEmpty() }?.let {
        try { ZoneOffset.of(it) } catch (_: DateTimeException) { null }
    }
    return TakenTime.Recorded(local, zone)
}

fun embeddedCaptureDate(tags: ExifDateTags, nowMillis: Long, zone: ZoneId): EmbeddedCaptureDate? {
    val latest = if (nowMillis > Long.MAX_VALUE - FUTURE_SLACK_MILLIS) Long.MAX_VALUE else nowMillis + FUTURE_SLACK_MILLIS
    fun instant(dateTime: String?, offset: String?): Long? {
        val recorded = parseExifDateTime(dateTime, offset) ?: return null
        if (recorded.dateTime == wallClockDefault) return null
        val millis = try {
            (recorded.offset?.let(recorded.dateTime::toInstant) ?: recorded.dateTime.atZone(zone).toInstant()).toEpochMilli()
        } catch (_: DateTimeException) {
            return null
        } catch (_: ArithmeticException) {
            return null
        }
        return millis.takeIf { it in 1L..latest }
    }
    instant(tags.original, tags.originalOffset)?.let { return EmbeddedCaptureDate(it, weak = false) }
    instant(tags.digitized, tags.digitizedOffset)?.let { return EmbeddedCaptureDate(it, weak = false) }
    instant(tags.modified, tags.modifiedOffset)?.let { return EmbeddedCaptureDate(it, weak = true) }
    return null
}
