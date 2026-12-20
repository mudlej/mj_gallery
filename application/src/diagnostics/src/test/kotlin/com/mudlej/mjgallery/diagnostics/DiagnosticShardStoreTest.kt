package com.mudlej.mjgallery.diagnostics

import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.Base64

class DiagnosticShardStoreTest {
    @TempDir
    lateinit var directory: Path

    @Test
    fun `resource state encoder round trips through shard validation`() {
        val root = directory.resolve("resource-state").toFile().apply { mkdirs() }
        val metadata = metadata()
        val encoded = StoredDiagnosticEncoder.encode(
            StoredDiagnosticRecord(
                buildId = diagnosticBuildId("build"),
                wallTimeMillis = 123,
                elapsedRealtimeMillis = 456,
                event = SanitizedDiagnosticEvent.ResourceState(
                    resource = DiagnosticResource.STORAGE,
                    state = DiagnosticResourceState.PRESSURE,
                    diagnosticId = null,
                    severity = DiagnosticSeverity.WARNING,
                ),
            ),
            sessionId = SafeIdentifier.checked("session"),
        )
        val store = DiagnosticShardStore(root)

        val append = store.append(metadata, listOf(encoded))
        val snapshot = store.snapshot(metadata)

        assertEquals(1, append.persistedRecordCount)
        assertEquals(SeverityCounts(warning = 1), append.persisted)
        assertEquals(1, snapshot.validRecords)
        assertEquals(SeverityCounts(warning = 1), snapshot.severities)
        assertEquals(listOf(encoded.ndjson), snapshot.validLines)
        assertTrue("\"code\":\"resource_pressure\"" in snapshot.validLines.single())
        assertFalse("\"code\":\"resource_state\"" in snapshot.validLines.single())
    }

    @Test
    fun `previous utc day exit as the only record keeps period on oldest record`() {
        val root = directory.resolve("previous-day-exit").toFile().apply { mkdirs() }
        val now = 2 * DAY_MILLIS + 10_000L
        val exitMillis = DAY_MILLIS + 5_000L
        val metadata = metadata().copy(wallHighWaterMillis = now)
        val exit = processExitRecord(
            ByteArray(DiagnosticMetadata.EXIT_FINGERPRINT_BYTES) { 7 },
            ProcessExitCategory.CRASH,
            exitMillis,
        )
        val store = DiagnosticShardStore(root)

        assertEquals(1, store.append(metadata, listOf(exit)).persistedRecordCount)

        val snapshot = store.snapshot(metadata)
        assertEquals(exitMillis, snapshot.oldestWallTimeMillis)
        assertEquals(exitMillis, snapshot.newestWallTimeMillis)
        val period = DiagnosticRetentionPeriod(snapshot.oldestWallTimeMillis, snapshot.newestWallTimeMillis)
        assertEquals(exitMillis, period.oldestEpochMillis)
        assertEquals(exitMillis, period.newestEpochMillis)
    }

    @Test
    fun `clock rollback keeps period boundaries on oldest and newest records`() {
        val root = directory.resolve("clock-rollback").toFile().apply { mkdirs() }
        val newerMillis = 3 * DAY_MILLIS + 5_000L
        val olderMillis = 2 * DAY_MILLIS + 5_000L
        val metadata = metadata().copy(wallHighWaterMillis = 3 * DAY_MILLIS + 10_000L)
        val store = DiagnosticShardStore(root)
        val records = listOf(
            record(newerMillis),
            processExitRecord(
                ByteArray(DiagnosticMetadata.EXIT_FINGERPRINT_BYTES) { 8 },
                ProcessExitCategory.ANR,
                olderMillis,
            ),
        )

        assertEquals(2, store.append(metadata, records).persistedRecordCount)

        val snapshot = store.snapshot(metadata)
        assertEquals(olderMillis, snapshot.oldestWallTimeMillis)
        assertEquals(newerMillis, snapshot.newestWallTimeMillis)
        val period = DiagnosticRetentionPeriod(snapshot.oldestWallTimeMillis, snapshot.newestWallTimeMillis)
        assertEquals(olderMillis, period.oldestEpochMillis)
        assertEquals(newerMillis, period.newestEpochMillis)
    }

    @Test
    fun `durable append crash point never exceeds persistent quota`() {
        val root = directory.resolve("diagnostics").toFile().apply { mkdirs() }
        val metadata = metadata()
        val record = record(wallTimeMillis = 1)
        val existingBytes = DiagnosticShardStore.MAX_PERSISTENT_BYTES - record.byteCount + 1
        val baseLength = existingBytes / 4
        repeat(4) { index ->
            val length = baseLength + if (index == 3) existingBytes % 4 else 0
            val bytes = ByteArray(length.toInt()) { 'x'.code.toByte() }
            bytes[bytes.lastIndex] = '\n'.code.toByte()
            root.resolve("shard_${metadata.epochTag}_1970-01-01_$index.ndjson").writeBytes(bytes)
        }
        val store = DiagnosticShardStore(root, afterDurableAppend = { throw SimulatedCrash() })

        assertThrows(SimulatedCrash::class.java) { store.append(metadata, listOf(record)) }

        val durableBytes = root.listFiles()!!.sumOf { it.length() }
        assertTrue(durableBytes >= existingBytes - baseLength + record.byteCount)
        assertTrue(durableBytes <= DiagnosticShardStore.MAX_PERSISTENT_BYTES)
        val recovered = DiagnosticShardStore(root).snapshot(metadata)
        assertEquals(1, recovered.validRecords)
        assertEquals(listOf(record.ndjson), recovered.validLines)
    }

    @Test
    fun `permuted shard enumeration produces byte identical exports`() {
        val root = directory.resolve("diagnostics").toFile().apply { mkdirs() }
        val metadata = metadata()
        val first = record(wallTimeMillis = 1).ndjson
        val second = record(wallTimeMillis = 2).ndjson
        root.resolve("shard_${metadata.epochTag}_1970-01-01_0.ndjson").writeText("$first\n")
        root.resolve("shard_${metadata.epochTag}_1970-01-01_1.ndjson").writeText("$second\n")
        var reverse = false
        val store = DiagnosticShardStore(root, listFiles = { directoryFile ->
            reverse = !reverse
            directoryFile.listFiles()!!.let { if (reverse) it.reversedArray() else it }
        })

        val firstSnapshot = store.snapshot(metadata)
        val secondSnapshot = store.snapshot(metadata)
        assertEquals(firstSnapshot.validLines, secondSnapshot.validLines)

        val exports = directory.resolve("exports").toFile()
        val writer = DiagnosticExportWriter(exports)
        val firstExport = writer.write(SafeIdentifier.checked("first"), firstSnapshot, facts(), 1_000) as ExportWriteResult.Success
        val firstBytes = firstExport.file.readBytes()
        val secondExport = writer.write(SafeIdentifier.checked("second"), secondSnapshot, facts(), 1_000) as ExportWriteResult.Success
        assertArrayEquals(firstBytes, secondExport.file.readBytes())
    }

    @Test
    fun `durable process exit append rebuilds seen cursor after metadata crash barrier`() {
        val root = directory.resolve("crash-barrier").toFile().apply { mkdirs() }
        val priorFingerprint = ByteArray(DiagnosticMetadata.EXIT_FINGERPRINT_BYTES) { 99 }
        val metadata = metadata().withFingerprint(priorFingerprint)
        val fingerprint = ByteArray(DiagnosticMetadata.EXIT_FINGERPRINT_BYTES) { it.toByte() }
        val record = processExitRecord(fingerprint)
        val crashing = DiagnosticShardStore(root, afterDurableAppend = { throw SimulatedCrash() })

        assertThrows(SimulatedCrash::class.java) { crashing.append(metadata, listOf(record)) }

        val recovered = DiagnosticShardStore(root).snapshot(metadata)
        assertEquals(1, recovered.validRecords)
        assertTrue(recovered.exitFingerprints.single().contentEquals(fingerprint))
        val rebuilt = metadata.withFingerprints(recovered.exitFingerprints)
        assertTrue(rebuilt.containsFingerprint(priorFingerprint))
        assertTrue(rebuilt.containsFingerprint(fingerprint))

        val withoutFingerprint = record.ndjson.replace(
            "\"exit_fingerprint\":\"${exitFingerprint(fingerprint).value}\",",
            "",
        )
        val negativeRoot = directory.resolve("crash-barrier-negative").toFile().apply { mkdirs() }
        negativeRoot.resolve("shard_${metadata.epochTag}_1970-01-01_0.ndjson")
            .writeText("$withoutFingerprint\n")
        val negativeControl = DiagnosticShardStore(negativeRoot).snapshot(metadata)
        assertEquals(0, negativeControl.validRecords)
        assertTrue(negativeControl.exitFingerprints.isEmpty())
        assertFalse(metadata.withFingerprints(negativeControl.exitFingerprints).containsFingerprint(fingerprint))
    }

    @Test
    fun `snapshot reports newest retained process exit independent of append order`() {
        val root = directory.resolve("newest-exit").toFile().apply { mkdirs() }
        val metadata = metadata()
        val store = DiagnosticShardStore(root)
        val newestFirst = listOf(
            processExitRecord(
                ByteArray(DiagnosticMetadata.EXIT_FINGERPRINT_BYTES) { 3 },
                ProcessExitCategory.ANR,
                3_000,
            ),
            processExitRecord(
                ByteArray(DiagnosticMetadata.EXIT_FINGERPRINT_BYTES) { 2 },
                ProcessExitCategory.LOW_MEMORY,
                2_000,
            ),
        )

        assertEquals(2, store.append(metadata, newestFirst).persistedRecordCount)

        assertEquals(ProcessExitCategory.ANR, store.snapshot(metadata).lastProcessExit)
    }

    @Test
    fun `new exit categories round trip through the shard store`() {
        val root = directory.resolve("new-exit-categories").toFile().apply { mkdirs() }
        val metadata = metadata()
        val store = DiagnosticShardStore(root)
        val categories = listOf(
            ProcessExitCategory.DEPENDENCY_DIED,
            ProcessExitCategory.STARTUP_FAILURE,
            ProcessExitCategory.OTHER,
        )
        val records = categories.mapIndexed { index, category ->
            processExitRecord(
                ByteArray(DiagnosticMetadata.EXIT_FINGERPRINT_BYTES) { (index + 1).toByte() },
                category,
                (index + 1).toLong(),
            )
        }

        assertEquals(3, store.append(metadata, records).persistedRecordCount)

        val snapshot = store.snapshot(metadata)
        assertEquals(categories.toSet(), snapshot.processExitRecords.map { it.category }.toSet())
    }

    @Test
    fun `clear deletion preserves every shard in replacement epoch`() {
        val root = directory.resolve("selective-clear").toFile().apply { mkdirs() }
        val oldMetadata = metadata()
        val replacement = oldMetadata.copy(
            epochBytes = ByteArray(DiagnosticMetadata.EPOCH_BYTES) { 9 },
            hmacKey = ByteArray(DiagnosticMetadata.HMAC_KEY_BYTES) { 8 },
            clearPending = true,
        )
        val store = DiagnosticShardStore(root)
        assertEquals(1, store.append(oldMetadata, listOf(record(1))).persistedRecordCount)
        assertEquals(1, store.append(replacement, listOf(record(2))).persistedRecordCount)

        store.deleteOtherEpochShards(replacement.epochTag)

        assertEquals(0, store.snapshot(oldMetadata).validRecords)
        assertEquals(1, store.snapshot(replacement).validRecords)
    }

    @Test
    fun `partial write is rolled back before reporting no persistence`() {
        val root = directory.resolve("partial-write").toFile().apply { mkdirs() }
        val metadata = metadata()
        val first = record(1, EncodedSeverity.INFO)
        val second = record(2, EncodedSeverity.ERROR)
        val healthy = DiagnosticShardStore(root)
        assertEquals(1, healthy.append(metadata, listOf(first)).persistedRecordCount)
        val shard = root.listFiles()!!.single { it.name.startsWith("shard_") }
        val before = shard.readBytes()
        val failing = DiagnosticShardStore(
            root,
            openAppendOutput = { file -> PartialWriteFailure(file, second.byteCount / 2) },
        )

        val failed = failing.append(metadata, listOf(second))

        assertEquals(0, failed.persistedRecordCount)
        assertEquals(SeverityCounts(), failed.persisted)
        assertArrayEquals(before, shard.readBytes())
        assertEquals(1, healthy.snapshot(metadata).validRecords)

        val control = healthy.append(metadata, listOf(second))
        assertEquals(1, control.persistedRecordCount)
        assertEquals(SeverityCounts(error = 1), control.persisted)
        assertEquals(2, healthy.snapshot(metadata).validRecords)
    }

    @Test
    fun `sync failure rolls back while successful sync commits the same sequence`() {
        val root = directory.resolve("sync-failure").toFile().apply { mkdirs() }
        val metadata = metadata()
        val records = listOf(
            record(1, EncodedSeverity.INFO),
            record(2, EncodedSeverity.ERROR),
            record(3, EncodedSeverity.WARNING),
        )
        val failing = DiagnosticShardStore(root, syncOutput = { throw IOException("sync") })

        val failed = failing.append(metadata, records)

        assertEquals(0, failed.persistedRecordCount)
        assertEquals(SeverityCounts(), failed.persisted)
        assertEquals(0, DiagnosticShardStore(root).snapshot(metadata).validRecords)

        val control = DiagnosticShardStore(root).append(metadata, records)
        assertEquals(3, control.persistedRecordCount)
        assertEquals(SeverityCounts(info = 1, warning = 1, error = 1), control.persisted)
        assertEquals(records.map { it.ndjson }, DiagnosticShardStore(root).snapshot(metadata).validLines)
    }

    @Test
    fun `second shard sync failure preserves exact severity and equal FIFO prefix`() {
        val root = directory.resolve("second-sync-failure").toFile().apply { mkdirs() }
        val metadata = metadata()
        val records = listOf(
            record(1, EncodedSeverity.ERROR),
            record(2, EncodedSeverity.INFO),
            record(3, EncodedSeverity.WARNING),
        )
        root.resolve("shard_${metadata.epochTag}_1970-01-01_0.ndjson").writeBytes(
            ByteArray((DiagnosticShardStore.MAX_SHARD_BYTES - records.first().byteCount).toInt()) {
                '\n'.code.toByte()
            },
        )
        var syncCount = 0
        val failing = DiagnosticShardStore(
            root,
            syncOutput = { output ->
                syncCount++
                if (syncCount == 2) throw IOException("second sync")
                output.fd.sync()
            },
        )

        val result = failing.append(metadata, records)

        assertEquals(1, result.persistedRecordCount)
        assertEquals(SeverityCounts(error = 1), result.persisted)
        val recovered = DiagnosticShardStore(root).snapshot(metadata)
        assertEquals(listOf(records.first().ndjson), recovered.validLines)
        assertEquals(result.persisted, recovered.severities)

        val controlRoot = directory.resolve("second-sync-control").toFile().apply { mkdirs() }
        val control = DiagnosticShardStore(controlRoot).append(metadata, records)
        assertEquals(3, control.persistedRecordCount)
        assertEquals(records.map { it.ndjson }, DiagnosticShardStore(controlRoot).snapshot(metadata).validLines)
    }

    @Test
    fun `close failure after sync reports exactly the committed FIFO records`() {
        val root = directory.resolve("close-failure").toFile().apply { mkdirs() }
        val metadata = metadata()
        val records = listOf(
            record(1, EncodedSeverity.ERROR),
            record(2, EncodedSeverity.INFO),
            record(3, EncodedSeverity.ERROR),
        )
        val store = DiagnosticShardStore(
            root,
            openAppendOutput = { file -> CloseFailureAfterDelegate(file) },
        )

        val result = store.append(metadata, records)

        assertEquals(3, result.persistedRecordCount)
        assertEquals(SeverityCounts(info = 1, error = 2), result.persisted)
        val recovered = DiagnosticShardStore(root).snapshot(metadata)
        assertEquals(records.map { it.ndjson }, recovered.validLines)
        assertEquals(result.persisted, recovered.severities)

        val negativeRoot = directory.resolve("close-negative").toFile().apply { mkdirs() }
        val negative = DiagnosticShardStore(
            negativeRoot,
            syncOutput = { throw IOException("before commit") },
            openAppendOutput = { file -> CloseFailureAfterDelegate(file) },
        ).append(metadata, records)
        assertEquals(0, negative.persistedRecordCount)
        assertEquals(0, DiagnosticShardStore(negativeRoot).snapshot(metadata).validRecords)
    }

    @Test
    fun `append reserves the maximum atomic metadata transient before growth`() {
        val root = directory.resolve("metadata-reserve").toFile().apply { mkdirs() }
        val metadata = metadata()
        val record = record(1)
        val retainedLength =
            DiagnosticStorageBudget.MAX_TOTAL_BYTES -
                DiagnosticStorageBudget.METADATA_WRITE_RESERVE_BYTES -
                record.byteCount
        val shardCount = (retainedLength / DiagnosticShardStore.MAX_SHARD_BYTES).toInt()
        repeat(shardCount) { index ->
            root.resolve("shard_${metadata.epochTag}_1970-01-01_$index.ndjson").writeBytes(
                ByteArray(DiagnosticShardStore.MAX_SHARD_BYTES.toInt()) { '\n'.code.toByte() },
            )
        }
        val remainder = (retainedLength % DiagnosticShardStore.MAX_SHARD_BYTES).toInt()
        if (remainder > 0) {
            root.resolve("shard_${metadata.epochTag}_1970-01-01_$shardCount.ndjson").writeBytes(
                ByteArray(remainder) { '\n'.code.toByte() },
            )
        }

        val result = DiagnosticShardStore(root).append(metadata, listOf(record))

        assertEquals(1, result.persistedRecordCount)
        assertTrue(
            root.listFiles()!!.sumOf(File::length) <=
                DiagnosticStorageBudget.MAX_TOTAL_BYTES -
                DiagnosticStorageBudget.METADATA_WRITE_RESERVE_BYTES,
        )
        assertFalse(root.listFiles()!!.any { it.length() > DiagnosticShardStore.MAX_SHARD_BYTES })
    }

    private companion object {
        const val DAY_MILLIS = 86_400_000L
    }

    private fun metadata() = DiagnosticMetadata(
        epochBytes = ByteArray(DiagnosticMetadata.EPOCH_BYTES) { 1 },
        hmacKey = ByteArray(DiagnosticMetadata.HMAC_KEY_BYTES) { 2 },
        wallHighWaterMillis = 0,
        exitFingerprints = emptyList(),
    )
    private fun diagnosticBuildId(value: String): DiagnosticBuildId =
        DiagnosticBuildId.create(value).fold(
            { error("invalid diagnostic build fixture") },
            { it },
        )


    private fun record(
        wallTimeMillis: Long,
        severity: EncodedSeverity = EncodedSeverity.WARNING,
    ) = EncodedDiagnosticRecord.event(
        severity = severity,
        code = EncodedEventCode.RECOVERY_TRANSITION,
        component = EncodedComponent.DIAGNOSTICS,
        phase = EncodedPhase.UNRESOLVED,
        buildId = SafeIdentifier.checked("build"),
        sessionId = SafeIdentifier.checked("session"),
        wallTimeMillis = wallTimeMillis,
        monotonicTimeMillis = wallTimeMillis,
    )

    private fun processExitRecord(
        fingerprintBytes: ByteArray,
        category: ProcessExitCategory = ProcessExitCategory.CRASH,
        timestampMillis: Long = 1,
    ): EncodedDiagnosticRecord =
        EncodedDiagnosticRecord.processExit(
            exit = SanitizedProcessExit(
                fingerprint = exitFingerprint(fingerprintBytes),
                category = category,
                timestampMillis = timestampMillis,
                importance = ProcessImportance.FOREGROUND,
                status = 1,
                proportionalSetSizeKb = null,
                residentSetSizeKb = null,
                processSummary = null,
                recognizedFrames = emptyList(),
            ),
            buildId = SafeIdentifier.checked("build"),
            sessionId = SafeIdentifier.checked("session"),
            monotonicTimeMillis = timestampMillis,
        )

    private fun exitFingerprint(bytes: ByteArray): ProcessExitFingerprint =
        ProcessExitFingerprint.create(
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes),
        ).fold({ error("invalid fingerprint fixture") }, { it })

    private class PartialWriteFailure(
        file: File,
        private val failAfterBytes: Int,
    ) : FileOutputStream(file, true) {
        private var written = 0

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            val allowed = (failAfterBytes - written).coerceIn(0, length)
            if (allowed > 0) {
                super.write(bytes, offset, allowed)
                written += allowed
            }
            throw IOException("partial write")
        }

        override fun write(value: Int) {
            if (written >= failAfterBytes) throw IOException("partial write")
            super.write(value)
            written++
        }
    }

    private class CloseFailureAfterDelegate(file: File) : FileOutputStream(file, true) {
        override fun close() {
            super.close()
            throw IOException("close")
        }
    }

    private fun facts() = DiagnosticExportFacts(
        appVersion = SafeIdentifier.checked("version"),
        buildType = SafeIdentifier.checked("release"),
        androidSdk = 36,
        manufacturer = SafeIdentifier.checked("google"),
        model = SafeIdentifier.checked("pixel"),
        supportedAbis = listOf(SafeIdentifier.checked("arm64-v8a")),
    )

    private class SimulatedCrash : Error()
}
