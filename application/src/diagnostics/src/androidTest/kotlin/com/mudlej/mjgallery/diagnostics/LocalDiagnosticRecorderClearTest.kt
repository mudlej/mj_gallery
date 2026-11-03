package com.mudlej.mjgallery.diagnostics

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Base64
import kotlin.coroutines.ContinuationInterceptor

class LocalDiagnosticRecorderClearTest {
    @Test
    fun clearDropsEventsRecordedBeforeStorageOpens() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        for (clearBeforeWriter in listOf(false, true)) {
            val root = File(target.cacheDir, "diagnostic-early-clear-${System.nanoTime()}").apply { mkdirs() }
            val context = isolatedContext(target, root)
            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val recorder = recorder(context, scope,
                ioDispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher)
            try {
                recorder.record(postBarrierEvent())
                if (clearBeforeWriter) assertTrue(recorder.clear() is Either.Right)
                yield()
                recorder.refresh()
                assertEquals(if (clearBeforeWriter) 0L else 1L, recorder.summary.value.persisted.error)

                recorder.record(postBarrierEvent())
                recorder.refresh()
                assertEquals(if (clearBeforeWriter) 1L else 2L, recorder.summary.value.persisted.error)
            } finally {
                scope.cancel()
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun clearFailsClosedAndPreservesEpochWhenExitHistoryCannotBeRead() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "diagnostic-clear-${System.nanoTime()}").apply { mkdirs() }
        val context = isolatedContext(target, root)
        val unavailableScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val unavailable = recorder(context, unavailableScope, exitSourceAvailable = false)
        try {
            unavailable.refresh()
            val diagnosticDirectory = File(context.noBackupFilesDir, "diagnostics")
            val metadata = (DiagnosticMetadataStore(File(diagnosticDirectory, "metadata.bin")).read() as MetadataReadResult.Valid).metadata
            val record = EncodedDiagnosticRecord.event(
                severity = EncodedSeverity.ERROR,
                code = EncodedEventCode.RECOVERY_TRANSITION,
                component = EncodedComponent.DIAGNOSTICS,
                phase = EncodedPhase.UNRESOLVED,
                buildId = SafeIdentifier.checked("build"),
                sessionId = SafeIdentifier.checked("session"),
                wallTimeMillis = 1,
                monotonicTimeMillis = 1,
            )
            assertEquals(1, DiagnosticShardStore(diagnosticDirectory).append(metadata, listOf(record)).persistedRecordCount)
            val before = diagnosticDirectory.listFiles()!!.associate { it.name to it.readBytes() }

            when (val result = unavailable.clear()) {
                is Either.Left -> assertEquals(DiagnosticStoreFailureCode.STORAGE_UNAVAILABLE, result.value.code)
                is Either.Right -> fail("Clear succeeded without an authoritative process-exit cursor")
            }

            val afterFailure = diagnosticDirectory.listFiles()!!.associate { it.name to it.readBytes() }
            assertEquals(before.keys, afterFailure.keys)
            before.forEach { (name, bytes) -> assertArrayEquals(bytes, afterFailure.getValue(name)) }
            assertTrue(DiagnosticShardStore(diagnosticDirectory).snapshot(metadata).validRecords == 1L)
        } finally {
            unavailableScope.cancel()
        }

        val availableScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val available = recorder(context, availableScope, exitSourceAvailable = true)
        try {
            available.refresh()
            when (available.clear()) {
                is Either.Left -> fail("Negative control could not clear with an authoritative empty cursor")
                is Either.Right -> Unit
            }
            val entries = File(context.noBackupFilesDir, "diagnostics").listFiles().orEmpty()
            assertFalse(entries.any { it.name.startsWith("shard_") })
        } finally {
            availableScope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun clearFailureAtEveryDurableBoundaryCompletesWithoutDeletingPostBarrierRecords() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        DiagnosticClearBoundary.values().forEach { boundary ->
            val root = File(target.cacheDir, "diagnostic-clear-failure-$boundary-${System.nanoTime()}").apply { mkdirs() }
            val context = isolatedContext(target, root)
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val recorder = recorder(
                context = context,
                scope = scope,
                exitSourceAvailable = true,
                clearBoundaryObserver = failingObserver(boundary, IOException("injected clear failure")),
            )
            try {
                recorder.refresh()
                val directory = File(context.noBackupFilesDir, "diagnostics")
                val oldMetadata = validMetadata(directory)
                assertEquals(
                    1,
                    DiagnosticShardStore(directory).append(oldMetadata, listOf(encodedRecord(100))).persistedRecordCount,
                )
                val oldExport = File(context.cacheDir, "$DIAGNOSTIC_EXPORT_DIRECTORY/old.zip")
                oldExport.parentFile!!.mkdirs()
                oldExport.writeText("old export")

                when (val result = recorder.clear()) {
                    is Either.Left -> assertEquals(DiagnosticStoreFailureCode.WRITE_FAILED, result.value.code)
                    is Either.Right -> fail("Injected failure at $boundary did not produce a typed Clear failure")
                }

                val postBarrier = boundary != DiagnosticClearBoundary.REPLACEMENT_DURABLE
                if (postBarrier) recorder.record(postBarrierEvent())
                recorder.refresh()

                val completed = validMetadata(directory)
                assertFalse(completed.clearPending)
                assertFalse(completed.epochBytes.contentEquals(oldMetadata.epochBytes))
                assertEquals(0, DiagnosticShardStore(directory).snapshot(oldMetadata).validRecords)
                assertEquals(
                    "Post-barrier record count at $boundary; summary=${recorder.summary.value}; files=${directory.listFiles().orEmpty().map { it.name to it.length() }}",
                    if (postBarrier) 1 else 0,
                    DiagnosticShardStore(directory).snapshot(completed).validRecords,
                )
                assertFalse(oldExport.exists())
            } finally {
                scope.cancel()
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun processDeathAtEveryClearBoundaryIsCompletedOnReopen() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        DiagnosticClearBoundary.values().forEach { boundary ->
            val root = File(target.cacheDir, "diagnostic-clear-crash-$boundary-${System.nanoTime()}").apply { mkdirs() }
            val context = isolatedContext(target, root)
            val crashedScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val crashed = recorder(
                context = context,
                scope = crashedScope,
                exitSourceAvailable = true,
                clearBoundaryObserver = failingObserver(boundary, SimulatedCrash()),
            )
            val directory = File(context.noBackupFilesDir, "diagnostics")
            lateinit var oldMetadata: DiagnosticMetadata
            try {
                crashed.refresh()
                oldMetadata = validMetadata(directory)
                assertEquals(
                    1,
                    DiagnosticShardStore(directory).append(oldMetadata, listOf(encodedRecord(100))).persistedRecordCount,
                )
                val oldExport = File(context.cacheDir, "$DIAGNOSTIC_EXPORT_DIRECTORY/old.zip")
                oldExport.parentFile!!.mkdirs()
                oldExport.writeText("old export")
                assertThrowsCrash { crashed.clear() }
            } finally {
                crashedScope.cancel()
            }

            val reopenedScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
            val reopened = recorder(context, reopenedScope, exitSourceAvailable = true)
            try {
                reopened.refresh()
                val completed = validMetadata(directory)
                assertFalse(completed.clearPending)
                assertFalse(completed.epochBytes.contentEquals(oldMetadata.epochBytes))
                assertEquals(0, DiagnosticShardStore(directory).snapshot(oldMetadata).validRecords)
                assertFalse(
                    File(context.cacheDir, "$DIAGNOSTIC_EXPORT_DIRECTORY/old.zip").exists(),
                )
            } finally {
                reopenedScope.cancel()
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun recreatedSummaryReconstructsRetainedExitWithoutANewSourceRecord() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "diagnostic-exit-reopen-${System.nanoTime()}").apply { mkdirs() }
        val context = isolatedContext(target, root)
        val retainedExit = processExit(ProcessExitCategory.NATIVE_CRASH, 2_000, 4)
        val firstScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val first = recorder(context, firstScope, exits = listOf(retainedExit))
        try {
            first.refresh()
            assertEquals(ProcessExitCategory.NATIVE_CRASH, first.summary.value.lastProcessExit)
        } finally {
            firstScope.cancel()
        }

        val reopenedScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val reopened = recorder(context, reopenedScope, exits = listOf(retainedExit))
        try {
            reopened.refresh()
            assertEquals(ProcessExitCategory.NATIVE_CRASH, reopened.summary.value.lastProcessExit)
        } finally {
            reopenedScope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun newestOfMultipleImportedExitsRemainsTheSummaryCategory() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "diagnostic-exit-order-${System.nanoTime()}").apply { mkdirs() }
        val context = isolatedContext(target, root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val recorder = recorder(
            context,
            scope,
            exits = listOf(
                processExit(ProcessExitCategory.ANR, 3_000, 3),
                processExit(ProcessExitCategory.LOW_MEMORY, 2_000, 2),
                processExit(ProcessExitCategory.CRASH, 1_000, 1),
            ),
        )
        try {
            recorder.refresh()
            assertEquals(ProcessExitCategory.ANR, recorder.summary.value.lastProcessExit)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun processExitImportFailureRemainsDegradedUntilASuccessfulRetry() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "diagnostic-exit-health-${System.nanoTime()}").apply { mkdirs() }
        val context = isolatedContext(target, root)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        var available = false
        val source = object : ProcessExitSource {
            override suspend fun newestUnseen(
                limit: Int,
                seen: Set<ProcessExitFingerprint>,
            ): Either<ProcessExitReadFailure, List<SanitizedProcessExit>> = if (available) {
                emptyList<SanitizedProcessExit>().right()
            } else {
                ProcessExitReadFailure(
                    code = ProcessExitReadFailureCode.PLATFORM_UNAVAILABLE,
                    diagnosticId = DiagnosticId.create("exit_health").fold({ error("invalid fixture ID") }, { it }),
                ).left()
            }
        }
        val recorder = recorder(context, scope, processExitSource = source)
        try {
            recorder.refresh()
            assertEquals(DiagnosticHealth.DEGRADED, recorder.summary.value.health)

            recorder.record(postBarrierEvent())
            recorder.refresh()
            assertEquals(DiagnosticHealth.DEGRADED, recorder.summary.value.health)

            available = true
            recorder.refresh()
            assertEquals(DiagnosticHealth.HEALTHY, recorder.summary.value.health)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    private fun recorder(
        context: Context,
        scope: CoroutineScope,
        exitSourceAvailable: Boolean = true,
        exits: List<SanitizedProcessExit> = emptyList(),
        processExitSource: ProcessExitSource? = null,
        clearBoundaryObserver: DiagnosticClearBoundaryObserver = DiagnosticClearBoundaryObserver(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): LocalDiagnosticRecorder {
        val clock = object : DiagnosticClock {
            override fun wallTimeMillis() = 1_000L
            override fun elapsedRealtimeMillis() = 1_000L
        }
        val idGenerator = object : DiagnosticIdGenerator {
            private var next = 0
            override fun nextId(): DiagnosticId = DiagnosticId.create("diagnostic_${next++}")
                .fold({ error("invalid fixture ID") }, { it })
        }
        return LocalDiagnosticRecorder(
            context = context,
            processScope = scope,
            ioDispatcher = ioDispatcher,
            clock = clock,
            keyMaterialSource = object : DiagnosticKeyMaterialSource {
            override fun newHmacSha256Key(): DiagnosticKeyMaterial =
                DiagnosticKeyMaterial.from(ByteArray(DiagnosticKeyMaterial.HMAC_SHA_256_KEY_BYTES) { 2 })
            },
            random = object : DiagnosticRandom {
                private var invocation = 0
                override fun nextBytes(size: Int): ByteArray {
                    invocation++
                    return ByteArray(size) { invocation.toByte() }
                }
            },
            idGenerator = idGenerator,
            processExitSource = processExitSource ?: object : ProcessExitSource {
                override suspend fun newestUnseen(
                    limit: Int,
                    seen: Set<ProcessExitFingerprint>,
                ) = if (exitSourceAvailable) {
                    exits.filterNot { it.fingerprint in seen }.take(limit).right()
                } else {
                    ProcessExitReadFailure(
                        code = ProcessExitReadFailureCode.PLATFORM_UNAVAILABLE,
                        diagnosticId = DiagnosticId.create("exit_read")
                            .fold({ error("invalid fixture ID") }, { it }),
                    ).left()
                }
            },
            mediaKeyCodec = MediaKeyCodec(),
            mirror = DiagnosticEncodedMirror {},
            applicationFacts = DiagnosticApplicationFacts(
                applicationId = context.packageName,
                versionName = "test",
                buildType = "debug",
                mirrorToLogcat = false,
                collectBenchmarkCounts = false,
            ),
            clearBoundaryObserver = clearBoundaryObserver,
        )
    }

    private fun validMetadata(directory: File): DiagnosticMetadata =
        (DiagnosticMetadataStore(File(directory, "metadata.bin")).read() as MetadataReadResult.Valid).metadata

    private fun encodedRecord(wallTimeMillis: Long) = EncodedDiagnosticRecord.event(
        severity = EncodedSeverity.ERROR,
        code = EncodedEventCode.RECOVERY_TRANSITION,
        component = EncodedComponent.DIAGNOSTICS,
        phase = EncodedPhase.UNRESOLVED,
        buildId = SafeIdentifier.checked("build"),
        sessionId = SafeIdentifier.checked("session"),
        wallTimeMillis = wallTimeMillis,
        monotonicTimeMillis = wallTimeMillis,
    )

    private fun postBarrierEvent() = DiagnosticEvent.ExternalFailure(
        component = DiagnosticComponent.FILE_STORAGE,
        failureCode = DiagnosticExternalFailureCode.WRITE_FAILED,
        severity = DiagnosticSeverity.ERROR,
        diagnosticId = DiagnosticId.create("post_barrier").fold({ error("invalid fixture ID") }, { it }),
    )

    private fun processExit(
        category: ProcessExitCategory,
        timestampMillis: Long,
        fingerprintByte: Int,
    ) = SanitizedProcessExit(
        fingerprint = ProcessExitFingerprint.create(
            Base64.getUrlEncoder().withoutPadding().encodeToString(
                ByteArray(DiagnosticMetadata.EXIT_FINGERPRINT_BYTES) { fingerprintByte.toByte() },
            ),
        ).fold({ error("invalid fixture fingerprint") }, { it }),
        category = category,
        timestampMillis = timestampMillis,
        importance = ProcessImportance.FOREGROUND,
        status = 1,
        proportionalSetSizeKb = null,
        residentSetSizeKb = null,
        processSummary = null,
        recognizedFrames = emptyList(),
    )

    private fun failingObserver(
        expectedBoundary: DiagnosticClearBoundary,
        failure: Throwable,
    ) = object : DiagnosticClearBoundaryObserver() {
        override fun crossed(boundary: DiagnosticClearBoundary) {
            if (boundary == expectedBoundary) throw failure
        }
    }

    private suspend fun assertThrowsCrash(block: suspend () -> Unit) {
        try {
            block()
            fail("Injected process death was not observed")
        } catch (_: SimulatedCrash) {}
    }

    private class SimulatedCrash : Error()

    private fun isolatedContext(base: Context, root: File): Context = object : ContextWrapper(base) {
        private val noBackup = File(root, "no-backup").apply { mkdirs() }
        private val cache = File(root, "cache").apply { mkdirs() }

        override fun getNoBackupFilesDir(): File = noBackup
        override fun getCacheDir(): File = cache
    }
}
