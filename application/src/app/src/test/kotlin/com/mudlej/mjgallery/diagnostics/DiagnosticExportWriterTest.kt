package com.mudlej.mjgallery.diagnostics
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportReview
import com.mudlej.mjgallery.feature.settings.DiagnosticExportPhase
import com.mudlej.mjgallery.feature.settings.DiagnosticExportReviewState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.ZipFile

class DiagnosticExportWriterTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `zip is deterministic bounded and declares exact privacy review`() {
        val exports = directory.resolve("diagnostic-exports").toFile()
        val writer = DiagnosticExportWriter(exports)
        val line = EncodedDiagnosticRecord.event(
            severity = EncodedSeverity.WARNING,
            code = EncodedEventCode.RECOVERY_TRANSITION,
            component = EncodedComponent.DIAGNOSTICS,
            phase = EncodedPhase.UNRESOLVED,
            buildId = SafeIdentifier.checked("build"),
            sessionId = SafeIdentifier.checked("session"),
            wallTimeMillis = 12,
            monotonicTimeMillis = 9,
        ).ndjson
        val snapshot = DiagnosticStorageSnapshot(
            bytes = line.length.toLong() + 1,
            validRecords = 1,
            severities = SeverityCounts(warning = 1),
            oldestWallTimeMillis = 12,
            newestWallTimeMillis = 12,
            validLines = listOf(line),
        )
        val facts = DiagnosticExportFacts(
            SafeIdentifier.checked("version"),
            SafeIdentifier.checked("release"),
            36,
            SafeIdentifier.checked("google"),
            SafeIdentifier.checked("pixel"),
            listOf(SafeIdentifier.checked("arm64-v8a")),
        )

        val first = writer.write(SafeIdentifier.checked("first"), snapshot, facts) as ExportWriteResult.Success
        val firstBytes = first.file.readBytes()
        val second = writer.write(SafeIdentifier.checked("second"), snapshot, facts) as ExportWriteResult.Success

        assertArrayEquals(firstBytes, second.file.readBytes())
        assertTrue(first.file.length() <= DiagnosticExportWriter.MAX_EXPORT_BYTES)
        val preview = DiagnosticExportReviewState(
            review = DiagnosticExportReview,
            phase = DiagnosticExportPhase.REVIEW,
        )
        ZipFile(first.file).use { zip ->
            val actualEntries = zip.entries().asSequence().map { it.name }.toSet()
            assertEquals(
                preview.review.includedCategories.mapTo(mutableSetOf()) { it.zipEntryName },
                actualEntries,
            )

            val review = zip.getInputStream(zip.getEntry("review.txt")).bufferedReader().readText()
            val expectedReview = buildString {
                appendLine("Included ZIP categories:")
                preview.review.includedCategories.forEach { category ->
                    appendLine("- ${category.name}: ${category.zipEntryName} — ${category.declaration}")
                }
                appendLine("Excluded sensitive categories:")
                preview.review.excludedCategories.forEach { category ->
                    appendLine("- ${category.name}: ${category.declaration}")
                }
            }
            assertEquals(expectedReview, review)
            assertFalse("secret.jpg" in review)
        }
    }

    @Test
    fun `cleanup removes expired and future invalid exports`() {
        val exports = directory.resolve("diagnostic-exports").toFile().apply { mkdirs() }
        val now = DiagnosticExportWriter.EXPORT_LIFETIME_MILLIS + 100_001
        val old = exports.resolve("old.zip").apply { writeText("old"); setLastModified(1) }
        val fresh = exports.resolve("fresh.zip").apply { writeText("fresh"); setLastModified(now - 1) }
        val future = exports.resolve("future.zip").apply { writeText("future"); setLastModified(Long.MAX_VALUE) }

        DiagnosticExportWriter(exports).cleanup(now)

        assertFalse(old.exists())
        assertTrue(fresh.exists())
        assertFalse(future.exists())
    }

    @Test
    fun `cleanup and clear propagate deletion failure and revoke zip grants`() {
        val exports = directory.resolve("diagnostic-exports").toFile().apply { mkdirs() }
        val export = exports.resolve("diagnostic-stuck.zip").apply {
            writeText("stuck")
            setLastModified(1)
        }
        val revoked = mutableListOf<java.io.File>()
        val writer = DiagnosticExportWriter(
            exportDirectory = exports,
            revokeReadGrant = revoked::add,
            deleteFile = { false },
        )

        assertThrows(IOException::class.java) {
            writer.cleanup(DiagnosticExportWriter.EXPORT_LIFETIME_MILLIS + 2)
        }
        assertTrue(export.exists())
        assertTrue(export in revoked)
        assertThrows(IOException::class.java) { writer.clearAll() }
    }

    @Test
    fun `discard removes the selected unshared export and revokes its grant`() {
        val exports = directory.resolve("diagnostic-exports").toFile().apply { mkdirs() }
        val selected = exports.resolve("diagnostic-selected.zip").apply { writeText("selected") }
        val retained = exports.resolve("diagnostic-retained.zip").apply { writeText("retained") }
        val revoked = mutableListOf<java.io.File>()
        val writer = DiagnosticExportWriter(exports, revokeReadGrant = revoked::add)

        writer.discard(SafeIdentifier.checked("selected"))

        assertFalse(selected.exists())
        assertTrue(retained.exists())
        assertEquals(listOf(selected), revoked)
    }

    @Test
    fun `archive produced after blocking creation is discarded when cancellation wins`() = runBlocking {
        val exports = directory.resolve("diagnostic-exports").toFile().apply { mkdirs() }
        val exportId = SafeIdentifier.checked("cancelled")
        val archive = exports.resolve("diagnostic-${exportId.value}.zip")
        val produced = CountDownLatch(1)
        val releaseCreation = CountDownLatch(1)
        val writer = DiagnosticExportWriter(exports)

        val creation = launch(Dispatchers.Default) {
            withCancellationSafeExportCreation(
                ioDispatcher = Dispatchers.IO,
                create = { markProduced ->
                    archive.writeText("completed")
                    markProduced(exportId)
                    produced.countDown()
                    releaseCreation.await()
                },
                discard = writer::discard,
            )
        }
        try {
            assertTrue(produced.await(5, TimeUnit.SECONDS))
            creation.cancel()
        } finally {
            releaseCreation.countDown()
        }
        creation.join()

        assertFalse(archive.exists())
    }
}
