package com.mudlej.mjgallery.media.edit

import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

data class FrameDate(val absoluteMillis: Long, val localMillis: Long, val offsetMillis: Long?)

internal object VideoFrameNaming {
    private const val MAX_NAME_BYTES = 255
    private const val DEFAULT_BASE = "MJ_frame"
    private const val EXTENSION = "jpg"
    private const val QUARTER_HOUR = 15 * 60_000L
    private val OFFSETS = -12 * 3_600_000L..14 * 3_600_000L
    private val exifFormat = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    fun time(positionMs: Long): String {
        val ms = positionMs.coerceAtLeast(0)
        val hours = ms / 3_600_000
        val minutes = ms / 60_000 % 60
        val seconds = ms / 1000 % 60
        val millis = ms % 1000
        val rest = "${pad(minutes, if (hours > 0) 2 else 1)}m${pad(seconds, 2)}s${pad(millis, 3)}"
        return if (hours > 0) "${hours}h$rest" else rest
    }

    fun name(videoName: String, positionMs: Long): String {
        val dot = videoName.lastIndexOf('.')
        val raw = (if (dot > 0) videoName.substring(0, dot) else videoName).trim().trimStart('.')
        // The appended extension keeps any dots in the video's base name in the stem.
        val base = if (raw.isEmpty()) DEFAULT_BASE
            else sanitizeImportName("$raw.$EXTENSION", EXTENSION).removeSuffix(".$EXTENSION")
        val suffix = "_${time(positionMs)}.$EXTENSION"
        val budget = MAX_NAME_BYTES - suffix.toByteArray().size
        val kept = StringBuilder()
        var bytes = 0
        var index = 0
        while (index < base.length) {
            val point = base.codePointAt(index)
            val size = String(Character.toChars(point)).toByteArray().size
            if (bytes + size > budget) break
            kept.appendCodePoint(point)
            bytes += size
            index += Character.charCount(point)
        }
        return kept.toString().ifEmpty { DEFAULT_BASE } + suffix
    }

    fun date(dateTaken: Long?, localMillis: Long?, positionMs: Long, zone: ZoneId): FrameDate? {
        val taken = dateTaken?.takeIf { it > 0 }
        val local = localMillis?.takeIf { it > 0 }
        val position = positionMs.coerceAtLeast(0)
        return when {
            taken != null && local != null -> FrameDate(taken + position, local + position, offset(local - taken))
            taken != null -> {
                val offset = zone.rules.getOffset(Instant.ofEpochMilli(taken + position)).totalSeconds * 1000L
                FrameDate(taken + position, taken + position + offset, offset)
            }
            local != null -> {
                val wall = LocalDateTime.ofEpochSecond(Math.floorDiv(local + position, 1000), (Math.floorMod(local + position, 1000) *
                    1_000_000).toInt(), ZoneOffset.UTC)
                val absolute = wall.atZone(zone).toInstant().toEpochMilli()
                FrameDate(absolute, local + position, local + position - absolute)
            }
            else -> null
        }
    }

    private fun offset(difference: Long): Long? {
        val rounded = Math.round(difference / 60_000.0) * 60_000L
        return rounded.takeIf { kotlin.math.abs(difference - rounded) < 1000 && it % QUARTER_HOUR == 0L && it in OFFSETS }
    }

    fun exifDateTime(localMillis: Long): String =
        LocalDateTime.ofEpochSecond(Math.floorDiv(localMillis, 1000), 0, ZoneOffset.UTC).format(exifFormat)

    fun exifSubSeconds(localMillis: Long): String = pad(Math.floorMod(localMillis, 1000L), 3)

    fun exifOffset(offsetMillis: Long): String {
        val minutes = kotlin.math.abs(offsetMillis) / 60_000
        return (if (offsetMillis < 0) "-" else "+") + pad(minutes / 60, 2) + ":" + pad(minutes % 60, 2)
    }

    private fun pad(value: Long, width: Int) = value.toString().padStart(width, '0')
}
