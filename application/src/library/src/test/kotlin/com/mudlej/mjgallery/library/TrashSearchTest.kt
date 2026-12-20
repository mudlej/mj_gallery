package com.mudlej.mjgallery.library

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TrashSearchTest {
    @Test
    fun `blank queries do not add a filter or argument`() {
        for (query in listOf("", "   ", "\t\n")) {
            assertFalse(filteredTrash(query).contains("instr("))
            assertFalse(filteredTrash(query).endsWith(" AND 0"))
            assertEquals(emptyList<Any>(), trashArgs(query).toList())
        }
    }

    @Test
    fun `a nonblank query that folds to nothing matches no rows`() {
        for (query in listOf("\u0640", "\u064B", "\u0301", " \u0640\u064B ")) {
            assertTrue(filteredTrash(query).endsWith(" AND 0"))
            assertEquals(emptyList<Any>(), trashArgs(query).toList())
        }
    }

    @Test
    fun `a folded query filters and passes its folded argument`() {
        assertTrue(filteredTrash(" Img ").endsWith(" AND instr(m.displayNameSearch, ?) > 0"))
        assertEquals(listOf<Any>("img"), trashArgs(" Img ").toList())
    }
}
