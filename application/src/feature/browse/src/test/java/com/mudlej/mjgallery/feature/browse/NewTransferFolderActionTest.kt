package com.mudlej.mjgallery.feature.browse

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class NewTransferFolderActionTest {
    @Test fun `empty is not an error before the user edits`() {
        assertNull(transferFolderNameProblem("", edited = false))
        assertEquals(TransferFolderNameProblem.EMPTY, transferFolderNameProblem("", edited = true))
        assertEquals(TransferFolderNameProblem.EMPTY, transferFolderNameProblem("   ", edited = true))
    }

    @Test fun `each invalid folder name names the problem`() {
        assertNull(transferFolderNameProblem("Trips", edited = true))
        assertNull(transferFolderNameProblem("a".repeat(180), edited = true))
        assertEquals(TransferFolderNameProblem.SPACES, transferFolderNameProblem(" Trips", edited = true))
        assertEquals(TransferFolderNameProblem.SPACES, transferFolderNameProblem("Trips ", edited = true))
        assertEquals(TransferFolderNameProblem.DOTS, transferFolderNameProblem(".hidden", edited = true))
        assertEquals(TransferFolderNameProblem.DOTS, transferFolderNameProblem("hidden.", edited = true))
        assertEquals(TransferFolderNameProblem.DOTS, transferFolderNameProblem("..", edited = true))
        assertEquals(TransferFolderNameProblem.TOO_LONG, transferFolderNameProblem("a".repeat(181), edited = true))
        assertEquals(TransferFolderNameProblem.CHARACTERS, transferFolderNameProblem("a/b", edited = true))
        assertEquals(TransferFolderNameProblem.CHARACTERS, transferFolderNameProblem("a:b", edited = true))
    }
}
