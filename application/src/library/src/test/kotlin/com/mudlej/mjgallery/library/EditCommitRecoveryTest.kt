package com.mudlej.mjgallery.library

import arrow.core.Either
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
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
        before: EditCommitHarness.() -> Unit = {}, metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP,
        check: suspend EditCommitHarness.(RoomEditCommitCoordinator, com.mudlej.mjgallery.domain.diagnostics.OperationId) -> Unit) {
        with(EditCommitHarness(File(root, name).apply { mkdirs() })) {
            storage.faults += faults
            val dying = process()
            val id = commit(dying, mode, metadata = metadata)
            assertTrue(storage.dead, "$name did not die")
            assertFalse(state(dying, id).terminal, name)
            before()
            if (name.endsWith("unreadable") || name == "unresolvable") storage.unreadable = EditCommitFailure.PROVIDER_FAILED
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

    @Test fun `conversion recovery at every boundary removes the new item and never touches the original`() = runTest {
        val cases = listOf("digest" to Fault.DIE_BEFORE, "createCopy" to Fault.DIE_BEFORE, "createCopy" to Fault.DIE_AFTER,
            "writeCopy" to Fault.PARTIAL_DIE, "writeCopy" to Fault.DIE_AFTER, "publishCopy" to Fault.DIE_BEFORE)
        for ((step, fault) in cases) {
            diesAt("convert-$step-$fault", EditCommitMode.CONVERT, step to fault) { coordinator, id ->
                val failed = state(coordinator, id)
                assertEquals(EditCommitPhase.FAILED, failed.phase, step)
                assertEquals(EditCommitMode.CONVERT, failed.mode)
                assertEquals(EditCommitFailure.INTERRUPTED, failed.failure)
                assertTrue(failed.originalKept)
                assertTrue(storage.copies.isEmpty(), "$step $fault")
                assertFalse("write" in storage.calls || "backup" in storage.calls)
                assertOriginalIntact()
                assertEquals(10L, storage.generation)
                assertClean()
            }
        }
    }

    @Test fun `a conversion published just before death is confirmed and keeps its journaled policy`() = runTest {
        diesAt("convert-published", EditCommitMode.CONVERT, "publishCopy" to Fault.DIE_AFTER,
            metadata = EditMetadataPolicy.REMOVE) { coordinator, id ->
            val done = state(coordinator, id)
            assertEquals(EditCommitPhase.DONE, done.phase)
            assertTrue(done.originalKept)
            assertEquals(storage.copies.single().id, done.result!!.mediaStoreId)
            val row = journal.rows.value.getValue(id.value)
            assertEquals(Triple("REMOVE", "external_primary", "DCIM/Camera/"), Triple(row.metadataPolicy, row.targetVolume, row.targetPath))
            assertTrue("publishedCopy" in storage.calls)
            assertOriginalIntact()
            assertClean()
        }
    }

    @Test fun `replace recovery before the first written byte leaves the original untouched`() = runTest {
        for ((step, fault) in listOf("digest" to Fault.DIE_BEFORE, "backup" to Fault.DIE_BEFORE, "backup" to Fault.DIE_AFTER,
            "write" to Fault.DIE_BEFORE)) {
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
        for ((step, fault) in listOf("write" to Fault.DIE_AFTER, "verify" to Fault.DIE_BEFORE, "verify" to Fault.DIE_AFTER)) {
            diesAt("$step-$fault", EditCommitMode.REPLACE, step to fault) { coordinator, id ->
                val done = state(coordinator, id)
                assertEquals(EditCommitPhase.DONE, done.phase, step)
                assertArrayEquals(edited, storage.bytes)
                assertClean()
            }
        }
    }

    @Test fun `death while writing needs a restore, and restore brings the original back`() = runTest {
        diesAt("torn", EditCommitMode.REPLACE, "write" to Fault.PARTIAL_DIE) { coordinator, id ->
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
        diesAt("rollback-torn", EditCommitMode.REPLACE, "write" to Fault.PARTIAL_FAIL, "restore" to Fault.PARTIAL_DIE) { coordinator, id ->
            assertEquals(EditCommitPhase.NEEDS_RESTORE, state(coordinator, id).phase)
            assertTrue(coordinator.restore(id) is Either.Right)
            assertOriginalIntact()
            assertClean()
        }
        diesAt("rollback-written", EditCommitMode.REPLACE, "write" to Fault.PARTIAL_FAIL, "restore" to Fault.DIE_AFTER) { coordinator, id ->
            assertEquals(EditCommitPhase.FAILED, state(coordinator, id).phase)
            assertTrue(state(coordinator, id).originalKept)
            assertOriginalIntact()
            assertClean()
        }
    }

    @Test fun `a denied restore stays restorable with its backup`() = runTest {
        diesAt("denied", EditCommitMode.REPLACE, "write" to Fault.PARTIAL_DIE) { coordinator, id ->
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

    @Test fun `a source deleted elsewhere is restored as a new item under its own name`() = runTest {
        with(EditCommitHarness(root)) {
            storage.faults["write"] = Fault.PARTIAL_DIE
            val id = commit(process(), EditCommitMode.REPLACE)
            storage.present = false
            val coordinator = process()
            advanceUntilIdle()
            val stuck = state(coordinator, id)
            assertEquals(EditCommitPhase.NEEDS_RESTORE, stuck.phase)
            assertEquals(EditCommitFailure.SOURCE_UNAVAILABLE, stuck.failure)
            assertEquals(Either.Right(Unit), coordinator.restore(id))
            val kept = state(coordinator, id)
            assertEquals(EditCommitPhase.FAILED, kept.phase)
            assertTrue(kept.originalKept)
            val copy = storage.copies.single()
            assertEquals("IMG_1.jpg", copy.name)
            assertArrayEquals(original, copy.bytes)
            assertEquals(copy.id, kept.result!!.mediaStoreId)
            assertClean()
        }
    }

    @Test fun `discarding a backup takes a second acknowledgement`() = runTest {
        diesAt("discard", EditCommitMode.REPLACE, "write" to Fault.PARTIAL_DIE) { coordinator, id ->
            coordinator.acknowledge(id)
            assertEquals(EditCommitPhase.NEEDS_RESTORE, state(coordinator, id).phase)
            assertEquals(listOf(id.value), storage.operationDirectories())
            coordinator.acknowledge(id)
            val discarded = state(coordinator, id)
            assertEquals(EditCommitPhase.FAILED, discarded.phase)
            assertFalse(discarded.originalKept)
            assertClean()
        }
    }

    @Test fun `an unreadable provider at start decides nothing and the next look settles it`() = runTest {
        diesAt("landed-unreadable", EditCommitMode.REPLACE, "write" to Fault.DIE_AFTER) { coordinator, id ->
            assertEquals(EditCommitPhase.WRITING, state(coordinator, id).phase)
            assertEquals(listOf(id), coordinator.interrupted().first { it.isNotEmpty() }.map { it.id })
            storage.unreadable = null
            coordinator.interrupted().first()
            advanceUntilIdle()
            assertEquals(EditCommitPhase.DONE, state(coordinator, id).phase)
            assertArrayEquals(edited, storage.bytes)
            assertClean()
        }
        diesAt("untouched-unreadable", EditCommitMode.REPLACE, "write" to Fault.DIE_BEFORE) { _, id ->
            storage.unreadable = null
            val next = process()
            advanceUntilIdle()
            assertEquals(EditCommitPhase.FAILED, state(next, id).phase)
            assertOriginalIntact()
            assertClean()
        }
    }

    @Test fun `a row that can never be read again is released by two acknowledgements`() = runTest {
        diesAt("unresolvable", EditCommitMode.REPLACE, "write" to Fault.PARTIAL_DIE) { coordinator, id ->
            coordinator.acknowledge(id)
            assertEquals(EditCommitPhase.WRITING, state(coordinator, id).phase)
            assertEquals(listOf(id.value), storage.operationDirectories())
            coordinator.acknowledge(id)
            assertEquals(EditCommitPhase.FAILED, state(coordinator, id).phase)
            assertClean()
        }
    }

    @Test fun `a change by another app after the crash is never overwritten silently`() = runTest {
        val newer = ByteArray(4096) { 9 }
        diesAt("external", EditCommitMode.REPLACE, "write" to Fault.PARTIAL_DIE, before = { storage.externalWrite(newer) }) { coordinator, id ->
            assertEquals(EditCommitPhase.NEEDS_RESTORE, state(coordinator, id).phase)
            assertArrayEquals(newer, storage.bytes)
            assertFalse("restore" in storage.calls)
            val newest = ByteArray(3000) { 4 }
            storage.externalWrite(newest)
            assertEquals(Either.Right(Unit), coordinator.restore(id))
            assertArrayEquals(newest, storage.bytes)
            assertFalse("restore" in storage.calls)
            assertArrayEquals(original, storage.copies.single().bytes)
            assertTrue(state(coordinator, id).originalKept)
            assertClean()
        }
    }
}
