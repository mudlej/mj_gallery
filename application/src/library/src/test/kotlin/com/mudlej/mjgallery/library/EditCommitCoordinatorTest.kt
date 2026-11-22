package com.mudlej.mjgallery.library

import arrow.core.Either
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class EditCommitCoordinatorTest {
    @TempDir lateinit var root: File
    private val harness by lazy { EditCommitHarness(root) }

    @Test fun `save as copy publishes the staged bytes under a derived name and never touches the source`() = runTest {
        with(harness) {
            val coordinator = process()
            val first = state(coordinator, commit(coordinator, EditCommitMode.SAVE_COPY))
            assertEquals(EditCommitPhase.DONE, first.phase)
            val copy = storage.copies.single()
            assertEquals("IMG_1_edited.jpg", copy.name)
            assertArrayEquals(edited, copy.bytes)
            assertFalse(copy.pending)
            assertEquals(copy.id, first.result!!.mediaStoreId)
            assertTrue(first.originalKept)
            assertTrue(first.result in storage.projected)
            assertFalse("write" in storage.calls || "backup" in storage.calls)
            assertOriginalIntact()
            assertClean()
            state(coordinator, commit(coordinator, EditCommitMode.SAVE_COPY))
            assertEquals(listOf("IMG_1_edited.jpg", "IMG_1_edited (1).jpg"), storage.copies.map { it.name })
        }
    }

    @Test fun `replace swaps the bytes in place and removes backup and staged file`() = runTest {
        with(harness) {
            val coordinator = process()
            val done = state(coordinator, commit(coordinator, EditCommitMode.REPLACE))
            assertEquals(EditCommitPhase.DONE, done.phase)
            assertEquals(storage.key, done.result)
            assertFalse(done.originalKept)
            assertArrayEquals(edited, storage.bytes)
            assertEquals(11L, storage.generation)
            assertTrue(storage.key in storage.projected)
            assertTrue(storage.calls.indexOf("backup") < storage.calls.indexOf("prepare"))
            assertClean()
        }
    }

    @Test fun `a source that changed since the editor opened is refused and the staged file is released`() = runTest {
        with(harness) {
            val coordinator = process()
            val staged = staged()
            val result = coordinator.commit(request(EditCommitMode.REPLACE, file = staged, tile = storage.tile(generation = 9)))
            assertEquals(Either.Left(EditCommitFailure.SOURCE_CHANGED), result)
            assertFalse(staged.exists())
            assertTrue(journal.rows.value.isEmpty())
            storage.present = false
            assertEquals(Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE), coordinator.commit(request(EditCommitMode.SAVE_COPY)))
            assertOriginalIntact()
        }
    }

    @Test fun `a second commit for the same item is busy until the first finishes`() = runTest {
        with(harness) {
            val coordinator = process()
            storage.holdAt = "backup"
            val first = coordinator.commit(request(EditCommitMode.REPLACE))
            assertTrue(first is Either.Right)
            advanceUntilIdle()
            assertEquals(Either.Left(EditCommitFailure.BUSY), coordinator.commit(request(EditCommitMode.SAVE_COPY)))
            assertEquals(Either.Left(EditCommitFailure.BUSY), coordinator.restore((first as Either.Right).value))
            storage.release.complete(Unit)
            advanceUntilIdle()
            assertEquals(EditCommitPhase.DONE, state(coordinator, first.value).phase)
            journal.claims[storage.key] = "transfer"
            assertEquals(Either.Left(EditCommitFailure.BUSY), coordinator.commit(request(EditCommitMode.SAVE_COPY, tile = storage.tile())))
            journal.claims.clear()
            assertTrue(coordinator.commit(request(EditCommitMode.SAVE_COPY, tile = storage.tile())) is Either.Right)
        }
    }

    @Test fun `space preflight refuses both modes before any provider effect`() = runTest {
        with(harness) {
            val coordinator = process()
            storage.free = edited.size + 32L * 1024 * 1024 - 1
            assertEquals(Either.Left(EditCommitFailure.NO_SPACE), coordinator.commit(request(EditCommitMode.SAVE_COPY)))
            storage.free = original.size + 32L * 1024 * 1024
            assertEquals(Either.Left(EditCommitFailure.NO_SPACE), coordinator.commit(request(EditCommitMode.REPLACE)))
            assertFalse("createCopy" in storage.calls || "backup" in storage.calls)
            storage.free = 2L * original.size + 64L * 1024 * 1024 + edited.size
            assertTrue(coordinator.commit(request(EditCommitMode.REPLACE)) is Either.Right)
        }
    }

    @Test fun `a staged file that does not match its request never reaches the provider`() = runTest {
        with(harness) {
            val coordinator = process()
            assertEquals(Either.Left(EditCommitFailure.VERIFY_FAILED),
                coordinator.commit(request(EditCommitMode.REPLACE, file = staged(edited.copyOf(10)))))
            val wrong = coordinator.commit(request(EditCommitMode.REPLACE, sha = digestOf(original).sha256)).getOrNull()!!
            advanceUntilIdle()
            val failed = state(coordinator, wrong)
            assertEquals(EditCommitPhase.FAILED, failed.phase)
            assertEquals(EditCommitFailure.VERIFY_FAILED, failed.failure)
            assertTrue(failed.originalKept)
            assertFalse("backup" in storage.calls)
            assertOriginalIntact()
            assertClean()
        }
    }

    @Test fun `a failure at every save copy step leaves no pending row and no private files`() = runTest {
        for ((step, fault) in listOf("createCopy" to Fault.FAIL, "writeCopy" to Fault.PARTIAL_FAIL, "writeCopy" to Fault.FAIL,
            "publishCopy" to Fault.FAIL, "digest" to Fault.FAIL)) {
            with(EditCommitHarness(File(root, "$step-$fault").apply { mkdirs() })) {
                storage.faults[step] = fault
                val coordinator = process()
                val failed = state(coordinator, commit(coordinator, EditCommitMode.SAVE_COPY))
                assertEquals(EditCommitPhase.FAILED, failed.phase, step)
                assertTrue(failed.originalKept)
                assertNull(failed.result)
                assertTrue(storage.copies.isEmpty(), step)
                assertOriginalIntact()
                assertClean()
            }
        }
    }

    @Test fun `a failure at every replace step ends with the original bytes verified`() = runTest {
        val cases = listOf<Pair<String, EditCommitHarness.() -> Unit>>(
            "backup fails" to { storage.faults["backup"] = Fault.FAIL },
            "source changes after backup" to { storage.onCall = { if (it == "backup") storage.generation++ } },
            "write denied" to { storage.writeDenied = true },
            "write fails midway" to { storage.faults["write"] = Fault.PARTIAL_FAIL },
        )
        for ((name, arrange) in cases) {
            with(EditCommitHarness(File(root, name).apply { mkdirs() })) {
                arrange()
                val coordinator = process()
                val failed = state(coordinator, commit(coordinator, EditCommitMode.REPLACE))
                assertEquals(EditCommitPhase.FAILED, failed.phase, name)
                assertTrue(failed.originalKept, name)
                assertOriginalIntact()
                assertClean()
                if (name == "write denied") assertEquals(EditCommitFailure.WRITE_DENIED, failed.failure)
                if (name == "source changes after backup") assertFalse("write" in storage.calls)
                if (name == "write fails midway") assertTrue("restore" in storage.calls)
            }
        }
    }

    @Test fun `a failed rollback keeps the backup and asks for a restore`() = runTest {
        with(harness) {
            storage.faults["write"] = Fault.PARTIAL_FAIL
            storage.faults["restore"] = Fault.PARTIAL_FAIL
            val coordinator = process()
            val id = commit(coordinator, EditCommitMode.REPLACE)
            val stuck = state(coordinator, id)
            assertEquals(EditCommitPhase.NEEDS_RESTORE, stuck.phase)
            assertFalse(stuck.originalKept)
            assertEquals(listOf(id), coordinator.interrupted().first().map { it.id })
            assertEquals(listOf(id.value), storage.operationDirectories())
            assertEquals(id.value, journal.claims[storage.key])
            assertTrue(coordinator.restore(id) is Either.Right)
            advanceUntilIdle()
            val restored = state(coordinator, id)
            assertEquals(EditCommitPhase.FAILED, restored.phase)
            assertTrue(restored.originalKept)
            assertOriginalIntact()
            assertClean()
            assertTrue(coordinator.interrupted().first().isEmpty())
        }
    }

    @Test fun `the work continues after the caller's scope is cancelled`() = runTest {
        with(harness) {
            val coordinator = process()
            val caller = launch { coordinator.commit(request(EditCommitMode.REPLACE)) }
            testScheduler.runCurrent()
            caller.cancel()
            advanceUntilIdle()
            assertEquals(listOf("DONE"), journal.rows.value.values.map { it.phase })
            assertArrayEquals(edited, storage.bytes)
            assertClean()
        }
    }

    @Test fun `acknowledged results are purged a day later at process start`() = runTest {
        with(harness) {
            val coordinator = process()
            val id = commit(coordinator, EditCommitMode.SAVE_COPY)
            coordinator.acknowledge(id)
            val row = journal.rows.value.getValue(id.value)
            assertTrue(row.acknowledged)
            journal.put(row.copy(createdAtMillis = row.createdAtMillis - 25L * 60 * 60 * 1000))
            File(root, "ops/orphan").mkdirs()
            val next = process()
            next.commit(request(EditCommitMode.SAVE_COPY)).getOrNull()!!
            advanceUntilIdle()
            assertFalse(id.value in journal.rows.value)
            assertFalse("orphan" in storage.operationDirectories())
        }
    }

    @Test fun `another app's change during the backup fails cleanly and keeps the newer bytes`() = runTest {
        with(harness) {
            val newer = ByteArray(original.size) { 5 }
            storage.onCall = { if (it == "backup") storage.externalWrite(newer) }
            val coordinator = process()
            val failed = state(coordinator, commit(coordinator, EditCommitMode.REPLACE))
            assertEquals(EditCommitPhase.FAILED, failed.phase)
            assertEquals(EditCommitFailure.SOURCE_CHANGED, failed.failure)
            assertArrayEquals(newer, storage.bytes)
            assertFalse("write" in storage.calls || "restore" in storage.calls)
            assertClean()
        }
    }

    @Test fun `a mismatch after a complete write waits for the user instead of rolling back`() = runTest {
        with(harness) {
            val newer = ByteArray(6000) { 6 }
            storage.onCall = { if (it == "verify") storage.externalWrite(newer) }
            val coordinator = process()
            val id = commit(coordinator, EditCommitMode.REPLACE)
            assertEquals(EditCommitPhase.NEEDS_RESTORE, state(coordinator, id).phase)
            assertArrayEquals(newer, storage.bytes)
            assertFalse("restore" in storage.calls)
            assertEquals(listOf(id), coordinator.interrupted().first().map { it.id })
        }
    }

    @Test fun `working covers acceptance to the end of the work, recovery and restore`() = runTest {
        with(harness) {
            storage.holdAt = "backup"
            val coordinator = process()
            advanceUntilIdle()
            assertFalse(coordinator.working().first())
            val id = coordinator.commit(request(EditCommitMode.REPLACE)).getOrNull()!!
            assertTrue(coordinator.working().first())
            advanceUntilIdle()
            assertTrue(coordinator.working().first())
            storage.release.complete(Unit)
            advanceUntilIdle()
            assertEquals(EditCommitPhase.DONE, state(coordinator, id).phase)
            assertFalse(coordinator.working().first())
        }
        with(EditCommitHarness(File(root, "parked").apply { mkdirs() })) {
            storage.faults["write"] = Fault.PARTIAL_FAIL
            storage.faults["restore"] = Fault.PARTIAL_FAIL
            val coordinator = process()
            val id = commit(coordinator, EditCommitMode.REPLACE)
            assertEquals(EditCommitPhase.NEEDS_RESTORE, state(coordinator, id).phase)
            assertFalse(coordinator.working().first())
            storage.holdAt = "providerState"
            val next = process()
            advanceUntilIdle()
            assertTrue(next.working().first())
            storage.release.complete(Unit)
            advanceUntilIdle()
            assertFalse(next.working().first())
        }
    }

    @Test fun `a conversion publishes beside the source under its own name and keeps the original for the editor to remove`() = runTest {
        with(harness) {
            val coordinator = process()
            val id = commit(coordinator, EditCommitMode.CONVERT)
            val done = state(coordinator, id)
            assertEquals(EditCommitPhase.DONE, done.phase)
            assertEquals(EditCommitMode.CONVERT, done.mode)
            assertTrue(done.originalKept)
            val copy = storage.copies.single()
            assertEquals("IMG_1.jpg", copy.name)
            assertArrayEquals(edited, copy.bytes)
            assertEquals(copy.id, done.result!!.mediaStoreId)
            val row = journal.rows.value.getValue(id.value)
            assertEquals("external_primary" to "DCIM/Camera/", row.targetVolume to row.targetPath)
            assertFalse("write" in storage.calls || "backup" in storage.calls || "prepare" in storage.calls)
            assertOriginalIntact()
            assertEquals(10L, storage.generation)
            assertClean()
        }
    }

    @Test fun `a conversion is refused before any effect when the source's folder takes no new item or space is short`() = runTest {
        with(harness) {
            val coordinator = process()
            storage.mimeType = "image/heic"
            storage.folderWritable = false
            val staged = staged()
            assertEquals(Either.Left(EditCommitFailure.FOLDER_LOCKED), coordinator.commit(request(EditCommitMode.CONVERT, file = staged)))
            assertFalse(staged.exists())
            storage.folderWritable = true
            storage.free = edited.size + 32L * 1024 * 1024 - 1
            assertEquals(Either.Left(EditCommitFailure.NO_SPACE), coordinator.commit(request(EditCommitMode.CONVERT)))
            assertTrue(journal.rows.value.isEmpty())
            assertFalse("createCopy" in storage.calls)
        }
    }

    @Test fun `the replace kind must still match the formats MediaStore reports at commit`() = runTest {
        with(harness) {
            val coordinator = process()
            assertEquals(Either.Left(EditCommitFailure.SOURCE_CHANGED), coordinator.commit(request(EditCommitMode.CONVERT)))
            storage.mimeType = "image/heic"
            assertEquals(Either.Left(EditCommitFailure.SOURCE_CHANGED), coordinator.commit(request(EditCommitMode.REPLACE)))
            assertTrue(journal.rows.value.isEmpty())
            assertOriginalIntact()
        }
    }

    @Test fun `the offered replace kind follows MediaStore's format and the folder`() = runTest {
        with(harness) {
            val coordinator = process()
            assertEquals(Either.Right(EditCommitMode.REPLACE), coordinator.replaceMode(storage.tile(), "image/JPEG"))
            storage.mimeType = "image/heic"
            assertEquals(Either.Right(EditCommitMode.CONVERT), coordinator.replaceMode(storage.tile(), "image/jpeg"))
            storage.folderWritable = false
            assertEquals(Either.Left(EditCommitFailure.FOLDER_LOCKED), coordinator.replaceMode(storage.tile(), "image/jpeg"))
            assertEquals(Either.Right(EditCommitMode.REPLACE), coordinator.replaceMode(storage.tile(), "image/heic"))
            storage.folderWritable = true
            storage.folder = null
            assertEquals(Either.Left(EditCommitFailure.FOLDER_LOCKED), coordinator.replaceMode(storage.tile(), "image/jpeg"))
            storage.present = false
            assertEquals(Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE), coordinator.replaceMode(storage.tile(), "image/jpeg"))
            assertTrue(storage.copies.isEmpty() && journal.rows.value.isEmpty())
        }
    }

    @Test fun `the metadata policy is journaled and a copy without metadata gets a neutral name`() = runTest {
        with(harness) {
            val coordinator = process()
            val id = commit(coordinator, EditCommitMode.SAVE_COPY, metadata = EditMetadataPolicy.REMOVE)
            assertEquals(EditCommitPhase.DONE, state(coordinator, id).phase)
            assertEquals("REMOVE", journal.rows.value.getValue(id.value).metadataPolicy)
            assertEquals("MJ_edit_${id.value.take(8)}.jpg", storage.copies.single().name)
            val replaced = commit(coordinator, EditCommitMode.REPLACE, metadata = EditMetadataPolicy.REMOVE)
            assertEquals("REMOVE", journal.rows.value.getValue(replaced.value).metadataPolicy)
            val converted = commit(coordinator, EditCommitMode.CONVERT, metadata = EditMetadataPolicy.REMOVE)
            assertEquals(EditCommitPhase.DONE, state(coordinator, converted).phase)
            assertEquals("IMG_1.jpg", storage.copies.last().name)
        }
    }
}
