package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteFullException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update

internal class MutationObservationRecovery(private val onStorageFailure: () -> Unit) {
    private val retryVersion = MutableStateFlow(0L)
    private val failedCollectors = mutableSetOf<Any>()
    private val mutableFailure = MutableStateFlow<MutationFailure?>(null)
    val failure: StateFlow<MutationFailure?> = mutableFailure.asStateFlow()

    fun retry() { retryVersion.update { it + 1L } }

    fun <T> guard(upstream: Flow<T>): Flow<T> = flow {
        val collector = Any()
        var version = retryVersion.value
        try {
            emitAll(upstream.onStart { version = retryVersion.value }
                .onEach { clearFailure(collector) }
                .retryWhen { failure, _ ->
                    if (failure !is SQLiteDiskIOException && failure !is SQLiteFullException &&
                        failure !is SQLiteCantOpenDatabaseException
                    ) return@retryWhen false
                    synchronized(failedCollectors) {
                        failedCollectors += collector
                        mutableFailure.value = MutationFailure.STORAGE_UNAVAILABLE
                    }
                    onStorageFailure()
                    retryVersion.first { it != version }
                    true
                })
        } finally {
            clearFailure(collector)
        }
    }

    private fun clearFailure(collector: Any) {
        synchronized(failedCollectors) {
            failedCollectors -= collector
            if (failedCollectors.isEmpty()) mutableFailure.value = null
        }
    }
}
