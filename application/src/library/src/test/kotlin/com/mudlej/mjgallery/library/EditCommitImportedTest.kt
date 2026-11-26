package com.mudlej.mjgallery.library

import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKind
import java.io.File
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class EditCommitImportedTest {
    @TempDir lateinit var root: File

    private val subject = EditSubject.Imported("/inbox/slot/source.jpg", "holiday.jpg", MediaKind.IMAGE, "image/jpeg", 4096, 1234,
        capturedAtMillis = 1_500_000_000_000L)

    private fun EditCommitHarness.imported(mode: EditCommitMode = EditCommitMode.SAVE_COPY,
        metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP, file: File = staged()) =
        EditCommitRequest(subject, mode, file, "image/jpeg", "jpg", edited.size.toLong(), digestOf(edited).sha256, metadata)

    private suspend fun TestScope.commitImported(harness: EditCommitHarness, coordinator: RoomEditCommitCoordinator,
        metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP): OperationId {
        val result = coordinator.commit(harness.imported(metadata = metadata))
        assertTrue(result is Either.Right, "$result")
        advanceUntilIdle()
        return (result as Either.Right).value
    }

    private val sourceSteps = setOf("source", "peek", "backup", "prepare", "write", "verify", "providerState", "generation")

    @Test fun `an imported copy is published in the edit album with the file's own capture date and reads no source`() = runTest {
        with(EditCommitHarness(root)) {
            val coordinator = process()
            val request = imported()
            assertEquals(EditOrigin.IMPORTED, request.origin)
            val id = commitImported(this, coordinator)
            val done = state(coordinator, id)
            assertEquals(EditCommitPhase.DONE, done.phase)
            assertNull(done.source)
            assertEquals(EditOrigin.IMPORTED, done.origin)
            assertEquals("holiday.jpg", done.sourceName)
            assertEquals(storage.copies.single().id, done.result!!.mediaStoreId)
            assertEquals("holiday_edited.jpg", storage.copies.single().name)
            assertArrayEquals(edited, storage.copies.single().bytes)
            val row = journal.rows.value.getValue(id.value)
            assertEquals(listOf(null, null, null, null, null), listOf(row.sourceVolume, row.sourceId, row.sourceVersion,
                row.sourceGeneration, row.sourceSize))
            assertEquals(1_500_000_000_000L, row.sourceDateTaken)
            assertEquals(Triple("IMAGE", EDIT_COPY_VOLUME, EDIT_COPY_ALBUM_PATH), Triple(row.kind, row.targetVolume, row.targetPath))
            assertNull(row.outputKind)
            assertTrue(storage.calls.none { it in sourceSteps }, "${storage.calls}")
            assertOriginalIntact()
            assertEquals(10L, storage.generation)
            assertClean()
        }
    }

    @Test fun `an imported file claims nothing, so it never blocks the library item or another import`() = runTest {
        with(EditCommitHarness(root)) {
            val coordinator = process()
            storage.holdAt = "createCopy"
            val first = coordinator.commit(imported())
            assertTrue(first is Either.Right)
            advanceUntilIdle()
            assertTrue(journal.claims.isEmpty())
            assertTrue(coordinator.commit(imported()) is Either.Right)
            assertTrue(coordinator.commit(request(EditCommitMode.SAVE_COPY)) is Either.Right)
            storage.release.complete(Unit)
            advanceUntilIdle()
            assertEquals(3, storage.copies.count { !it.pending })
            assertClean()
        }
    }

    @Test fun `replace and conversion are refused for an imported file before any effect`() = runTest {
        with(EditCommitHarness(root)) {
            val coordinator = process()
            for (mode in listOf(EditCommitMode.REPLACE, EditCommitMode.CONVERT)) {
                val file = staged()
                assertEquals(Either.Left(EditCommitFailure.SOURCE_UNAVAILABLE), coordinator.commit(imported(mode, file = file)))
                assertFalse(file.exists())
            }
            assertTrue(storage.calls.isEmpty(), "${storage.calls}")
            assertTrue(journal.rows.value.isEmpty())
        }
    }

    @Test fun `space and a damaged staged file are checked as for a library copy`() = runTest {
        with(EditCommitHarness(root)) {
            val coordinator = process()
            storage.free = 1_000
            val file = staged()
            assertEquals(Either.Left(EditCommitFailure.NO_SPACE), coordinator.commit(imported(file = file)))
            assertFalse(file.exists())
            storage.free = Long.MAX_VALUE / 4
            val wrong = EditCommitRequest(subject, EditCommitMode.SAVE_COPY, staged(), "image/jpeg", "jpg", 3, "ab", EditMetadataPolicy.KEEP)
            assertEquals(Either.Left(EditCommitFailure.VERIFY_FAILED), coordinator.commit(wrong))
            assertTrue(journal.rows.value.isEmpty())
        }
    }

    @Test fun `without metadata an imported copy gets a neutral name and the policy is journaled`() = runTest {
        with(EditCommitHarness(root)) {
            val coordinator = process()
            val id = commitImported(this, coordinator, EditMetadataPolicy.REMOVE)
            assertEquals(EditCommitPhase.DONE, state(coordinator, id).phase)
            assertTrue(storage.copies.single().name.matches(Regex("MJ_edit_[a-z0-9]{8}\\.jpg")), storage.copies.single().name)
            assertEquals("REMOVE", journal.rows.value.getValue(id.value).metadataPolicy)
        }
    }

    @Test fun `recovery of an imported copy at every journal step removes the pending item or confirms the published one`() = runTest {
        val cases = listOf("adopt" to Fault.DIE_AFTER, "digest" to Fault.DIE_BEFORE, "createCopy" to Fault.DIE_BEFORE,
            "createCopy" to Fault.DIE_AFTER, "writeCopy" to Fault.PARTIAL_DIE, "writeCopy" to Fault.DIE_AFTER,
            "publishCopy" to Fault.DIE_BEFORE, "publishCopy" to Fault.DIE_AFTER)
        for ((step, fault) in cases) {
            with(EditCommitHarness(File(root, "$step-$fault").apply { mkdirs() })) {
                storage.faults[step] = fault
                val dying = process()
                val accepted = runCatching { dying.commit(imported()) }.getOrNull()
                advanceUntilIdle()
                assertTrue(storage.dead, "$step $fault did not die")
                val next = process()
                advanceUntilIdle()
                val rows = journal.rows.value.values
                if (accepted == null) {
                    assertTrue(rows.isEmpty() || rows.all { it.phase == "FAILED" }, "$step $fault $rows")
                } else {
                    val id = (accepted as Either.Right).value
                    val ended = state(next, id)
                    if (step == "publishCopy" && fault == Fault.DIE_AFTER) {
                        assertEquals(EditCommitPhase.DONE, ended.phase, "$step $fault")
                        assertArrayEquals(edited, storage.copies.single().bytes)
                    } else {
                        assertEquals(EditCommitPhase.FAILED, ended.phase, "$step $fault")
                        assertEquals(EditCommitFailure.INTERRUPTED, ended.failure, "$step $fault")
                        assertTrue(storage.copies.isEmpty(), "$step $fault")
                    }
                    assertNull(ended.source)
                    assertTrue(ended.originalKept)
                }
                assertTrue(storage.calls.none { it in sourceSteps }, "$step $fault ${storage.calls}")
                assertOriginalIntact()
                assertClean()
            }
        }
    }
}
