package com.mudlej.mjgallery.library

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Singleton
internal class VolumeGateRegistry @Inject constructor() {
    private val gates = ConcurrentHashMap<String, Mutex>()
    private val replacements = ConcurrentHashMap<String, ReplacementFence>()

    suspend fun <T> withVolume(
        volumeName: String,
        replacement: ReplacementFence? = null,
        block: suspend () -> T,
    ): T = gates.computeIfAbsent(volumeName) { Mutex() }.withLock {
        replacements[volumeName]?.takeUnless { it === replacement }?.beforeCompetingWork()
        block()
    }

    fun openReplacement(volumeNames: Set<String>): ReplacementFence {
        val replacement = ReplacementFence(volumeNames)
        val registered = mutableListOf<String>()
        for (volume in volumeNames.sorted()) {
            val existing = replacements.putIfAbsent(volume, replacement)
            if (existing != null) {
                registered.forEach { replacements.remove(it, replacement) }
                error("Volume already has an active replacement: $volume")
            }
            registered += volume
        }
        return replacement
    }

    suspend fun <T> publishReplacement(
        replacement: ReplacementFence,
        block: suspend () -> T,
    ): T? {
        if (!replacement.beginPublication()) return null
        return try {
            block()
        } finally {
            closeReplacement(replacement)
        }
    }

    fun closeReplacement(replacement: ReplacementFence) {
        replacement.finish()
        replacement.volumeNames.forEach { replacements.remove(it, replacement) }
    }
}

internal class ReplacementFence internal constructor(internal val volumeNames: Set<String>) {
    private val state = AtomicReference(ReplacementState.OPEN)
    private val finished = CompletableDeferred<Unit>()

    suspend fun beforeCompetingWork() {
        while (true) when (state.get()) {
            ReplacementState.OPEN -> {
                if (state.compareAndSet(
                    ReplacementState.OPEN,
                    ReplacementState.INVALID,
                )) return
            }
            ReplacementState.PUBLISHING -> {
                finished.await()
                return
            }
            ReplacementState.INVALID, ReplacementState.FINISHED -> return
        }
    }

    fun beginPublication(): Boolean = state.compareAndSet(
        ReplacementState.OPEN,
        ReplacementState.PUBLISHING,
    )

    fun finish() {
        state.set(ReplacementState.FINISHED)
        finished.complete(Unit)
    }
}

private enum class ReplacementState { OPEN, INVALID, PUBLISHING, FINISHED }
