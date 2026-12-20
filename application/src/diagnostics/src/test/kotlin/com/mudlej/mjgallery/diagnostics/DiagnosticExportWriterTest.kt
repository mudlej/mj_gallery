package com.mudlej.mjgallery.diagnostics
import com.mudlej.mjgallery.domain.diagnostics.OperationId
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import com.mudlej.mjgallery.domain.media.MediaKind
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.io.IOException
import java.util.zip.ZipFile

class DiagnosticExportWriterTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `zip is deterministic bounded and declares exact privacy review`() {
        val exports = directory.resolve("diagnostic-exports").toFile()
        val writer = DiagnosticExportWriter(exports)
        val metadata = DiagnosticMetadata(
            epochBytes = ByteArray(DiagnosticMetadata.EPOCH_BYTES) { 1 },
            hmacKey = ByteArray(DiagnosticMetadata.HMAC_KEY_BYTES) { 2 },
            wallHighWaterMillis = 1,
            exitFingerprints = emptyList(),
        )
        val event = DiagnosticEvent.OperationTransition(
            operationId = OperationId.create("op_1").fold({ error("invalid fixture ID") }, { it }),
            phase = DiagnosticOperationPhase.UNRESOLVED,
            transition = DiagnosticOperationTransition.UNRESOLVED,
            mediaKey = MediaKey.create("secret.jpg", MediaKind.IMAGE, 42)
                .fold({ error("invalid fixture media key") }, { it }),
        )
        val line = StoredDiagnosticEncoder.encode(
            StoredDiagnosticRecord(
                buildId = DiagnosticBuildId.create("build").fold({ error("invalid fixture build") }, { it }),
                wallTimeMillis = 12,
                elapsedRealtimeMillis = 9,
                event = event.sanitize(DiagnosticMediaTokenizer(metadata, MediaKeyCodec())),
            ),
            SafeIdentifier.checked("session"),
        ).ndjson
        val processExitLine = "{\"schema\":1,\"code\":\"process_exit\",\"severity\":\"error\"," +
            "\"component\":\"application\",\"phase\":\"stopped\",\"build\":\"build\",\"session\":\"session\"," +
            "\"wall_ms\":11,\"exit_category\":\"crash\"," +
            "\"exit_fingerprint\":\"BQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQUFBQU\"," +
            "\"status\":1,\"importance\":\"foreground\"}"
        assertEquals(
            "{\"schema\":1,\"code\":\"operation_transition\",\"severity\":\"warning\"," +
                "\"category\":\"operation\",\"build\":\"build\",\"session\":\"session\"," +
                "\"wall_ms\":12,\"mono_ms\":9,\"operation_id\":\"op_1\"," +
                "\"media_token_epoch\":72340172838076673,\"media_token\":\"xj8bN8JLoLKCCUWUEfQ1ng\"," +
                "\"phase\":\"unresolved\",\"transition\":\"unresolved\"}",
            line,
        )
        val snapshot = DiagnosticStorageSnapshot(
            bytes = 123,
            validRecords = 2,
            severities = SeverityCounts(warning = 1, error = 1),
            oldestWallTimeMillis = 11,
            newestWallTimeMillis = 12,
            validLines = listOf(line, processExitLine),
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
        ZipFile(first.file).use { zip ->
            val entries = zip.entries().asSequence().associate { entry ->
                entry.name to zip.getInputStream(entry).bufferedReader().use { it.readText() }
            }
            assertEquals(
                setOf(
                    "manifest.txt",
                    "events.ndjson",
                    "process-exits.ndjson",
                    "unresolved.ndjson",
                    "facts.json",
                    "review.txt",
                ),
                entries.keys,
            )
            assertEquals(
                "MJ Gallery local diagnostic export\n" +
                    "schema: 1\n" +
                    "authority: non-authoritative observability only\n" +
                    "records: 2\n" +
                    "retained-bytes: 123\n" +
                    "oldest-wall-ms: 11\n" +
                    "newest-wall-ms: 12\n" +
                    "See review.txt before sharing.\n",
                entries["manifest.txt"],
            )
            assertEquals("$line\n$processExitLine\n", entries["events.ndjson"])
            assertEquals("$processExitLine\n", entries["process-exits.ndjson"])
            assertEquals("$line\n", entries["unresolved.ndjson"])
            assertEquals(
                "{\"schema\":1,\"app_version\":\"version\",\"build_type\":\"release\",\"android_sdk\":36," +
                    "\"manufacturer\":\"google\",\"model\":\"pixel\",\"abis\":[\"arm64-v8a\"]}",
                entries["facts.json"],
            )
            val expectedReview = listOf(
                "Included ZIP categories:",
                "- MANIFEST: manifest.txt — human-readable export manifest",
                "- STRUCTURED_EVENTS: events.ndjson — structured redacted diagnostic events",
                "- SANITIZED_PROCESS_EXIT_EVIDENCE: process-exits.ndjson — sanitized process-exit evidence",
                "- UNRESOLVED_OPERATION_PHASES: unresolved.ndjson — unresolved operation phases",
                "- ALLOWLISTED_APP_BUILD_DEVICE_FACTS: facts.json — allowlisted app, build, and device facts",
                "- EXPORT_REVIEW_DECLARATION: review.txt — included and excluded category declaration",
                "Excluded sensitive categories:",
                "- MEDIA_BYTES: media bytes",
                "- THUMBNAILS_AND_PREVIEWS: thumbnails and previews",
                "- FILENAMES: filenames",
                "- FILE_PATHS: file paths",
                "- CONTENT_URIS: content URIs",
                "- CAPTIONS: captions",
                "- SEARCH_TEXT: search text",
                "- USER_ENTERED_TEXT: user-entered text",
                "- MEDIA_METADATA_VALUES: media metadata values",
                "- EXCEPTION_MESSAGES: exception messages",
                "- CLIPBOARD_CONTENT: clipboard content",
                "- SHARE_TARGETS: share targets",
                "- RAW_SYSTEM_TRACES: raw system traces",
                "- RAW_MEDIA_KEYS: raw MediaKey material",
                "- RAW_HMAC_KEY_MATERIAL: raw HMAC key material",
            ).joinToString("\n", postfix = "\n")
            assertEquals(expectedReview, entries["review.txt"])
            entries.values.forEach { assertFalse("secret.jpg" in it) }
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
    fun `cleanup ignores deletion failure while clear stays strict and revokes zip grants`() {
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

        writer.cleanup(DiagnosticExportWriter.EXPORT_LIFETIME_MILLIS + 2)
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
    fun `a used request never replaces bytes that may already be granted`() {
        val exports = directory.resolve("diagnostic-exports").toFile().apply { mkdirs() }
        val exportId = SafeIdentifier.checked("already-published")
        val archive = exports.resolve("diagnostic-${exportId.value}.zip").apply {
            writeText("published bytes")
        }
        val original = archive.readBytes()
        val writer = DiagnosticExportWriter(exports)

        val result = writer.write(
            exportId = exportId,
            snapshot = DiagnosticStorageSnapshot(
                bytes = 0,
                validRecords = 0,
                severities = SeverityCounts(),
                oldestWallTimeMillis = null,
                newestWallTimeMillis = null,
                validLines = emptyList(),
            ),
            facts = DiagnosticExportFacts(
                SafeIdentifier.checked("version"),
                SafeIdentifier.checked("release"),
                36,
                SafeIdentifier.checked("google"),
                SafeIdentifier.checked("pixel"),
                emptyList(),
            ),
        )

        assertTrue(result is ExportWriteResult.Unavailable)
        assertArrayEquals(original, archive.readBytes())
    }
}
