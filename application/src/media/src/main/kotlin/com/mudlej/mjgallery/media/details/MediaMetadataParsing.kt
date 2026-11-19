package com.mudlej.mjgallery.media.details

import com.mudlej.mjgallery.domain.media.HdrFormat
import com.mudlej.mjgallery.domain.media.ImageOrientation
import com.mudlej.mjgallery.domain.media.LocationDetails

private val iso6709 = Regex("""^([+-])(\d+)(?:\.(\d+))?([+-])(\d+)(?:\.(\d+))?(?:[+-]\d+(?:\.\d+)?)?(?:CRS[^/]*)?/?$""")

fun parseIso6709(value: String?): LocationDetails.Coordinates? {
    val match = iso6709.matchEntire(value?.trim() ?: return null) ?: return null
    val (latSign, latInt, latFraction, lonSign, lonInt, lonFraction) = match.destructured
    val latitude = sexagesimal(latInt, latFraction, degreeDigits = 2) ?: return null
    val longitude = sexagesimal(lonInt, lonFraction, degreeDigits = 3) ?: return null
    val lat = if (latSign == "-") -latitude else latitude
    val lon = if (lonSign == "-") -longitude else longitude
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    return LocationDetails.Coordinates(lat, lon)
}

private fun sexagesimal(integer: String, fraction: String, degreeDigits: Int): Double? {
    val number = "$integer.${fraction.ifEmpty { "0" }}".toDoubleOrNull() ?: return null
    return when (integer.length) {
        in 1..degreeDigits -> number
        degreeDigits + 2 -> {
            val degrees = integer.dropLast(2).toInt()
            val minutes = number - degrees * 100
            if (minutes >= 60) null else degrees + minutes / 60
        }
        degreeDigits + 4 -> {
            val degrees = integer.dropLast(4).toInt()
            val minutes = integer.dropLast(2).takeLast(2).toInt()
            val seconds = number - integer.dropLast(2).toLong() * 100
            if (minutes >= 60 || seconds >= 60) null else degrees + minutes / 60.0 + seconds / 3600
        }
        else -> null
    }
}

fun exifCoordinates(latitude: String?, latitudeRef: String?, longitude: String?, longitudeRef: String?): LocationDetails.Coordinates? {
    val lat = exifDegrees(latitude, latitudeRef, "N", "S", 90.0) ?: return null
    val lon = exifDegrees(longitude, longitudeRef, "E", "W", 180.0) ?: return null
    return LocationDetails.Coordinates(lat, lon)
}

private fun exifDegrees(value: String?, ref: String?, positive: String, negative: String, limit: Double): Double? {
    val sign = when (ref?.trim()?.uppercase()) {
        positive -> 1
        negative -> -1
        else -> return null
    }
    val parts = value?.split(',')?.takeIf { it.size == 3 } ?: return null
    val (degrees, minutes, seconds) = parts.map { rational(it) ?: return null }
    if (minutes >= 60 || seconds >= 60) return null
    val result = degrees + minutes / 60 + seconds / 3600
    return if (result <= limit) sign * result else null
}

private fun rational(value: String): Double? {
    val parts = value.trim().split('/')
    val numerator = parts[0].toLongOrNull() ?: return null
    val denominator = if (parts.size == 2) parts[1].toLongOrNull() ?: return null else if (parts.size == 1) 1L else return null
    if (numerator < 0 || denominator <= 0) return null
    return numerator.toDouble() / denominator
}

fun exifOrientation(value: Int): ImageOrientation? = when (value) {
    1 -> ImageOrientation(0, false)
    2 -> ImageOrientation(0, true)
    3 -> ImageOrientation(180, false)
    4 -> ImageOrientation(180, true)
    5 -> ImageOrientation(270, true)
    6 -> ImageOrientation(90, false)
    7 -> ImageOrientation(90, true)
    8 -> ImageOrientation(270, false)
    else -> null
}

fun codecName(mime: String): String = when (mime.lowercase()) {
    "video/avc" -> "H.264"
    "video/hevc" -> "HEVC"
    "video/av01" -> "AV1"
    "video/x-vnd.on2.vp9" -> "VP9"
    "video/x-vnd.on2.vp8" -> "VP8"
    "video/dolby-vision" -> "Dolby Vision"
    "video/mp4v-es" -> "MPEG-4"
    "video/3gpp" -> "H.263"
    "video/mpeg2" -> "MPEG-2"
    "audio/mp4a-latm" -> "AAC"
    "audio/opus" -> "Opus"
    "audio/vorbis" -> "Vorbis"
    "audio/flac" -> "FLAC"
    "audio/mpeg" -> "MP3"
    "audio/3gpp" -> "AMR-NB"
    "audio/amr-wb" -> "AMR-WB"
    "audio/raw" -> "PCM"
    "audio/ac3" -> "AC-3"
    "audio/eac3" -> "E-AC-3"
    "audio/ac4" -> "AC-4"
    else -> mime
}

fun colorStandardName(standard: Int): String? = when (standard) {
    1 -> "BT.709"
    2, 4 -> "BT.601"
    6 -> "BT.2020"
    else -> null
}

fun hdrFormat(mimes: List<String>, transfer: Int?): HdrFormat? = when {
    mimes.any { it.equals("video/dolby-vision", ignoreCase = true) } -> HdrFormat.DOLBY_VISION
    transfer == 6 -> HdrFormat.HDR10
    transfer == 7 -> HdrFormat.HLG
    else -> null
}
