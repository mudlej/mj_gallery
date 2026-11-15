package com.mudlej.mjgallery.domain.media

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

internal fun fileNameInstant(displayName: String, zone: ZoneId, fileTimeMillis: Long?): Long? =
    dateTimeInstant(displayName, zone)
        ?: whatsAppInstant(displayName, zone, fileTimeMillis)
        ?: FACEBOOK_EPOCH.find(displayName)?.let { it.groupValues[1].toLong() }

private fun dateTimeInstant(displayName: String, zone: ZoneId): Long? {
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
    val nameZone = if (displayName.startsWith("PXL_")) ZoneOffset.UTC else zone
    val millis = groups[9].ifEmpty { "0" }.toLong()
    return dateTime.atZone(nameZone).toInstant().toEpochMilli() + millis
}

private fun whatsAppInstant(displayName: String, zone: ZoneId, fileTimeMillis: Long?): Long? {
    val groups = WHATSAPP.find(displayName)?.groupValues ?: return null
    val digits = groups[1]
    val date = try {
        LocalDate.of(digits.substring(0, 4).toInt(), digits.substring(4, 6).toInt(), digits.substring(6, 8).toInt())
    } catch (_: DateTimeException) {
        return null
    }
    if (fileTimeMillis != null && Instant.ofEpochMilli(fileTimeMillis).atZone(zone).toLocalDate() == date) {
        return fileTimeMillis
    }
    return date.atStartOfDay(zone).toInstant().toEpochMilli() + groups[2].toLong() * 1_000L
}

private val DATE_TIME = Regex(
    """(?<![0-9])([0-9]{4})(-?)([0-9]{2})\2([0-9]{2})(?: at |[_\-T ])([0-9]{2})([-.]?)([0-9]{2})\6([0-9]{2})(?:([0-9]{3})(?![0-9])|(?![0-9]))""",
)
private val WHATSAPP = Regex("""^(?:IMG|VID)-([0-9]{8})-WA([0-9]{4})(?![0-9])""")
private val FACEBOOK_EPOCH = Regex("""^FB_IMG_([0-9]{13})(?![0-9])""")
