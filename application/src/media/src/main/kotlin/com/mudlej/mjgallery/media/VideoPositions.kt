package com.mudlej.mjgallery.media

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Base64
import java.util.concurrent.Executor

enum class VideoResumePolicy { UNTIL_EXIT, RESTART, REMEMBER, DISABLED }

internal class VideoPositions(private val durable: DurableVideoPositions) {
    private val session = HashMap<MediaKey, Long>()

    val durableReady: Boolean get() = durable.ready

    fun choose(policy: VideoResumePolicy) {
        when (policy) {
            VideoResumePolicy.REMEMBER -> durable.load()
            VideoResumePolicy.UNTIL_EXIT, VideoResumePolicy.RESTART -> durable.clear()
            VideoResumePolicy.DISABLED -> Unit
        }
    }

    fun start(policy: VideoResumePolicy, key: MediaKey, durationMs: Long): Long = when (policy) {
        VideoResumePolicy.UNTIL_EXIT -> session[key] ?: 0
        VideoResumePolicy.RESTART, VideoResumePolicy.DISABLED -> 0
        VideoResumePolicy.REMEMBER -> (durable[key] ?: session[key] ?: 0).takeIf { durationMs <= 0 || it < durationMs } ?: 0
    }

    fun record(policy: VideoResumePolicy, key: MediaKey, positionMs: Long) {
        when (policy) {
            VideoResumePolicy.UNTIL_EXIT -> session[key] = positionMs
            VideoResumePolicy.RESTART -> session.remove(key)
            VideoResumePolicy.REMEMBER -> {
                session[key] = positionMs
                durable.put(key, positionMs)
            }
            VideoResumePolicy.DISABLED -> Unit
        }
    }

    fun whenDurableReady(executor: Executor, action: () -> Unit) = durable.whenReady(executor, action)
}

internal class DurableVideoPositions(
    location: () -> File,
    private val io: Executor,
    private val limit: Int = 200,
) {
    private val file by lazy(location)
    private val lock = Any()
    private val entries = LinkedHashMap<MediaKey, Long>()
    private val waiting = ArrayList<Pair<Executor, () -> Unit>>()
    private var loading = false
    private var loaded = false
    private var writeQueued = false

    val ready: Boolean get() = synchronized(lock) { loaded }

    operator fun get(key: MediaKey): Long? = synchronized(lock) { entries[key] }

    fun load() {
        synchronized(lock) {
            if (loaded || loading) return
            loading = true
        }
        io.execute {
            val stored = read()
            val ready = synchronized(lock) {
                if (loaded) return@execute
                val recent = LinkedHashMap(entries)
                entries.clear()
                stored.forEach { (key, position) -> if (key !in recent) entries[key] = position }
                entries.putAll(recent)
                trim()
                loaded = true
                loading = false
                writeQueued = recent.isNotEmpty()
                waiting.toList().also { waiting.clear() }
            }
            if (synchronized(lock) { writeQueued }) write()
            ready.forEach { (executor, action) -> executor.execute(action) }
        }
    }

    fun put(key: MediaKey, positionMs: Long) {
        synchronized(lock) {
            if (positionMs <= 0) {
                if (!loaded || entries.remove(key) == null) return
            } else {
                if (entries[key] == positionMs) return
                entries.remove(key)
                entries[key] = positionMs
                trim()
            }
            if (!loaded || writeQueued) return
            writeQueued = true
        }
        io.execute(::write)
    }

    fun clear() {
        val ready = synchronized(lock) {
            if (loaded && entries.isEmpty()) return
            entries.clear()
            loaded = true
            loading = false
            waiting.toList().also { waiting.clear() }
        }
        io.execute { file.delete() }
        ready.forEach { (executor, action) -> executor.execute(action) }
    }

    fun whenReady(executor: Executor, action: () -> Unit) {
        synchronized(lock) {
            if (!loaded) {
                waiting += executor to action
                return
            }
        }
        executor.execute(action)
    }

    private fun trim() {
        val oldest = entries.keys.iterator()
        while (entries.size > limit && oldest.hasNext()) {
            oldest.next()
            oldest.remove()
        }
    }

    private fun read(): List<Pair<MediaKey, Long>> = try {
        if (!file.isFile) emptyList() else file.readLines().mapNotNull { line ->
            val parts = line.split(' ')
            val key = parts.getOrNull(0)?.let(::decodeKey)
            val position = parts.getOrNull(1)?.toLongOrNull()?.takeIf { it > 0 }
            if (parts.size == 2 && key != null && position != null) key to position else null
        }
    } catch (_: IOException) {
        emptyList()
    } catch (_: SecurityException) {
        emptyList()
    }

    private fun write() {
        val snapshot = synchronized(lock) {
            writeQueued = false
            entries.map { (key, position) -> "${encodeKey(key)} $position" }
        }
        try {
            if (snapshot.isEmpty()) {
                file.delete()
                return
            }
            file.parentFile?.mkdirs()
            val pending = File(file.path + ".tmp")
            pending.writeText(snapshot.joinToString("\n", postfix = "\n"))
            Files.move(pending.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {
        } catch (_: SecurityException) {
        }
    }

    private fun encodeKey(key: MediaKey): String = Base64.getEncoder().encodeToString(MediaKeyCodec().encode(key))

    private fun decodeKey(encoded: String): MediaKey? = try {
        MediaKeyCodec().decode(Base64.getDecoder().decode(encoded)).getOrNull()
    } catch (_: IllegalArgumentException) {
        null
    }
}
