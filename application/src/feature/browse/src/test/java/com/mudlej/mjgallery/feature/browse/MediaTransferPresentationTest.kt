package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.library.*
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class MediaTransferPresentationTest {
    private val destination = FolderId("external_primary", "Pictures/Target/")
    private val items = (1L..5L).map { id -> TransferItem(
        MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!, "$id.jpg", false, false, null,
        sourceFolder = if (id <= 2) destination else FolderId("external_primary", "Pictures/Source/")) }
    private val operation = MediaTransfer("operation", TransferKind.MOVE, TransferPhase.PICKING, null, null, items, false)

    @Test fun `cancelled copied only and unresolved transfers stay available for review`() {
        for (failure in listOf(TransferFailure.COPIED_ONLY, TransferFailure.VERIFY, TransferFailure.CHANGED)) {
            val cancelled = operation.copy(phase = TransferPhase.CANCELLED, needsReview = true,
                items = listOf(items.first().copy(failure = failure)))
            assertFalse(shouldAutoDismissTransfer(cancelled))
        }
        assertTrue(shouldAutoDismissTransfer(operation.copy(phase = TransferPhase.CANCELLED)))
        assertTrue(shouldAutoDismissTransfer(operation.copy(phase = TransferPhase.COMPLETE)))
        assertFalse(shouldAutoDismissTransfer(operation.copy(phase = TransferPhase.ATTENTION)))
        assertFalse(shouldAutoDismissTransfer(operation.copy(phase = TransferPhase.PAUSED)))
    }

    @Test fun `mixed picking counts use the destination identity and distinguish copy from move`() {
        assertEquals(2, transferAlreadyHereCount(operation, destination))
        assertEquals(3, operation.items.size - transferAlreadyHereCount(operation, destination))
        assertEquals(0, transferAlreadyHereCount(operation, destination.copy(volumeName = "card")))
        assertEquals(0, transferAlreadyHereCount(operation, null))
        assertEquals(0, transferAlreadyHereCount(operation.copy(kind = TransferKind.COPY), destination))
        val allHere = operation.copy(items = items.take(2))
        assertEquals(allHere.items.size, transferAlreadyHereCount(allHere, destination))
    }
}
