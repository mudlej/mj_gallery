package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteCantOpenDatabaseException
import android.database.sqlite.SQLiteDatabaseLockedException
import android.database.sqlite.SQLiteDiskIOException
import android.database.sqlite.SQLiteException
import android.database.sqlite.SQLiteFullException
import android.database.sqlite.SQLiteReadOnlyDatabaseException
import android.database.sqlite.SQLiteTableLockedException
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalCoroutinesApi::class)
class MutationObservationRecoveryTest {
    @Test fun knownStorageFailuresPreserveLastResultAndRetryOnlyOnRequest() = runTest {
        for (failure in listOf(SQLiteDiskIOException(), SQLiteFullException(), SQLiteCantOpenDatabaseException(),
            SQLiteDatabaseLockedException(), SQLiteTableLockedException(), SQLiteReadOnlyDatabaseException())) {
            var diagnostics = 0
            var attempts = 0
            val recovery = MutationObservationRecovery { diagnostics++ }
            val seen = mutableListOf<Int>()
            val collecting = backgroundScope.launch {
                recovery.guard(flow {
                    attempts++
                    if (attempts == 1) { emit(7); throw failure }
                    emit(8)
                    awaitCancellation()
                }).collect { seen += it }
            }
            runCurrent()
            assertEquals(listOf(7), seen)
            assertEquals(1, attempts)
            assertEquals(1, diagnostics)
            assertEquals(MutationFailure.STORAGE_UNAVAILABLE, recovery.failure.value)
            recovery.retry()
            runCurrent()
            assertEquals(listOf(7, 8), seen)
            assertEquals(2, attempts)
            assertNull(recovery.failure.value)
            collecting.cancel()
            runCurrent()
        }
    }

    @Test fun initialFailureDoesNotInventEmptyJournalAndOneHealthyObserverCannotClearAnotherFailure() = runTest {
        val recovery = MutationObservationRecovery {}
        val seen = mutableListOf<List<String>>()
        val failed = backgroundScope.launch {
            recovery.guard(flow<List<String>> { throw SQLiteDiskIOException() }).collect { seen += it }
        }
        runCurrent()
        val healthy = backgroundScope.launch {
            recovery.guard(flow { emit(listOf("known")); awaitCancellation() }).collect()
        }
        runCurrent()
        assertTrue(seen.isEmpty())
        assertEquals(MutationFailure.STORAGE_UNAVAILABLE, recovery.failure.value)
        failed.cancel()
        runCurrent()
        assertNull(recovery.failure.value)
        healthy.cancel()
    }

    @Test fun schemaDefectsAndCancellationPropagateWithoutStorageSubstitution() = runTest {
        val recovery = MutationObservationRecovery { error("must not classify a defect as storage loss") }
        for (failure in listOf(SQLiteException("bad schema"), CancellationException("cancelled"))) {
            var observed: Throwable? = null
            try { recovery.guard(flow<Int> { throw failure }).first() }
            catch (actual: Throwable) { observed = actual }
            assertSame(failure, observed)
            assertNull(recovery.failure.value)
        }
    }
}
