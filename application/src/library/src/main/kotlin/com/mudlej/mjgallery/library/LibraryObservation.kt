package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.keepScreenTablesObserved
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope

@Singleton
class LibraryObservation @Inject internal constructor(private val database: LibraryDatabase) {
    private val started = AtomicBoolean(false)

    fun start(scope: CoroutineScope) {
        if (started.compareAndSet(false, true)) database.keepScreenTablesObserved(scope)
    }
}
