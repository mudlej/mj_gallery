package com.mudlej.mjgallery.library

import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaKey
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

class EditCommitFrameTest {
    @TempDir lateinit var root: File

    private val frame = EditFrameOutput("VID_1_0m04s567.jpg", 1_600_000_004_567L)

    private fun EditCommitHarness.video() {
        storage.key = MediaKey.create("external_primary", MediaKind.VIDEO, 7).getOrNull()!!
        storage.name = "VID_1.mp4"
        storage.mimeType = "video/mp4"
    }

    private fun EditCommitHarness.frameRequest(mode: EditCommitMode = EditCommitMode.SAVE_COPY, file: File = staged(),
        source: EditSubject = EditSubject.Library(storage.tile()), mimeType: String = "image/jpeg") =
        EditCommitRequest(source, mode, file, mimeType, "jpg", edited.size.toLong(), digestOf(edited).sha256, EditMetadataPolicy.KEEP,
            frame)

    private suspend fun TestScope.commitFrame(coordinator: RoomEditCommitCoordinator, request: EditCommitRequest): OperationId {
        val result = coordinator.commit(request)
        assertTrue(result is Either.Right, "$result")
        advanceUntilIdle()
        return (result as Either.Right).value
    }

    @Test fun `a frame of a library video is published as a photo under its own name and date`() = runTest {
        with(EditCommitHarness(root)) {
            video()
            val coordinator = process()
            val request = frameRequest()
            assertEquals(MediaKind.IMAGE, request.outputKind)
            val id = commitFrame(coordinator, request)
            val done = state(coordinator, id)
            assertEquals(EditCommitPhase.DONE, done.phase)
            assertEquals(storage.key, done.source)
            assertEquals(MediaKind.IMAGE, done.result!!.kind)
            val copy = storage.copies.single()
            assertEquals(copy.id, done.result!!.mediaStoreId)
            assertEquals(MediaKind.IMAGE, copy.kind)
            assertEquals("VID_1_0m04s567.jpg", copy.name)
            assertEquals(1_600_000_004_567L, copy.dateTaken)
            assertArrayEquals(edited, copy.bytes)
            assertEquals(listOf(MediaKey.create("external_primary", MediaKind.IMAGE, copy.id).getOrNull()!!), storage.projected)
            val row = journal.rows.value.getValue(id.value)
            assertEquals(Triple("VIDEO", "IMAGE", 1_600_000_004_567L), Triple(row.kind, row.outputKind, row.sourceDateTaken))
            assertEquals(Pair(EDIT_COPY_VOLUME, EDIT_COPY_ALBUM_PATH), row.targetVolume to row.targetPath)
            assertOriginalIntact()
            assertClean()
        }
    }

    @Test fun `a second frame of the same instant gets a numbered name`() = runTest {
        with(EditCommitHarness(root)) {
            video()
            val coordinator = process()
            commitFrame(coordinator, frameRequest())
            commitFrame(coordinator, frameRequest())
            assertEquals(listOf("VID_1_0m04s567.jpg", numberedTransferName("VID_1_0m04s567.jpg", 1)), storage.copies.map { it.name })
        }
    }

    @Test fun `a frame of an imported video is a copy that reads no source`() = runTest {
        with(EditCommitHarness(root)) {
            val coordinator = process()
            val imported = EditSubject.Imported("/inbox/slot/source.mp4", "clip.mp4", MediaKind.VIDEO, "video/mp4", 4096, 1234, 1L)
            val id = commitFrame(coordinator, frameRequest(source = imported))
            val done = state(coordinator, id)
            assertEquals(EditCommitPhase.DONE, done.phase)
            assertNull(done.source)
            assertEquals(MediaKind.IMAGE, done.result!!.kind)
            assertEquals("VID_1_0m04s567.jpg", storage.copies.single().name)
            assertEquals(1_600_000_004_567L, storage.copies.single().dateTaken)
            assertTrue(storage.calls.none { it == "source" || it == "peek" }, "${storage.calls}")
            assertClean()
        }
    }

    @Test fun `a frame is only ever a copy of a video written as a photo`() = runTest {
        with(EditCommitHarness(root)) {
            video()
            val coordinator = process()
            for (mode in listOf(EditCommitMode.REPLACE, EditCommitMode.CONVERT)) {
                val file = staged()
                assertEquals(Either.Left(EditCommitFailure.VERIFY_FAILED), coordinator.commit(frameRequest(mode, file)))
                assertFalse(file.exists())
            }
            assertEquals(Either.Left(EditCommitFailure.VERIFY_FAILED), coordinator.commit(frameRequest(mimeType = "video/mp4")))
            storage.key = MediaKey.create("external_primary", MediaKind.IMAGE, 7).getOrNull()!!
            assertEquals(Either.Left(EditCommitFailure.VERIFY_FAILED), coordinator.commit(frameRequest()))
            assertTrue(journal.rows.value.isEmpty())
        }
    }

    @Test fun `the video is claimed while its frame is saved and released after`() = runTest {
        with(EditCommitHarness(root)) {
            video()
            val coordinator = process()
            storage.holdAt = "writeCopy"
            val first = coordinator.commit(frameRequest())
            assertTrue(first is Either.Right)
            advanceUntilIdle()
            assertEquals(Either.Left(EditCommitFailure.BUSY), coordinator.commit(frameRequest()))
            storage.release.complete(Unit)
            advanceUntilIdle()
            assertEquals(EditCommitPhase.DONE, state(coordinator, (first as Either.Right).value).phase)
            assertTrue(coordinator.commit(frameRequest()) is Either.Right)
            advanceUntilIdle()
            assertClean()
        }
    }

    @Test fun `recovery at every journal step removes the pending photo or confirms the published one`() = runTest {
        val cases = listOf("adopt" to Fault.DIE_AFTER, "digest" to Fault.DIE_BEFORE, "createCopy" to Fault.DIE_BEFORE,
            "createCopy" to Fault.DIE_AFTER, "writeCopy" to Fault.PARTIAL_DIE, "writeCopy" to Fault.DIE_AFTER,
            "publishCopy" to Fault.DIE_BEFORE, "publishCopy" to Fault.DIE_AFTER)
        for ((step, fault) in cases) {
            with(EditCommitHarness(File(root, "$step-$fault").apply { mkdirs() })) {
                video()
                storage.faults[step] = fault
                val dying = process()
                val accepted = runCatching { dying.commit(frameRequest()) }.getOrNull()
                advanceUntilIdle()
                assertTrue(storage.dead, "$step $fault did not die")
                val next = process()
                advanceUntilIdle()
                if (accepted == null) {
                    assertTrue(journal.rows.value.values.all { it.phase == "FAILED" }, "$step $fault")
                } else {
                    val ended = state(next, (accepted as Either.Right).value)
                    if (step == "publishCopy" && fault == Fault.DIE_AFTER) {
                        assertEquals(EditCommitPhase.DONE, ended.phase, "$step $fault")
                        assertEquals(MediaKind.IMAGE, ended.result!!.kind)
                        assertEquals("VID_1_0m04s567.jpg", storage.copies.single().name)
                    } else {
                        assertEquals(EditCommitPhase.FAILED, ended.phase, "$step $fault")
                        assertEquals(EditCommitFailure.INTERRUPTED, ended.failure, "$step $fault")
                        assertTrue(storage.copies.isEmpty(), "$step $fault")
                    }
                    assertTrue(ended.originalKept)
                }
                assertOriginalIntact()
                assertClean()
            }
        }
    }
}
