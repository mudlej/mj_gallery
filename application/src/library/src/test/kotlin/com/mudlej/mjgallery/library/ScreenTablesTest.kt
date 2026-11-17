package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.library.db.SCREEN_TABLES
import java.io.File
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ScreenTablesTest {
    @Test
    fun `every table a screen observes is kept observed for the whole process`() {
        val roots = listOf(File("src/main/kotlin"), File("build/generated/ksp/debug/kotlin"))
        roots.forEach { assertTrue(it.isDirectory, "missing ${it.absolutePath}") }
        val observed = roots.asSequence()
            .flatMap { it.walkTopDown().filter { file -> file.extension == "kt" } }
            .flatMap { OBSERVING.findAll(it.readText()) }
            .flatMap { QUOTED.findAll(it.groupValues[1]).map { table -> table.groupValues[1] } }
            .toSortedSet()
        assertTrue(observed.containsAll(setOf("media_item", "trash_item", "access_state")), observed.toString())
        val missing = observed - SCREEN_TABLES.toSet()
        assertTrue(missing.isEmpty(), "observed but not in SCREEN_TABLES: $missing")
    }

    private companion object {
        val OBSERVING = Regex("""(?:createFlow|Observer|PagingSource<[A-Za-z]+>)\(([^)]*)\)""")
        val QUOTED = Regex(""""([a-z_]+)"""")
    }
}
