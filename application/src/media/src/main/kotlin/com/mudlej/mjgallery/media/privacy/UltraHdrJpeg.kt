package com.mudlej.mjgallery.media.privacy

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

internal object UltraHdrJpeg {
    class MapImage(val start: Long, val end: Long, val width: Int, val height: Int, val channels: Int)

    private const val APP0 = 0xE0
    private const val APP1 = 0xE1
    private const val APP2 = 0xE2
    private const val APP14 = 0xEE
    private const val APP15 = 0xEF
    private const val COM = 0xFE
    private const val EOI = 0xD9
    private val MPF = "MPF\u0000".latin1()
    private val XMP = "http://ns.adobe.com/xap/1.0/\u0000".latin1()
    private val ISO = "urn:iso:std:iso:ts:21496:-1\u0000".latin1()
    private val ICC = "ICC_PROFILE\u0000".latin1()
    private val EXTENDED_XMP = "http://ns.adobe.com/xmp/extension/\u0000".latin1()

    val versionOnlyExif: ByteArray = hex("4578696600004d4d002a00000008000187690004000000010000001a00000000000190000007000000043032333200000000")

    private val versionOnlyMpf: ByteArray = hex("4d5046004d4d002a000000080001b0000007000000043031303000000000")

    private fun hex(text: String) = ByteArray(text.length / 2) { text.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    fun locate(file: FileChannel): MapImage? = try {
        val primary = JpegStrip.segments(file)
        val mpf = primary.filter { it.marker == APP2 && JpegStrip.payload(file, it).startsWith(MPF) }.singleOrNull()
        mpf?.let { index(file, it) }?.drop(1)?.firstNotNullOfOrNull { (start, size) -> gainMap(file, start, start + size) }
            ?: gainMap(file, primary.last().end, null)
    } catch (_: StripRejected) {
        null
    }

    private fun index(file: FileChannel, segment: JpegStrip.Segment): List<Pair<Long, Long>>? {
        val payload = JpegStrip.payload(file, segment)
        val tiff = segment.start + 4 + MPF.size
        val cursor = ArrayCursor(payload, MPF.size, payload.size)
        if (cursor.u16() != 0x4D4D || cursor.u16() != 42) return null
        val ifd = cursor.u32()
        if (ifd < 8 || MPF.size + ifd > payload.size) return null
        cursor.at = MPF.size + ifd.toInt()
        var entries: Pair<Long, Long>? = null
        var count = 0L
        repeat(cursor.u16()) {
            val tag = cursor.u16()
            cursor.u16()
            val length = cursor.u32()
            val value = cursor.u32()
            if (tag == 0xB001) count = value
            if (tag == 0xB002) entries = value to length
        }
        val (at, length) = entries ?: return null
        if (count < 2 || length != count * 16 || MPF.size + at + length > payload.size) return null
        val list = ArrayCursor(payload, (MPF.size + at).toInt(), (MPF.size + at + length).toInt())
        return List(count.toInt()) {
            list.u32()
            val size = list.u32()
            val offset = list.u32()
            list.u32()
            (if (offset == 0L) 0L else tiff + offset) to size
        }
    }

    private fun gainMap(file: FileChannel, start: Long, end: Long?): MapImage? {
        if (start <= 0 || (end != null && end > file.size()) || start + 4 > file.size()) return null
        val segments = try { JpegStrip.segments(file, start) } catch (_: StripRejected) { return null }
        if (end != null && segments.last().end != end) return null
        var marked = false
        var frame: ByteArray? = null
        for (segment in segments) {
            val code = segment.marker
            if (code == APP1 || code == APP2) {
                val payload = JpegStrip.payload(file, segment)
                if (code == APP1 && payload.startsWith(XMP) && String(payload, Charsets.ISO_8859_1).contains("hdrgm:")) marked = true
                if (code == APP2 && payload.startsWith(ISO) && payload.size > ISO.size + 4) marked = true
            }
            if (code in 0xC0..0xCF && code != 0xC4 && code != 0xC8 && code != 0xCC) frame = JpegStrip.payload(file, segment)
        }
        val sof = frame ?: return null
        if (!marked || sof.size < 6) return null
        val cursor = ArrayCursor(sof, 0, sof.size)
        if (cursor.u8() != 8) return null
        val height = cursor.u16()
        val width = cursor.u16()
        val channels = cursor.u8()
        if (width == 0 || height == 0 || (channels != 1 && channels != 3)) return null
        return MapImage(start, end ?: segments.last().end, width, height, channels)
    }

    fun inspectClean(file: FileChannel): String {
        val primary = JpegStrip.segments(file)
        val start = primary.last().end
        val map = locate(file) ?: throw StripRejected("No gain map")
        if (map.start != start || map.end != file.size()) throw StripRejected("Gain map is not the only trailer")
        var xmp: String? = null
        var exif = 0
        var jfif = 0
        var index = 0
        var iso = 0
        for (segment in primary.drop(1)) {
            val code = segment.marker
            if (code !in APP0..APP15 && code != COM) continue
            val payload = JpegStrip.payload(file, segment)
            when {
                code == APP0 && JpegStrip.cleanJfif(payload) && ++jfif == 1 -> Unit
                code == APP1 && payload.startsWith(EXIF_PREFIX) && ++exif == 1 && (payload.contentEquals(versionOnlyExif) ||
                    ExifTiff.isMinimal(payload.copyOfRange(EXIF_PREFIX.size, payload.size))) -> Unit
                code == APP1 && payload.startsWith(XMP) && xmp == null -> {
                    val text = String(payload, XMP.size, payload.size - XMP.size, Charsets.ISO_8859_1)
                    if (!HdrXmp.container(text, map.end - map.start)) throw StripRejected("Unexpected XMP")
                    xmp = text
                }
                code == APP2 && payload.startsWith(ICC) -> Unit
                code == APP2 && payload.startsWith(MPF) && ++index == 1 -> strictIndex(file, segment, primary.last().end, map)
                code == APP2 && payload.startsWith(ISO) && ++iso == 1 && payload.size == ISO.size + 4 -> Unit
                code == APP14 && JpegStrip.cleanAdobe(payload) -> Unit
                else -> throw StripRejected("Unexpected primary marker $code")
            }
        }
        inspectMap(file, map)
        return xmp ?: throw StripRejected("No container XMP")
    }

    private fun inspectMap(file: FileChannel, map: MapImage) {
        val segments = JpegStrip.segments(file, map.start)
        var xmp = 0
        var exif = 0
        var jfif = 0
        var index = 0
        var iso = 0
        for (segment in segments.drop(1)) {
            val code = segment.marker
            if (code !in APP0..APP15 && code != COM) continue
            val payload = JpegStrip.payload(file, segment)
            when {
                code == APP0 && JpegStrip.cleanJfif(payload) && ++jfif == 1 -> Unit
                code == APP1 && payload.contentEquals(versionOnlyExif) && ++exif == 1 -> Unit
                code == APP1 && payload.startsWith(XMP) && ++xmp == 1 &&
                    HdrXmp.gainMap(String(payload, XMP.size, payload.size - XMP.size, Charsets.ISO_8859_1)) -> Unit
                code == APP2 && payload.startsWith(ICC) -> Unit
                code == APP2 && payload.contentEquals(versionOnlyMpf) && ++index == 1 -> Unit
                code == APP2 && payload.startsWith(ISO) && ++iso == 1 && isoValues(payload) -> Unit
                code == APP14 && JpegStrip.cleanAdobe(payload) -> Unit
                else -> throw StripRejected("Unexpected gain map marker $code")
            }
        }
        if (xmp != 1) throw StripRejected("No gain map XMP")
    }

    private fun strictIndex(file: FileChannel, segment: JpegStrip.Segment, primaryEnd: Long, map: MapImage) {
        val payload = JpegStrip.payload(file, segment)
        val tiff = segment.start + 4 + MPF.size
        val expected = ByteWriter().ascii("MPF\u0000").u16(0x4D4D).u16(42).u32(8).u16(3)
            .u16(0xB000).u16(7).u32(4).ascii("0100")
            .u16(0xB001).u16(4).u32(1).u32(2)
            .u16(0xB002).u16(7).u32(32).u32(50)
            .u32(0)
            .u32(0x030000).u32(primaryEnd).u32(0).u32(0)
            .u32(0).u32(map.end - map.start).u32(map.start - tiff).u32(0)
            .toByteArray()
        if (!payload.contentEquals(expected)) throw StripRejected("Unexpected MPF index")
    }

    fun onlyGainMapXmp(file: FileChannel, head: String): Boolean = try {
        val map = locate(file)
        if (map == null) false else {
            var found = 0
            fun packets(segments: List<JpegStrip.Segment>, accept: (String) -> Boolean): Boolean = segments.all { segment ->
                if (segment.marker != APP1) return@all true
                val payload = JpegStrip.payload(file, segment)
                if (payload.startsWith(EXTENDED_XMP)) return@all false
                if (!payload.startsWith(XMP)) return@all true
                if (segment.start < head.length) found++
                accept(String(payload, XMP.size, payload.size - XMP.size, Charsets.ISO_8859_1))
            }
            packets(JpegStrip.segments(file)) { HdrXmp.container(it, null) } &&
                packets(JpegStrip.segments(file, map.start)) { HdrXmp.gainMap(it) } &&
                Regex("<x:xmpmeta").findAll(head).count() <= found
        }
    } catch (_: StripRejected) {
        false
    }

    fun replaceExif(target: File, exif: ByteArray) {
        require(exif.startsWith(EXIF_PREFIX) && exif.size + 2 <= 0xFFFF)
        val temporary = File(target.parentFile, target.name + ".exif")
        try {
            RandomAccessFile(target, "r").use { input ->
                val source = input.channel
                val primary = JpegStrip.segments(source)
                val mpf = primary.indexOfFirst { it.marker == APP2 && JpegStrip.payload(source, it).startsWith(MPF) }
                if (mpf < 0) throw StripRejected("No MPF index")
                val old = primary.indexOfFirst { it.marker == APP1 && JpegStrip.payload(source, it).startsWith(EXIF_PREFIX) }
                if (primary.count { it.marker == APP1 && JpegStrip.payload(source, it).startsWith(EXIF_PREFIX) } > 1) {
                    throw StripRejected("Several EXIF segments")
                }
                val at = if (old >= 0) old else if (primary[1].marker == APP0) 2 else 1
                if (at >= mpf) throw StripRejected("EXIF would follow the MPF index")
                val from = primary[at].start
                val resume = if (old >= 0) primary[old].end else from
                val segment = ByteWriter().u8(0xFF).u8(APP1).u16(exif.size + 2).bytes(exif).toByteArray()
                RandomAccessFile(temporary, "rw").use { output ->
                    val channel = output.channel
                    channel.truncate(0)
                    source.copyRange(channel, 0, from)
                    channel.writeFully(segment)
                    source.copyRange(channel, resume, source.size() - resume)
                    val delta = segment.size - (resume - from)
                    val moved = primary[mpf].start + delta
                    val payload = JpegStrip.payload(source, primary[mpf])
                    val sizeAt = primarySizeField(payload) ?: throw StripRejected("Unexpected MPF index")
                    channel.write(ByteBuffer.wrap(ByteWriter().u32(primary.last().end + delta).toByteArray()), moved + 4 + sizeAt)
                    channel.force(true)
                }
            }
            if (!temporary.renameTo(target)) throw IOException("Rename failed")
        } finally {
            temporary.delete()
        }
    }

    private fun primarySizeField(payload: ByteArray): Int? {
        val cursor = ArrayCursor(payload, MPF.size, payload.size)
        if (cursor.u16() != 0x4D4D || cursor.u16() != 42) return null
        cursor.at = MPF.size + cursor.u32().toInt()
        repeat(cursor.u16()) {
            val tag = cursor.u16()
            cursor.u16()
            cursor.u32()
            val value = cursor.u32()
            if (tag == 0xB002) return (MPF.size + value + 4).toInt().takeIf { it + 4 <= payload.size }
        }
        return null
    }

    private fun isoValues(payload: ByteArray): Boolean {
        val body = payload.size - ISO.size
        if (body < 5) return false
        val flags = payload[ISO.size + 4].toInt() and 0xff
        if (flags and 0x80.or(0x40).or(0x08).or(0x04).inv() != 0) return false
        val channels = if (flags and 0x80 != 0) 3 else 1
        val values = if (flags and 0x08 != 0) 4 + 8 + channels * 20 else 16 + channels * 40
        return body == 5 + values
    }
}
