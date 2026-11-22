package com.mudlej.mjgallery.library.db

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.room.Room
import androidx.room.RoomDatabase
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch

internal val LIBRARY_MIGRATIONS = arrayOf(
    MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7,
    MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14,
    MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21,
    MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26,
)

internal fun buildLibraryDatabase(context: Context, name: String = "mj-library.db"): LibraryDatabase {
    val readers = AtomicInteger()
    return Room.databaseBuilder(context, LibraryDatabase::class.java, name)
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .setQueryExecutor(Executors.newFixedThreadPool(READ_THREADS) { Thread(it, "mj-library-read-${readers.incrementAndGet()}") })
        .setTransactionExecutor(Executors.newSingleThreadExecutor { Thread(it, "mj-library-write") })
        .addCallback(COLLECTION_PROJECTION_CALLBACK)
        .addMigrations(*LIBRARY_MIGRATIONS)
        .build()
}

internal fun LibraryDatabase.keepScreenTablesObserved(scope: CoroutineScope, failed: () -> Unit = {}): Deferred<Unit> {
    val installed = CompletableDeferred<Unit>()
    scope.launch {
        try {
            invalidationTracker.createFlow(*SCREEN_TABLES).collect { installed.complete(Unit) }
        } catch (_: SQLiteException) {
            failed()
        }
    }
    return installed
}

private const val READ_THREADS = 4

internal val SCREEN_TABLES = arrayOf(
    "media_item", "hidden_item", "hidden_album", "access_state", "volume_checkpoint", "trash_item", "trash_state",
    "transfer_operation", "transfer_item", "edit_commit", "mutation_operation", "mutation_item", "mutation_batch",
    "memory_progress", "memory_seen_item", "memory_source_state", "memory_source_album",
)
