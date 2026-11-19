package com.mudlej.mjgallery.library

import arrow.core.Either
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class EditCommitRecoveryTest {
    @TempDir lateinit var root: File

    private suspend fun TestScope.diesAt(name: String, mode: EditCommitMode, vararg faults: Pair<String, Fault>,
        check: suspend EditCommitHarness.(RoomEditCommitCoordinator, com.mudlej.mjgallery.domain.diagnostics.OperationId) -> Unit) {
        with(EditCommitHarness(File(root, name).apply { mkdirs() })) {
            storage.faults += faults
            val dying = process()
            val id = commit(dying, mode)
            assertTrue(storage.dead, "$name did not die")
            assertFalse(state(dying, id).terminal, name)
            val next = process()
            advanceUntilIdle()
            check(next, id)
        }
    }

    @Test fun `save copy recovery at every boundary leaves no pending row, files or claim`() = runTest {
        val cases = listOf("digest" to Fault.DIE_BEFORE, "createCopy" to Fault.DIE_BEFORE, "createCopy" to Fault.DIE_AFTER,
            "writeCopy" to Fault.PARTIAL_DIE, "writeCopy" to Fault.DIE_AFTER, "publishCopy" to Fault.DIE_BEFORE)
        for ((step, fault) in cases) {
            diesAt("$step-$fault", EditCommitMode.SAVE_COPY, step to fault) { coordinator, id ->
                val failed = state(coordinator, id)
                assertEquals(EditCommitPhase.FAILED, failed.phase, step)
                assertEquals(EditCommitFailure.INTERRUPTED, failed.failure)
                assertTrue(storage.copies.isEmpty(), "$step $fault")
                assertOriginalIntact()
                assertClean()
            }
        }
    }

    @Test fun `a copy published just before death is finished, not removed`() = runTest {
        diesAt("published", EditCommitMode.SAVE_COPY, "publishCopy" to Fault.DIE_AFTER) { coordinator, id ->
            val done = state(coordinator, id)
            assertEquals(EditCommitPhase.DONE, done.phase)
            assertEquals(storage.copies.single().id, done.result!!.mediaStoreId)
            assertArrayEquals(edited, storage.copies.single().bytes)
            assertClean()
        }
    }

    @Test fun `replace recovery before the first written byte leaves the original untouched`() = runTest {
        for ((step, fault) in listOf("digest" to Fault.DIE_BEFORE, "backup" to Fault.DIE_BEFORE, "backup" to Fault.DIE_AFTER,
            "overwrite" to Fault.DIE_BEFORE)) {
            diesAt("$step-$fault", EditCommitMode.REPLACE, step to fault) { coordinator, id ->
                val failed = state(coordinator, id)
                assertEquals(EditCommitPhase.FAILED, failed.phase, step)
                assertEquals(EditCommitFailure.INTERRUPTED, failed.failure)
                assertTrue(failed.originalKept)
                assertOriginalIntact()
                assertEquals(10L, storage.generation)
                assertClean()
            }
        }
    }

    @Test fun `replace recovery after the staged bytes landed finishes verification`() = runTest {
        for ((step, fault) in listOf("overwrite" to Fault.DIE_AFTER, "verify" to Fault.DIE_BEFORE, "verify" to Fault.DIE_AFTER)) {
            diesAt("$step-$fault", EditCommitMode.REPLACE, step to fault) { coordinator, id ->
                val done = state(coordinator, id)
                assertEquals(EditCommitPhase.DONE, done.phase, step)
                assertArrayEquals(edited, storage.bytes)
                assertClean()
            }
        }
    }

    @Test fun `death while writing needs a restore, and restore brings the original back`() = runTest {
        diesAt("torn", EditCommitMode.REPLACE, "overwrite" to Fault.PARTIAL_DIE) { coordinator, id ->
            val stuck = state(coordinator, id)
            assertEquals(EditCommitPhase.NEEDS_RESTORE, stuck.phase)
            assertEquals(EditCommitFailure.INTERRUPTED, stuck.failure)
            assertFalse(stuck.originalKept)
            assertEquals(listOf(id), coordinator.interrupted().first().map { it.id })
            assertEquals(listOf(id.value), storage.operationDirectories())
            assertTrue(coordinator.restore(id) is Either.Right)
            val restored = state(coordinator, id)
            assertEquals(EditCommitPhase.FAILED, restored.phase)
            assertEquals(EditCommitFailure.INTERRUPTED, restored.failure)
            assertTrue(restored.originalKept)
            assertOriginalIntact()
            assertClean()
            assertEquals(Either.Left(EditCommitFailure.BUSY), coordinator.restore(id))
        }
    }

    @Test fun `death during a rollback is decided from the provider bytes`() = runTest {
        diesAt("rollback-torn", EditCommitMode.REPLACE, "overwrite" to Fault.PARTIAL_FAIL, "restore" to Fault.PARTIAL_DIE) { coordinator, id ->
            assertEquals(EditCommitPhase.NEEDS_RESTORE, state(coordinator, id).phase)
            assertTrue(coordinator.restore(id) is Either.Right)
            assertOriginalIntact()
            assertClean()
        }
        diesAt("rollback-written", EditCommitMode.REPLACE, "overwrite" to Fault.PARTIAL_FAIL, "restore" to Fault.DIE_AFTER) { coordinator, id ->
            assertEquals(EditCommitPhase.FAILED, state(coordinator, id).phase)
            assertTrue(state(coordinator, id).originalKept)
            assertOriginalIntact()
            assertClean()
        }
    }

    @Test fun `a denied restore stays restorable with its backup`() = runTest {
        diesAt("denied", EditCommitMode.REPLACE, "overwrite" to Fault.PARTIAL_DIE) { coordinator, id ->
            storage.writeDenied = true
            assertEquals(Either.Left(EditCommitFailure.WRITE_DENIED), coordinator.restore(id))
            assertEquals(EditCommitPhase.NEEDS_RESTORE, state(coordinator, id).phase)
            assertEquals(listOf(id.value), storage.operationDirectories())
            coordinator.acknowledge(id)
            assertEquals(EditCommitPhase.NEEDS_RESTORE, state(coordinator, id).phase)
            storage.writeDenied = false
            assertTrue(coordinator.restore(id) is Either.Right)
            assertOriginalIntact()
            assertClean()
        }
    }

    @Test fun `a source deleted elsewhere keeps its backup until acknowledged`() = runTest {
        with(EditCommitHarness(root)) {
            storage.faults["overwrite"] = Fault.PARTIAL_DIE
            val id = commit(process(), EditCommitMode.REPLACE)
            storage.present = false
            val coordinator = process()
            advanceUntilIdle()
            val stuck = state(coordinator, id)
            assertEquals(EditCommitPhase.NEEDS_RESTORE, stuck.phase)
            assertEquals(EditCommitFailure.SOURCE_UNAVAILABLE, stuck.failure)
            assertEquals(Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE), coordinator.restore(id))
            assertEquals(listOf(id.value), storage.operationDirectories())
            coordinator.acknowledge(id)
            val gone = state(coordinator, id)
            assertEquals(EditCommitPhase.FAILED, gone.phase)
            assertFalse(gone.originalKept)
            assertTrue(journal.rows.value.getValue(id.value).acknowledged)
            assertClean()
            assertTrue(coordinator.interrupted().first().isEmpty())
        }
    }
}
