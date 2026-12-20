package com.mudlej.mjgallery.diagnostics

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.os.Parcel
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import arrow.core.Either
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

@RunWith(AndroidJUnit4::class)
class AndroidProcessExitSourceTest {
    @Test
    fun platformRuntimeExceptionIsTypedAndLaterExplicitCallRetries() = runBlocking {
        var calls = 0
        val source = AndroidProcessExitSource(
            idGenerator = FixedIdGenerator,
            ioDispatcher = Dispatchers.Unconfined,
            historicalExitReasons = {
                calls++
                if (calls == 1) throw RuntimeException("OEM Binder failure")
                emptyList<ApplicationExitInfo>()
            },
        )

        val failed = source.newestUnseen(1, emptySet())
        val retried = source.newestUnseen(1, emptySet())
        when (failed) {
            is Either.Left -> assertEquals(ProcessExitReadFailureCode.PLATFORM_UNAVAILABLE, failed.value.code)
            is Either.Right -> error("RuntimeException must be translated to a typed failure")
        }
        assertTrue(retried is Either.Right)
        assertEquals(2, calls)
    }

    @SdkSuppress(minSdkVersion = 36)
    @Test
    fun anrFingerprintDoesNotDependOnOptionalEvidenceAvailabilityOrReadSuccess() = runBlocking {
        val info = exitInfo(reason = ApplicationExitInfo.REASON_ANR)
        val withFrames = singleExit(info) {
            ByteArrayInputStream(
                "\"main\" prio=5 tid=1 Runnable\n  at com.mudlej.mjgallery.viewer.Viewer.open(Viewer.kt:42)\n".toByteArray(),
            )
        }
        val absent = singleExit(info) { null }
        val readFailed = singleExit(info) { ThrowingInputStream() }

        assertEquals(1, withFrames.recognizedFrames.size)
        assertTrue(absent.recognizedFrames.isEmpty())
        assertTrue(readFailed.recognizedFrames.isEmpty())
        assertEquals(withFrames.fingerprint, absent.fingerprint)
        assertEquals(withFrames.fingerprint, readFailed.fingerprint)

        val replay = exits(
            source(info) {
                ByteArrayInputStream(
                    "\"main\" prio=5 tid=1 Runnable\n  at com.mudlej.mjgallery.viewer.Viewer.open(Viewer.kt:42)\n".toByteArray(),
                )
            },
            seen = setOf(absent.fingerprint),
        )
        assertTrue(replay.isEmpty())
    }

    @SdkSuppress(minSdkVersion = 36)
    @Test
    fun traceAcquisitionIOExceptionIsUnavailableEvidenceAndDoesNotEscape() = runBlocking {
        val info = exitInfo(reason = ApplicationExitInfo.REASON_ANR)
        val acquisitionFailed = singleExit(info) {
            throw IOException("trace disappeared")
        }
        val absent = singleExit(info) { null }

        assertTrue(acquisitionFailed.recognizedFrames.isEmpty())
        assertEquals(absent.fingerprint, acquisitionFailed.fingerprint)
    }

    @SdkSuppress(minSdkVersion = 36)
    @Test
    fun processSummaryPayloadDoesNotAffectScalarFingerprint() = runBlocking {
        val first = singleExit(exitInfo(summary = summary(route = 1))) { null }
        val second = singleExit(exitInfo(summary = summary(route = 2))) { null }

        assertNotEquals(first.processSummary, second.processSummary)
        assertEquals(first.fingerprint, second.fingerprint)
    }

    @SdkSuppress(minSdkVersion = 36)
    @Test
    fun distinctScalarExitIdentityProducesDistinctFingerprints() = runBlocking {
        val first = singleExit(exitInfo(pid = 101, timestamp = 1_000)) { null }
        val differentPid = singleExit(exitInfo(pid = 102, timestamp = 1_000)) { null }
        val differentTimestamp = singleExit(exitInfo(pid = 101, timestamp = 1_001)) { null }
        val packageUpdated = singleExit(
            exitInfo(reason = ApplicationExitInfo.REASON_PACKAGE_UPDATED),
        ) { null }
        val packageStateChanged = singleExit(
            exitInfo(reason = ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE),
        ) { null }

        assertNotEquals(first.fingerprint, differentPid.fingerprint)
        assertNotEquals(first.fingerprint, differentTimestamp.fingerprint)
        assertNotEquals(packageUpdated.fingerprint, packageStateChanged.fingerprint)
    }

    @SdkSuppress(minSdkVersion = 36)
    @Test
    fun everyExitReasonIsRecorded() = runBlocking {
        val expectations = listOf(
            ApplicationExitInfo.REASON_CRASH to ProcessExitCategory.CRASH,
            ApplicationExitInfo.REASON_CRASH_NATIVE to ProcessExitCategory.NATIVE_CRASH,
            ApplicationExitInfo.REASON_ANR to ProcessExitCategory.ANR,
            ApplicationExitInfo.REASON_LOW_MEMORY to ProcessExitCategory.LOW_MEMORY,
            ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE to ProcessExitCategory.RESOURCE_LIMIT,
            ApplicationExitInfo.REASON_SIGNALED to ProcessExitCategory.SIGNAL,
            ApplicationExitInfo.REASON_PERMISSION_CHANGE to ProcessExitCategory.PERMISSION_CHANGE,
            ApplicationExitInfo.REASON_PACKAGE_UPDATED to ProcessExitCategory.APP_UPDATE,
            ApplicationExitInfo.REASON_PACKAGE_STATE_CHANGE to ProcessExitCategory.APP_UPDATE,
            ApplicationExitInfo.REASON_USER_REQUESTED to ProcessExitCategory.USER_REQUESTED,
            ApplicationExitInfo.REASON_USER_STOPPED to ProcessExitCategory.USER_REQUESTED,
            ApplicationExitInfo.REASON_INITIALIZATION_FAILURE to ProcessExitCategory.STARTUP_FAILURE,
            ApplicationExitInfo.REASON_DEPENDENCY_DIED to ProcessExitCategory.DEPENDENCY_DIED,
            ApplicationExitInfo.REASON_UNKNOWN to ProcessExitCategory.OTHER,
            ApplicationExitInfo.REASON_EXIT_SELF to ProcessExitCategory.OTHER,
            ApplicationExitInfo.REASON_FREEZER to ProcessExitCategory.OTHER,
            ApplicationExitInfo.REASON_OTHER to ProcessExitCategory.OTHER,
        )
        expectations.forEach { (reason, category) ->
            assertEquals(category, singleExit(exitInfo(reason = reason)) { null }.category)
        }
    }

    private fun source(
        info: ApplicationExitInfo,
        trace: () -> InputStream?,
    ): AndroidProcessExitSource = AndroidProcessExitSource(
        idGenerator = FixedIdGenerator,
        ioDispatcher = Dispatchers.Unconfined,
        historicalExitReasons = { listOf(info) },
        traceInputStream = { trace() },
    )

    private suspend fun singleExit(
        info: ApplicationExitInfo,
        trace: () -> InputStream?,
    ): SanitizedProcessExit = exits(source(info, trace)).single()

    private suspend fun exits(
        source: AndroidProcessExitSource,
        seen: Set<ProcessExitFingerprint> = emptySet(),
    ): List<SanitizedProcessExit> = when (val result = source.newestUnseen(16, seen)) {
        is Either.Left -> error("Unexpected typed source failure: ${result.value.code}")
        is Either.Right -> result.value
    }

    private fun exitInfo(
        pid: Int = 101,
        timestamp: Long = 1_000,
        reason: Int = ApplicationExitInfo.REASON_CRASH,
        summary: ByteArray? = null,
    ): ApplicationExitInfo {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeInt(pid)
            parcel.writeInt(10_001)
            parcel.writeInt(10_001)
            parcel.writeInt(10_001)
            parcel.writeString("com.mudlej.mjgallery")
            parcel.writeString("com.mudlej.mjgallery")
            parcel.writeInt(0)
            parcel.writeInt(reason)
            parcel.writeInt(0)
            parcel.writeInt(9)
            parcel.writeInt(ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND)
            parcel.writeLong(1_024)
            parcel.writeLong(2_048)
            parcel.writeLong(timestamp)
            parcel.writeString(null)
            parcel.writeByteArray(summary)
            parcel.writeInt(0)
            parcel.writeInt(0)
            parcel.setDataPosition(0)
            ApplicationExitInfo.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }

    private fun summary(route: Int): ByteArray = byteArrayOf(
        1,
        route.toByte(),
        0,
        0,
        0,
        0,
        0,
    )

    private class ThrowingInputStream : InputStream() {
        override fun read(): Int = throw IOException("evidence read failed")
    }

    private object FixedIdGenerator : DiagnosticIdGenerator {
        override fun nextId(): DiagnosticId = DiagnosticId.create("ABCDEFGHIJKLMNOPQRSTUV")
            .fold({ error("fixed test ID rejected") }, { it })
    }
}
