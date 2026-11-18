package com.mudlej.mjgallery.domain.media

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

internal class FileNameTime(val localMillis: Long, val wallClock: Boolean)

internal fun fileNameTime(displayName: String, zone: ZoneId, fileTimeMillis: Long?): FileNameTime? =
    dateTimeName(displayName, zone)
        ?: whatsAppName(displayName, zone, fileTimeMillis)
        ?: FACEBOOK_EPOCH.find(displayName)?.let { FileNameTime(localCaptureMillis(it.groupValues[1].toLong(), zone), false) }

internal fun dateTimeName(displayName: String, zone: ZoneId): FileNameTime? {
    val match = DATE_TIME.find(displayName) ?: return null
    val groups = match.groupValues
    val dateTime = try {
        LocalDateTime.of(
            groups[1].toInt(), groups[3].toInt(), groups[4].toInt(),
            groups[5].toInt(), groups[7].toInt(), groups[8].toInt(),
        )
    } catch (_: DateTimeException) {
        return null
    }
    val millis = dateTime.toInstant(ZoneOffset.UTC).toEpochMilli() + groups[9].ifEmpty { "0" }.toLong()
    return if (displayName.startsWith("PXL_")) FileNameTime(localCaptureMillis(millis, zone), false)
    else FileNameTime(millis, true)
}

private fun whatsAppName(displayName: String, zone: ZoneId, fileTimeMillis: Long?): FileNameTime? {
    val groups = WHATSAPP.find(displayName)?.groupValues ?: return null
    val digits = groups[1]
    val date = try {
        LocalDate.of(digits.substring(0, 4).toInt(), digits.substring(4, 6).toInt(), digits.substring(6, 8).toInt())
    } catch (_: DateTimeException) {
        return null
    }
    if (fileTimeMillis != null && Instant.ofEpochMilli(fileTimeMillis).atZone(zone).toLocalDate() == date) {
        return FileNameTime(localCaptureMillis(fileTimeMillis, zone), false)
    }
    return FileNameTime(date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli() + groups[2].toLong() * 1_000L, false)
}

private val DATE_TIME = Regex(
    """(?<![0-9])([0-9]{4})(-?)([0-9]{2})\2([0-9]{2})(?: at |[_\-T ])([0-9]{2})([-.]?)([0-9]{2})\6([0-9]{2})(?:([0-9]{3})(?![0-9])|(?![0-9]))""",
)
private val WHATSAPP = Regex("""^(?:IMG|VID)-([0-9]{8})-WA([0-9]{4})(?![0-9])""")
private val FACEBOOK_EPOCH = Regex("""^FB_IMG_([0-9]{13})(?![0-9])""")
