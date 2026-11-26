package com.mudlej.mjgallery.media.edit.webp

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.media.privacy.copyRange
import com.mudlej.mjgallery.media.privacy.readFully
import com.mudlej.mjgallery.media.privacy.writeAt
import com.mudlej.mjgallery.media.privacy.writeFully
import com.mudlej.mjgallery.media.webp.WebpCanvas
import com.mudlej.mjgallery.media.webp.WebpCompositor
import com.mudlej.mjgallery.media.webp.WebpError
import com.mudlej.mjgallery.media.webp.WebpFacts
import com.mudlej.mjgallery.media.webp.WebpFrameInfo
import com.mudlej.mjgallery.media.webp.WebpFrames
import com.mudlej.mjgallery.media.webp.WebpProblem
import com.mudlej.mjgallery.media.webp.differenceBounds
import com.mudlej.mjgallery.media.webp.isKeyFrame
import com.mudlej.mjgallery.media.webp.samePicture
import java.nio.channels.FileChannel
import java.security.MessageDigest

internal class WebpSource(val channel: FileChannel, val layout: WebpLayout, val frames: WebpFrames) {
    val facts: WebpFacts get() = frames.facts
}

internal data class WebpWritten(val bytes: Long, val rebuilt: Int)

internal object WebpTrim {
    fun write(source: WebpSource, kept: IntRange, metadata: EditMetadataPolicy, output: FileChannel,
        encode: (IntArray, Int, Int) -> ByteArray?): Either<WebpError, WebpWritten> = try {
        Writer(source, kept, metadata, output, encode).run().right()
    } catch (failure: Failure) {
        failure.error.left()
    }

    fun verify(source: WebpSource, kept: IntRange, metadata: EditMetadataPolicy, output: WebpSource): Either<WebpError, Unit> {
        val facts = source.facts
        val out = output.facts
        fun mismatch(what: String) = WebpError(WebpProblem.MISMATCH, what).left()
        if (out.width != facts.width || out.height != facts.height) return mismatch("canvas")
        if (out.loopCount != facts.loopCount || out.background != facts.background || !out.animated) return mismatch("animation")
        if (out.frames.size != kept.count()) return mismatch("frame count")
        if (kept.withIndex().any { (index, frame) -> out.frames[index].durationMs != facts.frames[frame].durationMs }) return mismatch("durations")
        if (!metadataKept(source, output, metadata)) return mismatch("metadata")
        val left = WebpCompositor(source.frames)
        val right = WebpCompositor(output.frames)
        for ((index, frame) in kept.withIndex()) {
            val expected = left.picture(frame) ?: return WebpError(WebpProblem.MALFORMED, "source frame $frame").left()
            val actual = right.picture(index) ?: return WebpError(WebpProblem.MALFORMED, "output frame $index").left()
            if (!samePicture(expected, actual)) return mismatch("picture $index")
        }
        return Unit.right()
    }

    private fun metadataKept(source: WebpSource, output: WebpSource, metadata: EditMetadataPolicy): Boolean {
        val expected = source.layout.metadata.filter { metadata == EditMetadataPolicy.KEEP || it.id in ALWAYS_KEPT }
        val actual = output.layout.metadata
        if (expected.map { it.id } != actual.map { it.id }) return false
        if (expected.zip(actual).any { (left, right) -> digest(source.channel, left) != digest(output.channel, right) }) return false
        val flags = output.channel.readFully(output.layout.vp8x.dataStart, 1)[0].toInt()
        fun has(id: String) = actual.any { it.id == id }
        return (flags and WebpFacts.ICC_FLAG != 0) == has(WebpLayout.ICCP) && (flags and WebpFacts.EXIF_FLAG != 0) == has(WebpLayout.EXIF) &&
            (flags and WebpFacts.XMP_FLAG != 0) == has(WebpLayout.XMP)
    }

    private fun digest(channel: FileChannel, chunk: RiffChunk): String {
        val digest = MessageDigest.getInstance("SHA-256")
        var at = chunk.dataStart
        val end = chunk.dataStart + chunk.size
        while (at < end) {
            val step = minOf(end - at, 1L shl 16).toInt()
            digest.update(channel.readFully(at, step))
            at += step
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private val ALWAYS_KEPT = setOf(WebpLayout.ICCP, WebpLayout.ANIM)

    private class Failure(val error: WebpError) : RuntimeException(null, null, false, false)

    private class Writer(
        private val source: WebpSource,
        private val kept: IntRange,
        private val metadata: EditMetadataPolicy,
        private val output: FileChannel,
        private val encode: (IntArray, Int, Int) -> ByteArray?,
    ) {
        private val facts = source.facts
        private val width = facts.width
        private val height = facts.height
        private val pictures = WebpCompositor(source.frames)
        private val canvas = WebpCanvas(width, height)
        private val rollback = IntArray(width * height)
        private var emitted: WebpFrameInfo? = null
        private var emittedKey = false
        private var alpha = facts.flags and WebpFacts.ALPHA_FLAG != 0
        private var rebuilt = 0

        fun run(): WebpWritten {
            if (kept.isEmpty() || kept.first < 0 || kept.last >= facts.frames.size) fail(WebpProblem.MISMATCH, "range")
            output.position(0)
            output.truncate(0)
            output.writeFully(ByteArray(12))
            val vp8x = output.position()
            output.writeFully(source.channel.readFully(source.layout.vp8x.start, source.layout.vp8x.length.toInt()))
            val written = ArrayList<String>()
            source.layout.before.filter(::keeps).forEach { copy(it); written += it.id }
            var frame = kept.first
            var synced = first(frame)
            while (++frame <= kept.last) {
                if (synced) copyFrame(frame) else synced = next(frame)
            }
            source.layout.after.filter(::keeps).forEach { copy(it); written += it.id }
            val end = output.position()
            if (end - 8 > 0xffffffffL) fail(WebpProblem.TOO_LARGE, "output over 4 GiB")
            val flags = WebpFacts.ANIMATION_FLAG or (if (alpha) WebpFacts.ALPHA_FLAG else 0) or
                (if (WebpLayout.ICCP in written) WebpFacts.ICC_FLAG else 0) or (if (WebpLayout.EXIF in written) WebpFacts.EXIF_FLAG else 0) or
                (if (WebpLayout.XMP in written) WebpFacts.XMP_FLAG else 0)
            output.writeAt(byteArrayOf(flags.toByte(), 0, 0, 0), vp8x + 8)
            output.writeAt(byteArrayOf('R'.code.toByte(), 'I'.code.toByte(), 'F'.code.toByte(), 'F'.code.toByte()) +
                le32(end - 8) + byteArrayOf('W'.code.toByte(), 'E'.code.toByte(), 'B'.code.toByte(), 'P'.code.toByte()), 0)
            return WebpWritten(end, rebuilt)
        }

        private fun keeps(chunk: RiffChunk) = metadata == EditMetadataPolicy.KEEP || chunk.id in ALWAYS_KEPT

        private fun first(index: Int): Boolean {
            val frame = facts.frames[index]
            val picture = picture(index)
            if (facts.keyFrames[index]) {
                canvas.step(frame, true, null) { source.frames.decode(index, it) } || fail(WebpProblem.MALFORMED, "frame $index")
                if (!samePicture(canvas.picture, picture)) fail(WebpProblem.MISMATCH, "first frame")
                copyFrame(index)
                emitted = frame
                emittedKey = true
            } else {
                val dispose = frame.disposeToBackground && frame.covers(width, height)
                rebuild(index, picture, intArrayOf(0, 0, width, height), dispose)
            }
            return synced(index)
        }

        private fun next(index: Int): Boolean {
            val frame = facts.frames[index]
            val picture = picture(index)
            val key = isKeyFrame(frame, emitted, emittedKey, width, height)
            System.arraycopy(canvas.disposed, 0, rollback, 0, rollback.size)
            val copied = canvas.step(frame, key, emitted) { source.frames.decode(index, it) } && samePicture(canvas.picture, picture)
            if (copied) {
                copyFrame(index)
                emitted = frame
                emittedKey = key
            } else {
                canvas.restore(rollback)
                val own = intArrayOf(frame.x, frame.y, frame.x + frame.width, frame.y + frame.height)
                val changed = differenceBounds(canvas.disposed, picture, width, height)
                val inside = changed == null || (changed[0] >= own[0] && changed[1] >= own[1] && changed[2] <= own[2] && changed[3] <= own[3])
                val rect = if (inside) own else intArrayOf(minOf(changed[0], own[0]) and 1.inv(), minOf(changed[1], own[1]) and 1.inv(),
                    maxOf(changed[2], own[2]), maxOf(changed[3], own[3]))
                rebuild(index, picture, rect, frame.disposeToBackground && inside)
            }
            return synced(index)
        }

        private fun synced(index: Int): Boolean {
            val frame = facts.frames[index]
            val shown = emitted ?: return false
            if (shown.x != frame.x || shown.y != frame.y || shown.width != frame.width || shown.height != frame.height ||
                shown.disposeToBackground != frame.disposeToBackground || emittedKey != facts.keyFrames[index]) return false
            val after = pictures.disposedAfter(index) ?: fail(WebpProblem.MALFORMED, "frame $index")
            return samePicture(canvas.disposed, after)
        }

        private fun rebuild(index: Int, picture: IntArray, rect: IntArray, dispose: Boolean) {
            val source = facts.frames[index]
            val rectWidth = rect[2] - rect[0]
            val rectHeight = rect[3] - rect[1]
            val pixels = IntArray(rectWidth * rectHeight)
            for (row in 0 until rectHeight) System.arraycopy(picture, (rect[1] + row) * width + rect[0], pixels, row * rectWidth, rectWidth)
            val translucent = pixels.any { it ushr 24 != 0xff }
            val frame = WebpFrameInfo(rect[0], rect[1], rectWidth, rectHeight, source.durationMs, dispose, true, translucent, 0, 0)
            val key = isKeyFrame(frame, emitted, emittedKey, width, height)
            canvas.step(frame, key, emitted) { target ->
                for (row in 0 until rectHeight) System.arraycopy(pixels, row * rectWidth, target, (rect[1] + row) * width + rect[0], rectWidth)
                true
            }
            if (!samePicture(canvas.picture, picture)) fail(WebpProblem.MISMATCH, "rebuilt frame $index")
            val encoded = encode(pixels, rectWidth, rectHeight) ?: fail(WebpProblem.NO_MEMORY, "encoder")
            val bitstream = losslessChunk(encoded)
            val extras = if (metadata == EditMetadataPolicy.KEEP) unknownFrameChunks(index) else emptyList()
            val size = WebpLayout.FRAME_HEADER + bitstream.size + extras.sumOf { it.length }
            output.writeFully(header(WebpLayout.ANMF, size))
            output.writeFully(AnmfHeader.of(frame).bytes)
            output.writeFully(bitstream)
            extras.forEach(::copy)
            emitted = frame
            emittedKey = key
            alpha = alpha || translucent
            rebuilt++
        }

        private fun copyFrame(index: Int) {
            val chunk = source.layout.frames[index]
            alpha = alpha || facts.frames[index].hasAlpha
            val extras = unknownFrameChunks(index)
            if (metadata == EditMetadataPolicy.KEEP || extras.isEmpty()) {
                copy(chunk)
                return
            }
            val data = WebpLayout.walk(source.channel, chunk.dataStart + WebpLayout.FRAME_HEADER, chunk.dataStart + chunk.size)
                .filter { it.id in WebpLayout.FRAME_DATA }
            val size = WebpLayout.FRAME_HEADER + data.sumOf { it.length }
            output.writeFully(header(WebpLayout.ANMF, size))
            output.writeFully(source.channel.readFully(chunk.dataStart, WebpLayout.FRAME_HEADER))
            data.forEach(::copy)
        }

        private fun unknownFrameChunks(index: Int): List<RiffChunk> {
            val chunk = source.layout.frames[index]
            return WebpLayout.walk(source.channel, chunk.dataStart + WebpLayout.FRAME_HEADER, chunk.dataStart + chunk.size)
                .filter { it.id !in WebpLayout.FRAME_DATA }
        }

        private fun picture(index: Int): IntArray = pictures.picture(index) ?: fail(WebpProblem.MALFORMED, "frame $index")

        private fun copy(chunk: RiffChunk) {
            val before = output.position()
            source.channel.copyRange(output, chunk.start, chunk.length)
            output.position(before + chunk.length)
        }

        private fun losslessChunk(file: ByteArray): ByteArray {
            if (file.size < 20 || WebpLayout.fourCc(file, 0) != "RIFF" || WebpLayout.fourCc(file, 8) != "WEBP") fail(WebpProblem.MISMATCH, "encoder output")
            val id = WebpLayout.fourCc(file, 12)
            val size = WebpLayout.u32(file, 16)
            val end = 20 + size + (size and 1)
            if (id != WebpLayout.VP8L || end != file.size.toLong()) fail(WebpProblem.MISMATCH, "encoder output $id")
            return file.copyOfRange(12, file.size)
        }

        private fun header(id: String, size: Long) = id.toByteArray(Charsets.US_ASCII) + le32(size)

        private fun le32(value: Long) = byteArrayOf(value.toByte(), (value ushr 8).toByte(), (value ushr 16).toByte(), (value ushr 24).toByte())

        private fun fail(problem: WebpProblem, detail: String): Nothing = throw Failure(WebpError(problem, detail))
    }
}
