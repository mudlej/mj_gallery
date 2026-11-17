package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.diagnostics.DiagnosticComponent
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticExternalFailureCode
import com.mudlej.mjgallery.diagnostics.DiagnosticSeverity
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.keepScreenTablesObserved
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope

@Singleton
class LibraryObservation @Inject internal constructor(
    private val database: LibraryDatabase,
    private val diagnostics: DiagnosticSink,
) {
    private val started = AtomicBoolean(false)

    fun start(scope: CoroutineScope) {
        if (started.compareAndSet(false, true)) database.keepScreenTablesObserved(scope, diagnostics::recordStorageFailure)
    }
}

internal val IGNORED_DIAGNOSTICS = object : DiagnosticSink {
    override fun record(event: DiagnosticEvent) = Unit
}

internal fun DiagnosticSink.recordStorageFailure() = record(
    DiagnosticEvent.ExternalFailure(
        DiagnosticComponent.DATABASE, DiagnosticExternalFailureCode.STORAGE_UNAVAILABLE, DiagnosticSeverity.WARNING,
        checkNotNull(DiagnosticId.create(UUID.randomUUID().toString()).getOrNull()),
    ),
)
