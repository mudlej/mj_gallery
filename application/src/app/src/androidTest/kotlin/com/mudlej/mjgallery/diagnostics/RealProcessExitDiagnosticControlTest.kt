package com.mudlej.mjgallery.diagnostics

import android.os.Bundle
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.MjGalleryApplication
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportIncludedCategory
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitCategory
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitFingerprint
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RealProcessExitDiagnosticControlTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val recorder: LocalDiagnosticRecorder
        get() = (instrumentation.targetContext.applicationContext as MjGalleryApplication)
            .localDiagnosticRecorder

    @Test
    fun captureDurableProcessExitBaseline() {
        val evidence = refreshEvidence()
        sendReceipt(
            RECEIPT_CURSOR to evidence.durableCursor.joinToString(",") { it.value }.ifEmpty { EMPTY_CURSOR },
            RECEIPT_RECORD_COUNT to evidence.records.size.toString(),
        )
    }

    @Test
    fun importRealProcessExit() {
        val baseline = cursorArgument(BASELINE_CURSOR_ARGUMENT)
        val wallStart = longArgument(KILL_WALL_START_ARGUMENT)
        val wallEnd = longArgument(KILL_WALL_END_ARGUMENT)
        val elapsedStart = longArgument(KILL_ELAPSED_START_ARGUMENT)
        val elapsedEnd = longArgument(KILL_ELAPSED_END_ARGUMENT)
        assertBoundedKillWindow(wallStart, wallEnd, elapsedStart, elapsedEnd)

        val baselineSet = baseline.toSet()
        val importDeadline = SystemClock.elapsedRealtime() + PROCESS_EXIT_IMPORT_TIMEOUT_MILLIS
        var evidence = refreshEvidence()
        var matchingKillRecords = matchingKillRecords(evidence, baselineSet, wallStart, wallEnd)
        while (matchingKillRecords.isEmpty() && SystemClock.elapsedRealtime() < importDeadline) {
            SystemClock.sleep(PROCESS_EXIT_IMPORT_RETRY_MILLIS)
            evidence = refreshEvidence()
            matchingKillRecords = matchingKillRecords(evidence, baselineSet, wallStart, wallEnd)
        }
        assertEquals(
            "The production recorder did not durably import exactly one USER_REQUESTED exit from the external kill window",
            1,
            matchingKillRecords.size,
        )
        val imported = matchingKillRecords.single()
        assertTrue(
            "The imported exit fingerprint did not advance the durable cursor",
            imported.fingerprint in evidence.durableCursor && evidence.durableCursor != baseline,
        )

        sendReceipt(
            RECEIPT_CURSOR to evidence.durableCursor.joinToString(",") { it.value },
            RECEIPT_FINGERPRINT to imported.fingerprint.value,
            RECEIPT_TIMESTAMP to imported.timestampMillis.toString(),
        )
    }

    @Test
    fun verifyProcessExitDurabilityAndExport() {
        val expectedCursor = cursorArgument(EXPECTED_CURSOR_ARGUMENT)
        val expectedFingerprint = fingerprintArgument(EXPECTED_FINGERPRINT_ARGUMENT)
        val expectedTimestamp = longArgument(EXPECTED_TIMESTAMP_ARGUMENT)

        val evidence = refreshEvidence()
        assertTrue(
            "The durable process-exit cursor lost entries across the second restart",
            evidence.durableCursor.containsAll(expectedCursor),
        )
        val durableRecord = evidence.records.singleOrNull { record ->
            record.fingerprint == expectedFingerprint &&
                record.category == ProcessExitCategory.USER_REQUESTED &&
                record.timestampMillis == expectedTimestamp
        }
        assertTrue("The imported real process-exit record was lost across the second restart", durableRecord != null)

        val export = runBlocking { recorder.createExport() }.fold(
            { failure -> throw AssertionError("Production diagnostic export failed: $failure") },
            { it },
        )
        val exportFile = File(
            File(instrumentation.targetContext.cacheDir, LocalDiagnosticRecorder.EXPORT_DIRECTORY),
            "diagnostic-${export.handle.value}.zip",
        )
        assertTrue("Production diagnostic export artifact was not durable", exportFile.isFile)
        val exitEntryName = DiagnosticExportIncludedCategory.SANITIZED_PROCESS_EXIT_EVIDENCE.zipEntryName
        val expectedFingerprintField = "\"exit_fingerprint\":\"${expectedFingerprint.value}\""
        val expectedCategoryField = "\"exit_category\":\"user_requested\""
        val expectedWallField = "\"wall_ms\":$expectedTimestamp,"
        val exportedLines = ZipFile(exportFile).use { archive ->
            val entry = archive.getEntry(exitEntryName)
                ?: throw AssertionError("Production export omitted $exitEntryName")
            archive.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { it.readLines() }
        }
        assertEquals(
            "Production export did not contain exactly one sanitized record for the killed process",
            1,
            exportedLines.count { line ->
                expectedFingerprintField in line &&
                    expectedCategoryField in line &&
                    expectedWallField in line
            },
        )
        runBlocking { recorder.discardExport(export) }.fold(
            { failure -> throw AssertionError("Could not discard verified production export: $failure") },
            {},
        )
    }

    private fun refreshEvidence(): DiagnosticProcessExitEvidence = runBlocking {
        recorder.refreshProcessExitEvidence()
            ?: throw AssertionError("ActivityManager process-exit import or durable recorder storage was unavailable")
    }

    private fun matchingKillRecords(
        evidence: DiagnosticProcessExitEvidence,
        baseline: Set<ProcessExitFingerprint>,
        wallStart: Long,
        wallEnd: Long,
    ) = evidence.records.filter { record ->
        record.fingerprint !in baseline &&
            record.category == ProcessExitCategory.USER_REQUESTED &&
            record.timestampMillis in wallStart..wallEnd
    }

    private fun assertBoundedKillWindow(
        wallStart: Long,
        wallEnd: Long,
        elapsedStart: Long,
        elapsedEnd: Long,
    ) {
        assertTrue("The external wall-clock kill window was reversed", wallEnd >= wallStart)
        assertTrue("The external monotonic kill window was reversed", elapsedEnd >= elapsedStart)
        assertTrue("The external wall-clock kill window was not bounded", wallEnd - wallStart <= MAX_KILL_WINDOW_MILLIS)
        assertTrue(
            "The external monotonic kill window was not bounded",
            elapsedEnd - elapsedStart <= MAX_KILL_WINDOW_MILLIS,
        )
        assertTrue(
            "The device rebooted after the external monotonic kill receipt was captured",
            SystemClock.elapsedRealtime() >= elapsedEnd,
        )
    }

    private fun cursorArgument(name: String): List<ProcessExitFingerprint> {
        val encoded = requiredArgument(name)
        if (encoded == EMPTY_CURSOR) return emptyList()
        val values = encoded.split(',')
        assertTrue("$name contained duplicate cursor entries", values.distinct().size == values.size)
        return values.map { value ->
            ProcessExitFingerprint.create(value).fold(
                { throw AssertionError("$name contained a non-canonical fingerprint") },
                { it },
            )
        }
    }

    private fun fingerprintArgument(name: String): ProcessExitFingerprint =
        ProcessExitFingerprint.create(requiredArgument(name)).fold(
            { throw AssertionError("$name contained a non-canonical fingerprint") },
            { it },
        )

    private fun longArgument(name: String): Long = requiredArgument(name).toLongOrNull()
        ?.takeIf { it >= 0L }
        ?: throw AssertionError("$name was not a non-negative integer")

    private fun requiredArgument(name: String): String = InstrumentationRegistry.getArguments()
        .getString(name)
        ?.takeIf(String::isNotBlank)
        ?: throw AssertionError("Missing instrumentation argument $name")

    private fun sendReceipt(vararg entries: Pair<String, String>) {
        val receipt = Bundle()
        entries.forEach { (key, value) -> receipt.putString(key, value) }
        instrumentation.sendStatus(RECEIPT_STATUS_CODE, receipt)
    }

    private companion object {
        const val BASELINE_CURSOR_ARGUMENT = "mjProcessExitBaselineCursor"
        const val KILL_WALL_START_ARGUMENT = "mjProcessExitKillWallStart"
        const val KILL_WALL_END_ARGUMENT = "mjProcessExitKillWallEnd"
        const val KILL_ELAPSED_START_ARGUMENT = "mjProcessExitKillElapsedStart"
        const val KILL_ELAPSED_END_ARGUMENT = "mjProcessExitKillElapsedEnd"
        const val EXPECTED_CURSOR_ARGUMENT = "mjExpectedProcessExitCursor"
        const val EXPECTED_FINGERPRINT_ARGUMENT = "mjExpectedProcessExitFingerprint"
        const val EXPECTED_TIMESTAMP_ARGUMENT = "mjExpectedProcessExitTimestamp"
        const val RECEIPT_CURSOR = "mjProcessExitCursor"
        const val RECEIPT_RECORD_COUNT = "mjProcessExitRecordCount"
        const val RECEIPT_FINGERPRINT = "mjProcessExitFingerprint"
        const val RECEIPT_TIMESTAMP = "mjProcessExitTimestamp"
        const val EMPTY_CURSOR = "-"
        const val RECEIPT_STATUS_CODE = 2
        const val MAX_KILL_WINDOW_MILLIS = 30_000L
        const val PROCESS_EXIT_IMPORT_TIMEOUT_MILLIS = 10_000L
        const val PROCESS_EXIT_IMPORT_RETRY_MILLIS = 100L
    }
}
