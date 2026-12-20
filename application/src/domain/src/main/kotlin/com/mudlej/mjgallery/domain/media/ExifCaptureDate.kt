package com.mudlej.mjgallery.domain.media

import java.time.DateTimeException
import java.time.LocalDateTime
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
    val text = dateTime?.trim()?.take(19) ?: return null
    if (text.startsWith("0000")) return null
    val local = try {
        LocalDateTime.parse(text, exifDateTime)
    } catch (_: DateTimeParseException) {
        return null
    }
    val zone = offset?.trim()?.takeIf { it.isNotEmpty() }?.let {
        try { ZoneOffset.of(it) } catch (_: DateTimeException) { null }
    }
    return TakenTime.Recorded(local, zone)
}

internal fun acceptedCaptureDate(recorded: TakenTime.Recorded?, nowMillis: Long): TakenTime.Recorded? {
    if (recorded == null || recorded.dateTime == wallClockDefault) return null
    val latest = if (nowMillis > Long.MAX_VALUE - FUTURE_SLACK_MILLIS) Long.MAX_VALUE else nowMillis + FUTURE_SLACK_MILLIS
    val millis = recorded.dateTime.toInstant(ZoneOffset.UTC).toEpochMilli()
    return recorded.takeIf { millis in 1L..latest }
}

fun embeddedCaptureDate(tags: ExifDateTags, nowMillis: Long): EmbeddedCaptureDate? {
    fun local(dateTime: String?, offset: String?, weak: Boolean): EmbeddedCaptureDate? {
        val recorded = acceptedCaptureDate(parseExifDateTime(dateTime, offset), nowMillis) ?: return null
        val millis = recorded.dateTime.toInstant(ZoneOffset.UTC).toEpochMilli()
        return EmbeddedCaptureDate(millis, weak, recorded.offset?.totalSeconds)
    }
    return local(tags.original, tags.originalOffset, weak = false)
        ?: local(tags.digitized, tags.digitizedOffset, weak = false)
        ?: local(tags.modified, tags.modifiedOffset, weak = true)
}
