package com.mudlej.mjgallery.library

import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal class VolumeGateRegistry {
    private val gates = ConcurrentHashMap<String, Mutex>()

    suspend fun <T> withVolume(volumeName: String, block: suspend () -> T): T =
        gates.computeIfAbsent(volumeName) { Mutex() }.withLock { block() }
}
