package com.mudlej.mjgallery.library

import arrow.core.Either
import com.mudlej.mjgallery.diagnostics.DiagnosticEvent
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue

internal class EditCommitHarness(private val root: File) {
    val original = ByteArray(4096) { (it * 7).toByte() }
    val edited = ByteArray(5000) { (it * 13 + 1).toByte() }
    val journal = FakeEditJournal()
    val storage = FakeEditStorage(root, original)
    val events = mutableListOf<DiagnosticEvent>()
    private val processes = mutableListOf<CoroutineScope>()

    fun TestScope.process(): RoomEditCommitCoordinator {
        processes.forEach { it.cancel() }
        storage.dead = false
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, failure ->
            if (failure !is ProcessDeath) throw failure
        })
        processes += scope
        val sink = object : DiagnosticSink { override fun record(event: DiagnosticEvent) { events += event } }
        return RoomEditCommitCoordinator(journal, storage, MediaOperationAdmission(), dispatcher, sink).also { it.start(scope) }
    }

    fun staged(bytes: ByteArray = edited) = File(root, "staged-${UUID.randomUUID()}").apply { writeBytes(bytes) }

    fun request(mode: EditCommitMode, bytes: ByteArray = edited, file: File = staged(bytes), sha: String = digestOf(bytes).sha256,
        tile: com.mudlej.mjgallery.domain.media.MediaTile = storage.tile(), metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP) =
        EditCommitRequest(tile, mode, file, "image/jpeg", "jpg", bytes.size.toLong(), sha, metadata)

    suspend fun TestScope.commit(coordinator: RoomEditCommitCoordinator, mode: EditCommitMode, bytes: ByteArray = edited,
        metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP): OperationId {
        if (mode == EditCommitMode.CONVERT) storage.mimeType = "image/heic"
        val result = coordinator.commit(request(mode, bytes, metadata = metadata))
        assertTrue(result is Either.Right, "$result")
        advanceUntilIdle()
        return (result as Either.Right).value
    }

    suspend fun state(coordinator: RoomEditCommitCoordinator, id: OperationId) = coordinator.observe(id).first()!!

    fun assertOriginalIntact() = assertArrayEquals(original, storage.bytes)

    fun assertClean() {
        assertEquals(emptyList<FakeCopy>(), storage.pending())
        assertEquals(emptyList<String>(), storage.operationDirectories())
        assertEquals(emptyMap<Any, String>(), journal.claims)
    }
}
