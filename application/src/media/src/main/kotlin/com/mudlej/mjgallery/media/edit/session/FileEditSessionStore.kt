package com.mudlej.mjgallery.media.edit.session

import com.mudlej.mjgallery.media.edit.ContentHash
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
class FileEditSessionStore(
    private val root: () -> File,
    writer: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1),
    private val now: () -> Long = System::currentTimeMillis,
    private val limit: Int = EDIT_SESSION_HISTORY_LIMIT,
    private val maxAgeMs: Long = EDIT_SESSION_MAX_AGE_MS,
    private val sizeCap: Long = EDIT_SESSION_SIZE_CAP,
) : EditSessionStore {
    constructor(root: File, writer: CoroutineDispatcher = Dispatchers.IO.limitedParallelism(1)) : this({ root }, writer)

    private val scope = CoroutineScope(SupervisorJob() + writer)
    private val queue = Channel<() -> Unit>(Channel.UNLIMITED)
    private val consumer by lazy {
        scope.launch {
            for (work in queue) {
                try {
                    work()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                }
            }
        }
    }
    private val active: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val logs = HashMap<String, Log>()
    private val broken = HashSet<String>()

    private class Span(val offset: Int, val length: Int)

    private class Log(var size: Long, val line: HistoryLine<Span>)

    override fun start(): String = UUID.randomUUID().toString().also { active += it }

    override fun resume(id: String) {
        if (valid(id)) active += id
    }

    override fun append(id: String, position: Int, encode: () -> ByteArray) = enqueue {
        if (valid(id) && id !in broken) try {
            appendNow(id, position, encode())
        } catch (failure: IOException) {
            broken += id
            logs.remove(id)
            log(id).delete()
            throw failure
        }
    }

    override suspend fun put(id: String, bytes: ByteArray): ContentHash? = call {
        if (!valid(id)) return@call null
        val hash = ContentHash(sha256(bytes))
        val target = item(id, hash)
        if (target.isFile && target.length() == bytes.size.toLong()) return@call hash
        val items = checkNotNull(target.parentFile).apply { mkdirs() }
        val temporary = File(items, "${hash.hex}$TEMPORARY")
        try {
            FileOutputStream(temporary).use { out ->
                out.write(bytes)
                out.fd.sync()
            }
            if (!temporary.renameTo(target)) throw IOException("rename")
            hash
        } catch (_: IOException) {
            temporary.delete()
            null
        }
    }

    override suspend fun content(id: String, hash: ContentHash): ByteArray? = call {
        val file = item(id, hash)
        if (!valid(id) || !file.isFile) null else file.readBytes().takeIf { sha256(it) == hash.hex }
    }

    override suspend fun <T : Any> read(id: String, decode: (ByteArray) -> T?): EditSessionRead<T> = call {
        if (!valid(id)) return@call EditSessionRead.Missing
        val file = log(id)
        if (!file.isFile) return@call EditSessionRead.Missing
        val bytes = file.readBytes()
        val log = scanned(file, bytes) ?: return@call EditSessionRead.Corrupt
        if (log.line.size == 0) return@call EditSessionRead.Missing
        val entries = log.line.entries().map { (position, span) ->
            position to (decode(bytes.copyOfRange(span.offset, span.offset + span.length)) ?: return@call EditSessionRead.Corrupt)
        }
        logs[id] = log
        File(file.parentFile, ITEMS).listFiles { it.name.endsWith(TEMPORARY) }?.forEach(File::delete)
        EditSessionRead.Restored(entries, log.size < bytes.size)
    }

    private fun scanned(file: File, bytes: ByteArray): Log? {
        val scan = EditHistoryLog.scan(bytes) as? EditHistoryLog.Scan.Valid ?: return null
        val line = HistoryLine<Span>(limit)
        for (frame in scan.frames) {
            if (!line.append(frame.position, Span(frame.offset, frame.length))) return null
        }
        if (scan.torn) RandomAccessFile(file, "rw").use { it.setLength(scan.end.toLong()) }
        return Log(scan.end.toLong(), line)
    }

    override suspend fun missing(id: String, hashes: Collection<ContentHash>): Set<ContentHash> = call {
        hashes.filterTo(HashSet()) { !valid(id) || !item(id, it).isFile }
    }

    override fun end(id: String, discard: Boolean) {
        active -= id
        if (discard && valid(id)) enqueue {
            logs.remove(id)
            File(root(), id).deleteRecursively()
        }
        sweep()
    }

    override fun sweep() = enqueue {
        val sessions = root().listFiles { file -> file.isDirectory }.orEmpty()
            .map { Session(it, newest(it), size(it)) }
        val time = now()
        var total = sessions.sumOf { it.bytes }
        val idle = sessions.filter { it.folder.name !in active }.sortedBy { it.touched }
        for (session in idle) {
            if (time - session.touched <= maxAgeMs && total <= sizeCap) continue
            logs.remove(session.folder.name)
            if (session.folder.deleteRecursively()) total -= session.bytes
        }
    }

    override suspend fun idle() = call { }

    private class Session(val folder: File, val touched: Long, val bytes: Long)

    private fun appendNow(id: String, position: Int, entry: ByteArray) {
        val file = log(id)
        val log = logs.getOrPut(id) {
            checkNotNull(file.parentFile).mkdirs()
            (if (file.isFile) scanned(file, file.readBytes()) else null) ?: Log(0, HistoryLine(limit))
        }
        if (log.size == 0L) {
            write(file, EditHistoryLog.header(), append = false)
            log.size = EditHistoryLog.HEADER_BYTES.toLong()
        }
        val frame = EditHistoryLog.frame(position, entry)
        if (!log.line.append(position, Span(log.size.toInt() + FRAME_HEAD + 4, entry.size))) throw IOException("position $position")
        write(file, frame, append = true)
        log.size += frame.size
        val live = log.line.values.sumOf { it.length + FRAME_HEAD + 4L }
        if (log.size > COMPACT_MINIMUM && log.size > COMPACT_FACTOR * live) compact(id, file, log)
    }

    private fun compact(id: String, file: File, log: Log) {
        val bytes = file.readBytes()
        val temporary = File(file.parentFile, "$LOG$TEMPORARY")
        val line = HistoryLine<Span>(limit)
        var size = EditHistoryLog.HEADER_BYTES.toLong()
        FileOutputStream(temporary).use { out ->
            out.write(EditHistoryLog.header())
            for ((position, span) in log.line.entries()) {
                val frame = EditHistoryLog.frame(position, bytes.copyOfRange(span.offset, span.offset + span.length))
                out.write(frame)
                line.append(position, Span(size.toInt() + FRAME_HEAD + 4, span.length))
                size += frame.size
            }
            out.fd.sync()
        }
        if (!temporary.renameTo(file)) {
            temporary.delete()
            return
        }
        logs[id] = Log(size, line)
    }

    private fun write(file: File, bytes: ByteArray, append: Boolean) {
        FileOutputStream(file, append).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
    }

    private fun enqueue(work: () -> Unit) {
        consumer
        queue.trySend(work)
    }

    private suspend fun <T> call(work: () -> T): T {
        val result = CompletableDeferred<T>()
        enqueue {
            try {
                result.complete(work())
            } catch (failure: Throwable) {
                result.completeExceptionally(failure)
            }
        }
        return result.await()
    }

    private fun log(id: String) = File(File(root(), id), LOG)

    private fun item(id: String, hash: ContentHash) = File(File(File(root(), id), ITEMS), hash.hex)

    private fun newest(folder: File): Long = folder.walkTopDown().maxOf { it.lastModified() }

    private fun size(folder: File): Long = folder.walkTopDown().filter { it.isFile }.sumOf { it.length() }

    private fun valid(id: String) = ID.matches(id)

    private companion object {
        const val LOG = "history.log"
        const val ITEMS = "items"
        const val TEMPORARY = ".tmp"
        const val FRAME_HEAD = 8
        const val COMPACT_FACTOR = 3
        const val COMPACT_MINIMUM = 256L shl 10
        val ID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
