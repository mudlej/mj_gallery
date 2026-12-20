package com.mudlej.mjgallery.feature.settings

import android.content.Intent
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.diagnostics.DiagnosticExport
import com.mudlej.mjgallery.diagnostics.DiagnosticExportFailure
import com.mudlej.mjgallery.diagnostics.DiagnosticExportHandle
import com.mudlej.mjgallery.diagnostics.DiagnosticExportRequest
import com.mudlej.mjgallery.diagnostics.DiagnosticExportReview
import com.mudlej.mjgallery.diagnostics.DiagnosticShareRequest
import com.mudlej.mjgallery.diagnostics.DiagnosticShareValidationFailure
import com.mudlej.mjgallery.diagnostics.DiagnosticShareValidator
import com.mudlej.mjgallery.diagnostics.DiagnosticStore
import com.mudlej.mjgallery.diagnostics.DiagnosticStoreFailure
import com.mudlej.mjgallery.diagnostics.DiagnosticSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DiagnosticExportWorkflowAndroidTest {
    @Test
    fun validatedRequestIsTransientClaimedOnceAndKnownLaunchFailureRemainsUnshared() = runBlocking {
        val store = FakeStore()
        val validator = FakeValidator()
        val model = DiagnosticExportViewModel(store, validator)

        model.createExport()
        awaitState<DiagnosticExportWorkflowState.Ready>(model)
        assertEquals(0, validator.calls)

        model.share()
        val pending = awaitState<DiagnosticExportWorkflowState.LaunchRequested>(model)
        assertEquals(validator.request, model.claimShareRequest(pending.id))
        assertEquals(1, validator.calls)
        assertTrue(model.state.value is DiagnosticExportWorkflowState.HandoffAmbiguous)
        assertNull(model.claimShareRequest(pending.id))

        model.shareLaunchFailed(pending.id, DiagnosticShareLaunchFailure.SECURITY_REJECTED)
        assertTrue(model.state.value is DiagnosticExportWorkflowState.ShareLaunchFailed)
        assertEquals(1, validator.calls)

        model.requestExit()
        val navigation = awaitState<DiagnosticExportWorkflowState.AwaitingNavigation>(model)
        assertEquals(ExportCleanupDisposition.CONFIRMED, navigation.cleanupDisposition)
        assertEquals(1, store.discarded.size)
    }

    @Test
    fun successfulOrAmbiguousPlatformHandoffIsNeverReplayedOrImmediatelyDiscarded() = runBlocking {
        val store = FakeStore()
        val model = DiagnosticExportViewModel(store, FakeValidator())

        model.createExport()
        awaitState<DiagnosticExportWorkflowState.Ready>(model)
        model.share()
        val pending = awaitState<DiagnosticExportWorkflowState.LaunchRequested>(model)
        assertTrue(model.claimShareRequest(pending.id) != null)
        assertNull(model.claimShareRequest(pending.id))
        model.shareLaunchCompleted(pending.id)

        model.requestExit()
        val navigation = awaitState<DiagnosticExportWorkflowState.AwaitingNavigation>(model)
        assertEquals(ExportCleanupDisposition.HANDED_OFF, navigation.cleanupDisposition)
        assertTrue(store.discarded.isEmpty())

        val ambiguousStore = FakeStore()
        val ambiguous = DiagnosticExportViewModel(ambiguousStore, FakeValidator())
        ambiguous.createExport()
        awaitState<DiagnosticExportWorkflowState.Ready>(ambiguous)
        ambiguous.share()
        val ambiguousPending = awaitState<DiagnosticExportWorkflowState.LaunchRequested>(ambiguous)
        assertTrue(ambiguous.claimShareRequest(ambiguousPending.id) != null)
        assertTrue(ambiguous.state.value is DiagnosticExportWorkflowState.HandoffAmbiguous)
        assertTrue(ambiguousStore.discarded.isEmpty())

        ambiguous.requestExit()
        val ambiguousNavigation = awaitState<DiagnosticExportWorkflowState.AwaitingNavigation>(ambiguous)
        assertEquals(ExportCleanupDisposition.HANDED_OFF, ambiguousNavigation.cleanupDisposition)
        assertTrue(ambiguousStore.discarded.isEmpty())

        val retainedPlatformTypes = DiagnosticExportViewModel::class.java.declaredFields.map { it.type }
        assertTrue(Intent::class.java !in retainedPlatformTypes)
        assertTrue(Uri::class.java !in retainedPlatformTypes)
        assertTrue(DiagnosticShareRequest::class.java !in retainedPlatformTypes)
    }

    private suspend inline fun <reified T : DiagnosticExportWorkflowState> awaitState(
        model: DiagnosticExportViewModel,
    ): T = withTimeout(5_000) { model.state.first { it is T } as T }

    private class FakeStore : DiagnosticStore {
        override val summary: StateFlow<DiagnosticSummary> = MutableStateFlow(DiagnosticSummary.EMPTY)
        val discarded = mutableListOf<DiagnosticExportRequest>()
        private val request = FakeExportRequest(handle("android-request"))

        override suspend fun clear(): Either<DiagnosticStoreFailure, Unit> = error("Not used")
        override fun prepareExport() = request
        override suspend fun createExport(
            request: DiagnosticExportRequest,
        ): Either<DiagnosticExportFailure, DiagnosticExport> = DiagnosticExport(
            (request as FakeExportRequest).handle,
            createdAtEpochMillis = 1,
            expiresAtEpochMillis = Long.MAX_VALUE,
            byteCount = 1,
            eventCount = 0,
            review = DiagnosticExportReview,
        ).right()
        override suspend fun discardExport(
            request: DiagnosticExportRequest,
        ): Either<DiagnosticExportFailure, Unit> {
            discarded += request
            return Unit.right()
        }
    }

    private class FakeValidator : DiagnosticShareValidator {
        var calls = 0
        val request = DiagnosticShareRequest(Intent(Intent.ACTION_SEND), Uri.parse("content://example/export"))
        override suspend fun validate(
            export: DiagnosticExport,
        ): Either<DiagnosticShareValidationFailure, DiagnosticShareRequest> {
            calls += 1
            return request.right()
        }
    }

    private class FakeExportRequest(val handle: DiagnosticExportHandle) : DiagnosticExportRequest

    companion object {
        private fun handle(value: String) = DiagnosticExportHandle.create(value).getOrNull()!!
    }
}
