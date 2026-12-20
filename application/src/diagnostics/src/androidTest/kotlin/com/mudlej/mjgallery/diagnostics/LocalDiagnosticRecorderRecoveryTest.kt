package com.mudlej.mjgallery.diagnostics

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.util.Base64
import kotlin.coroutines.ContinuationInterceptor

class LocalDiagnosticRecorderRecoveryTest {
    @Test
    fun previousUtcDayExitAloneAllowsSnapshotRefreshExportAndClear() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val now = 2 * DAY_MILLIS + 10_000L
        val exitMillis = DAY_MILLIS + 5_000L
        val exit = processExit(ProcessExitCategory.CRASH, exitMillis, 7)
        val dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        for (operation in listOf("refresh", "export", "clear")) {
            val root = File(target.cacheDir, "diagnostic-prev-day-$operation-${System.nanoTime()}").apply { mkdirs() }
            val context = isolatedContext(target, root)
            val directory = File(context.noBackupFilesDir, DIAGNOSTIC_STORAGE_DIRECTORY).apply { mkdirs() }
            val metadata = DiagnosticMetadata(
                epochBytes = ByteArray(DiagnosticMetadata.EPOCH_BYTES) { 1 },
                hmacKey = ByteArray(DiagnosticMetadata.HMAC_KEY_BYTES) { 2 },
                wallHighWaterMillis = now,
                exitFingerprints = emptyList(),
            )
            DiagnosticMetadataStore(File(directory, DIAGNOSTIC_METADATA_FILE)).write(metadata)
            assertEquals(
                1,
                DiagnosticShardStore(directory).append(metadata, listOf(encodedProcessExit(exit))).persistedRecordCount,
            )
            val snapshot = DiagnosticShardStore(directory).snapshot(metadata)
            val period = DiagnosticRetentionPeriod(snapshot.oldestWallTimeMillis, snapshot.newestWallTimeMillis)
            assertEquals(exitMillis, period.oldestEpochMillis)
            assertEquals(exitMillis, period.newestEpochMillis)

            val scope = CoroutineScope(coroutineContext + SupervisorJob())
            val recorder = recorder(
                context = context,
                scope = scope,
                exits = listOf(exit),
                clock = fixedClock(now),
                ioDispatcher = dispatcher,
            )
            scope.cancel()
            try {
                when (operation) {
                    "refresh" -> {
                        recorder.refresh()
                        assertEquals(DiagnosticHealth.HEALTHY, recorder.summary.value.health)
                        assertEquals(exitMillis, recorder.summary.value.retainedPeriod.oldestEpochMillis)
                        assertEquals(exitMillis, recorder.summary.value.retainedPeriod.newestEpochMillis)
                    }
                    "export" -> {
                        val result = recorder.createExport(recorder.prepareExport())
                        assertTrue("Export failed: $result", result is Either.Right)
                        assertEquals(DiagnosticHealth.HEALTHY, recorder.summary.value.health)
                        assertEquals(exitMillis, recorder.summary.value.retainedPeriod.oldestEpochMillis)
                    }
                    else -> {
                        val result = recorder.clear()
                        assertTrue("Clear failed: $result", result is Either.Right)
                    }
                }
            } finally {
                scope.cancel()
                root.deleteRecursively()
            }
        }
    }

    @Test
    fun absorbedAppendFailurePublishesUnavailableAndCountsLostEvents() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "diagnostic-partial-append-${System.nanoTime()}").apply { mkdirs() }
        val context = isolatedContext(target, root)
        val dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        val recorder = recorder(
            context = context,
            scope = scope,
            ioDispatcher = dispatcher,
            createShardStore = { directory ->
                DiagnosticShardStore(directory, syncOutput = { throw IOException("injected sync failure") })
            },
        )
        scope.cancel()
        try {
            recorder.refresh()
            recorder.record(
                DiagnosticEvent.ExternalFailure(
                    component = DiagnosticComponent.FILE_STORAGE,
                    failureCode = DiagnosticExternalFailureCode.WRITE_FAILED,
                    severity = DiagnosticSeverity.ERROR,
                    diagnosticId = DiagnosticId.create("partial_append").fold({ error("invalid fixture ID") }, { it }),
                ),
            )
            recorder.refresh()

            assertEquals(DiagnosticHealth.UNAVAILABLE, recorder.summary.value.health)
            assertEquals(0L, recorder.summary.value.persisted.error)
            assertEquals(1L, recorder.summary.value.dropped.error)
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    @Test
    fun undeletableExpiredExportDoesNotFailOpenOrExportWhileClearStaysStrict() = runBlocking {
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val root = File(target.cacheDir, "diagnostic-cleanup-failure-${System.nanoTime()}").apply { mkdirs() }
        val context = isolatedContext(target, root)
        val dispatcher = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher
        val exports = File(context.cacheDir, DIAGNOSTIC_EXPORT_DIRECTORY).apply { mkdirs() }
        val scope = CoroutineScope(coroutineContext + SupervisorJob())
        recorder(context = context, scope = scope, clock = fixedClock(1_000L), ioDispatcher = dispatcher).refresh()
        val stuck = File(exports, "diagnostic-stuck.zip").apply {
            writeText("stuck")
            setLastModified(1)
        }
        val writer = DiagnosticExportWriter(exports, deleteFile = { false })
        val recorder = recorder(
            context = context,
            scope = scope,
            clock = fixedClock(1_000L),
            ioDispatcher = dispatcher,
            exportWriterOverride = writer,
        )
        scope.cancel()
        try {
            recorder.refresh()
            assertEquals(DiagnosticHealth.HEALTHY, recorder.summary.value.health)
            assertTrue(recorder.createExport(recorder.prepareExport()) is Either.Right)
            assertTrue(stuck.exists())

            when (val result = recorder.clear()) {
                is Either.Left -> assertEquals(DiagnosticStoreFailureCode.WRITE_FAILED, result.value.code)
                is Either.Right -> fail("Clear must stay strict when an export cannot be removed")
            }
            assertTrue(stuck.exists())
        } finally {
            scope.cancel()
            root.deleteRecursively()
        }
    }

    private fun recorder(
        context: Context,
        scope: CoroutineScope,
        exits: List<SanitizedProcessExit> = emptyList(),
        clock: DiagnosticClock = fixedClock(1_000L),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        createShardStore: (File) -> DiagnosticShardStore = { DiagnosticShardStore(it) },
        exportWriterOverride: DiagnosticExportWriter? = null,
    ): LocalDiagnosticRecorder {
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
            processExitSource = object : ProcessExitSource {
                override suspend fun newestUnseen(
                    limit: Int,
                    seen: Set<ProcessExitFingerprint>,
                ): Either<ProcessExitReadFailure, List<SanitizedProcessExit>> =
                    exits.filterNot { it.fingerprint in seen }.take(limit).right()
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
            createShardStore = createShardStore,
            exportWriterOverride = exportWriterOverride,
        )
    }

    private fun encodedProcessExit(exit: SanitizedProcessExit): EncodedDiagnosticRecord =
        EncodedDiagnosticRecord.processExit(
            exit = exit,
            buildId = SafeIdentifier.checked("build"),
            sessionId = SafeIdentifier.checked("session"),
            monotonicTimeMillis = exit.timestampMillis,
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

    private fun fixedClock(wallMillis: Long) = object : DiagnosticClock {
        override fun wallTimeMillis() = wallMillis
        override fun elapsedRealtimeMillis() = wallMillis
    }

    private fun isolatedContext(base: Context, root: File): Context = object : ContextWrapper(base) {
        private val noBackup = File(root, "no-backup").apply { mkdirs() }
        private val cache = File(root, "cache").apply { mkdirs() }

        override fun getNoBackupFilesDir(): File = noBackup
        override fun getCacheDir(): File = cache
    }

    private companion object {
        const val DAY_MILLIS = 86_400_000L
    }
}
