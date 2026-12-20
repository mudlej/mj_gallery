package com.mudlej.mjgallery.media.edit

import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.media.edit.gif.GifBytes
import com.mudlej.mjgallery.media.edit.gif.GifLimits
import com.mudlej.mjgallery.media.edit.gif.GifTrim
import com.mudlej.mjgallery.media.edit.gif.toAnimatedFailure
import com.mudlej.mjgallery.media.privacy.ImageContainer
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull

data class InboxLimits(
    val photoBytes: Long = 256L shl 20,
    val videoBytes: Long = 4L shl 30,
    val reserveBytes: Long = 256L shl 20,
    val headBytes: Int = 1 shl 20,
    val openMillis: Long = 120_000,
    val stallMillis: Long = 30_000,
) {
    fun cap(kind: MediaKind) = if (kind == MediaKind.IMAGE) photoBytes else videoBytes
}

enum class ImportRefusal { TOO_LARGE, NO_SPACE, FORMAT, FAILED, STALLED }

interface ImportSource {
    fun open(): InputStream
    fun abort()
}

internal sealed interface CopyResult {
    data class Copied(val bytes: Long, val kind: MediaKind) : CopyResult
    data class Refused(val reason: ImportRefusal, val capBytes: Long = 0) : CopyResult
}

internal class InboxCopy(
    private val limits: InboxLimits,
    private val freeBytes: () -> Long,
    private val sniff: (File) -> MediaKind?,
    private val worker: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 },
) {
    private class Stop(val result: CopyResult.Refused) : RuntimeException(null, null, false, false)

    suspend fun copy(source: ImportSource, target: File, onProgress: (Long) -> Unit): CopyResult {
        val copied = AtomicLong(0)
        val opened = AtomicBoolean(false)
        val activity = AtomicLong(now())
        val stream = AtomicReference<InputStream?>()
        val scope = CoroutineScope(SupervisorJob() + worker)
        val work = scope.async { run(source, target, copied, opened, activity, stream) { isActive } }
        var finished = false
        try {
            while (true) {
                val result = withTimeoutOrNull(POLL_MILLIS) { work.await() }
                if (result != null) {
                    finished = result is CopyResult.Copied
                    return result
                }
                onProgress(copied.get())
                val idle = now() - activity.get()
                if (idle > if (opened.get()) limits.stallMillis else limits.openMillis) return CopyResult.Refused(ImportRefusal.STALLED)
            }
        } finally {
            if (!finished) {
                scope.cancel()
                source.abort()
                runCatching { stream.get()?.close() }
                target.delete()
            }
        }
    }

    private fun run(source: ImportSource, target: File, copied: AtomicLong, opened: AtomicBoolean, activity: AtomicLong,
        stream: AtomicReference<InputStream?>, active: () -> Boolean): CopyResult = try {
        copyOnce(source, target, copied, opened, activity, stream, active)
    } finally {
        if (!active()) target.delete()
    }

    private fun copyOnce(source: ImportSource, target: File, copied: AtomicLong, opened: AtomicBoolean, activity: AtomicLong,
        stream: AtomicReference<InputStream?>, active: () -> Boolean): CopyResult {
        if (freeBytes() < limits.reserveBytes) return CopyResult.Refused(ImportRefusal.NO_SPACE)
        val input = try {
            source.open()
        } catch (_: IOException) {
            return CopyResult.Refused(ImportRefusal.FAILED)
        } catch (_: SecurityException) {
            return CopyResult.Refused(ImportRefusal.FAILED)
        } catch (_: IllegalArgumentException) {
            return CopyResult.Refused(ImportRefusal.FAILED)
        } catch (_: IllegalStateException) {
            return CopyResult.Refused(ImportRefusal.FAILED)
        } catch (_: UnsupportedOperationException) {
            return CopyResult.Refused(ImportRefusal.FAILED)
        }
        stream.set(input)
        if (!active()) {
            runCatching { input.close() }
            return CopyResult.Refused(ImportRefusal.FAILED)
        }
        opened.set(true)
        activity.set(now())
        return try {
            input.use { FileOutputStream(target).use { output -> transfer(input, output, target, copied, activity, active) } }
        } catch (stop: Stop) {
            stop.result
        } catch (_: IOException) {
            CopyResult.Refused(if (freeBytes() < limits.reserveBytes) ImportRefusal.NO_SPACE else ImportRefusal.FAILED)
        } catch (_: RuntimeException) {
            CopyResult.Refused(ImportRefusal.FAILED)
        }
    }

    private fun transfer(input: InputStream, output: FileOutputStream, target: File, copied: AtomicLong, activity: AtomicLong,
        active: () -> Boolean): CopyResult {
        val buffer = ByteArray(BUFFER)
        var kind: MediaKind? = null
        var gif = false
        var checked = 0L
        while (true) {
            if (!active()) throw Stop(CopyResult.Refused(ImportRefusal.FAILED))
            val read = input.read(buffer)
            if (read == 0) continue
            activity.set(now())
            if (read < 0) break
            output.write(buffer, 0, read)
            val total = copied.addAndGet(read.toLong())
            if (kind == null && total >= limits.headBytes) {
                kind = sniffed(output, target)
                gif = isGif(target)
            }
            if (kind != null) {
                val cap = if (gif) GifLimits().maxBytes else limits.cap(kind)
                if (total > cap) throw Stop(CopyResult.Refused(ImportRefusal.TOO_LARGE, cap))
            }
            if (total - checked >= SPACE_STEP) {
                checked = total
                if (freeBytes() < limits.reserveBytes) throw Stop(CopyResult.Refused(ImportRefusal.NO_SPACE))
            }
        }
        val total = copied.get()
        val found = kind ?: sniffed(output, target)
        val gifFound = found == MediaKind.IMAGE && (gif || isGif(target))
        val cap = if (gifFound) GifLimits().maxBytes else limits.cap(found)
        if (total > cap) throw Stop(CopyResult.Refused(ImportRefusal.TOO_LARGE, cap))
        if (gifFound) gifRefusal(target)?.let { throw Stop(it) }
        if (freeBytes() < limits.reserveBytes) throw Stop(CopyResult.Refused(ImportRefusal.NO_SPACE))
        output.flush()
        output.fd.sync()
        return CopyResult.Copied(total, found)
    }

    private fun isGif(file: File): Boolean = try {
        FileInputStream(file).use { ImageContainer.sniff(it.channel) == ImageContainer.GIF }
    } catch (_: IOException) {
        false
    }

    private fun gifRefusal(file: File): CopyResult.Refused? = try {
        val failure: AnimatedFailure? = FileInputStream(file).use { input ->
            GifTrim.read(GifBytes.of(input.channel), GifLimits()).fold(
                { error -> error.toAnimatedFailure() },
                { facts ->
                    val frames = facts.timeline
                    if (frames == null || frames.steps < 2) AnimatedFailure.NOT_ANIMATED else null
                },
            )
        }
        when (failure) {
            null -> null
            AnimatedFailure.TOO_LARGE -> CopyResult.Refused(ImportRefusal.TOO_LARGE, GifLimits().maxBytes)
            else -> CopyResult.Refused(ImportRefusal.FORMAT)
        }
    } catch (_: IOException) {
        CopyResult.Refused(ImportRefusal.FORMAT)
    }

    private fun sniffed(output: FileOutputStream, target: File): MediaKind {
        output.flush()
        return sniff(target) ?: throw Stop(CopyResult.Refused(ImportRefusal.FORMAT))
    }

    private companion object {
        const val BUFFER = 256 * 1024
        const val SPACE_STEP = 8L shl 20
        const val POLL_MILLIS = 250L
    }
}

private val RESERVED = Regex("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])")
private val FORBIDDEN = setOf('/', '\\', ':', '*', '?', '"', '<', '>', '|')
private const val NAME_LIMIT = 100
const val IMPORT_DEFAULT_NAME = "MJ_import"

fun sanitizeImportName(raw: String?, extension: String): String {
    val leaf = raw.orEmpty().substringAfterLast('/').substringAfterLast('\\')
    val cleaned = buildString {
        var index = 0
        while (index < leaf.length) {
            val point = leaf.codePointAt(index)
            index += Character.charCount(point)
            val type = Character.getType(point)
            when {
                Character.isWhitespace(point) || Character.isSpaceChar(point) -> append(' ')
                type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt() || type == Character.SURROGATE.toInt() ||
                    type == Character.PRIVATE_USE.toInt() || type == Character.UNASSIGNED.toInt() -> Unit
                point < 0x10000 && point.toChar() in FORBIDDEN -> append('_')
                else -> appendCodePoint(point)
            }
        }
    }
    val visible = cleaned.trimStart('.', ' ')
    val dot = visible.lastIndexOf('.')
    var base = (if (dot > 0) visible.substring(0, dot) else visible).trim().trimEnd('.', ' ')
    base = base.replace(Regex(" {2,}"), " ")
    if (base.codePointCount(0, base.length) > NAME_LIMIT) base = base.substring(0, base.offsetByCodePoints(0, NAME_LIMIT)).trimEnd('.', ' ')
    if (base.isEmpty() || base.matches(RESERVED)) base = IMPORT_DEFAULT_NAME
    val suffix = extension.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }.take(5)
    return if (suffix.isEmpty()) base else "$base.$suffix"
}
