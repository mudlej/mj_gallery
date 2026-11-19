package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import androidx.room.withTransaction
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.media.NAME_SORT_KEY_VERSION
import com.mudlej.mjgallery.domain.media.mediaNameSortKey
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.NameSortKeyRow
import com.mudlej.mjgallery.library.db.TimelineDayAdvance
import com.mudlej.mjgallery.library.db.advancePresentationRevisionTransaction
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield

@Singleton
class NameSortKeyFill internal constructor(
    private val database: LibraryDatabase,
    private val state: StateFlow<LibraryState>,
    private val republish: suspend () -> Unit,
    private val worker: CoroutineDispatcher,
    private val settleMillis: Long,
    private val diagnostics: DiagnosticSink = IGNORED_DIAGNOSTICS,
) {
    @Inject internal constructor(
        database: LibraryDatabase,
        coordinator: LibraryCoordinator,
        @LibraryIo io: CoroutineDispatcher,
        diagnostics: DiagnosticSink,
    ) : this(database, coordinator.state, coordinator::republish, io, STARTUP_SETTLE_MILLIS, diagnostics)

    private val started = AtomicBoolean(false)

    fun start(scope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return
        scope.launch(worker) {
            state.first { it is LibraryState.Ready && !it.refreshing }
            delay(settleMillis)
            state.first { it is LibraryState.Ready && !it.refreshing }
            try {
                if (fill()) republish()
            } catch (_: SQLiteException) {
                diagnostics.recordStorageFailure()
            }
        }
    }

    internal suspend fun fill(): Boolean {
        val dao = database.nameSortKeyDao()
        if (dao.version() == NAME_SORT_KEY_VERSION) return false
        var changed = false
        var cursor: NameSortKeyRow? = null
        while (true) {
            val position = cursor
            val rows = if (position == null) dao.first(CHUNK) else dao.after(position.volumeName, position.kind, position.mediaStoreId, CHUNK)
            val stale = rows.mapNotNull { row ->
                mediaNameSortKey(row.displayName).takeIf { it != row.nameSortKey }?.let { row to it }
            }
            val last = rows.size < CHUNK
            for (batch in stale.chunked(WRITE_CHUNK)) {
                database.withTransaction {
                    val library = database.libraryDao()
                    library.setCollectionTriggers(false)
                    for ((row, key) in batch) {
                        if (dao.write(row.volumeName, row.kind, row.mediaStoreId, row.displayName, key) > 0) changed = true
                    }
                    library.setCollectionTriggers(true)
                }
                yield()
            }
            if (last) database.withTransaction {
                dao.writeVersion(NAME_SORT_KEY_VERSION)
                if (changed && database.libraryDao().accessState() != null) {
                    database.libraryDao().advancePresentationRevisionTransaction(TimelineDayAdvance.Unchanged)
                }
            }
            if (last) return changed
            cursor = rows.last()
        }
    }

    internal companion object {
        const val CHUNK = 1_000
        const val WRITE_CHUNK = 250
        const val STARTUP_SETTLE_MILLIS = 3_000L
    }
}
