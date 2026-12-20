package com.mudlej.mjgallery.feature.settings

import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.diagnostics.DiagnosticExport
import com.mudlej.mjgallery.diagnostics.DiagnosticExportFailure
import com.mudlej.mjgallery.diagnostics.DiagnosticExportFailureCode
import com.mudlej.mjgallery.diagnostics.DiagnosticExportHandle
import com.mudlej.mjgallery.diagnostics.DiagnosticExportRequest
import com.mudlej.mjgallery.diagnostics.DiagnosticExportReview
import com.mudlej.mjgallery.diagnostics.DiagnosticShareRequest
import com.mudlej.mjgallery.diagnostics.DiagnosticShareValidationFailure
import com.mudlej.mjgallery.diagnostics.DiagnosticShareValidationFailureCode
import com.mudlej.mjgallery.diagnostics.DiagnosticShareValidator
import com.mudlej.mjgallery.diagnostics.DiagnosticStore
import com.mudlej.mjgallery.diagnostics.DiagnosticStoreFailure
import com.mudlej.mjgallery.diagnostics.DiagnosticSummary
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticId
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.launch
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension

@OptIn(ExperimentalCoroutinesApi::class)
class DiagnosticExportViewModelTest {
    @JvmField
    @RegisterExtension
    val main = MainDispatcherExtension()

    @Test
    fun `one creation is admitted and exit cancels joins then authoritatively discards its request`() =
        runTest(main.dispatcher.scheduler) {
            val store = FakeDiagnosticStore(createNeverCompletes = true)
            val model = DiagnosticExportViewModel(store, FakeShareValidator())

            model.createExport()
            model.createExport()
            runCurrent()
            val creating = assertInstanceOf(
                DiagnosticExportWorkflowState.Creating::class.java,
                model.state.value,
            )
            assertEquals(1, store.prepared.size)
            assertEquals(1, store.createCalls)

            model.requestExit()
            runCurrent()

            assertTrue(store.creationCancelled)
            assertEquals(listOf(creating.request), store.discarded)
            val navigation = assertInstanceOf(
                DiagnosticExportWorkflowState.AwaitingNavigation::class.java,
                model.state.value,
            )
            assertEquals(ExportCleanupDisposition.CONFIRMED, navigation.cleanupDisposition)
        }

    @Test
    fun `cleanup failure retries or leaves to expiry without claiming cleanup succeeded`() =
        runTest(main.dispatcher.scheduler) {
            val store = FakeDiagnosticStore()
            val model = DiagnosticExportViewModel(store, FakeShareValidator())
            model.createExport()
            runCurrent()
            assertInstanceOf(DiagnosticExportWorkflowState.Ready::class.java, model.state.value)

            store.discardFailure = exportFailure("discard-one")
            model.requestExit()
            runCurrent()
            val failed = assertInstanceOf(
                DiagnosticExportWorkflowState.CleanupFailed::class.java,
                model.state.value,
            )
            assertEquals(ExportCleanupContinuation.NAVIGATE, failed.continuation)

            model.leaveAnyway()
            val left = assertInstanceOf(
                DiagnosticExportWorkflowState.AwaitingNavigation::class.java,
                model.state.value,
            )
            assertEquals(ExportCleanupDisposition.LEFT_TO_EXPIRY, left.cleanupDisposition)
            assertEquals(1, store.discarded.size)

            assertTrue(model.claimNavigation(left.id))
            model.navigationCompleted(left.id, SettingsNavigationResult.FAILED)
            val navigationFailed = assertInstanceOf(
                DiagnosticExportWorkflowState.NavigationFailed::class.java,
                model.state.value,
            )
            assertEquals(ExportCleanupDisposition.LEFT_TO_EXPIRY, navigationFailed.cleanupDisposition)

            model.retry()
            val retryNavigation = assertInstanceOf(
                DiagnosticExportWorkflowState.AwaitingNavigation::class.java,
                model.state.value,
            )
            assertEquals(ExportCleanupDisposition.LEFT_TO_EXPIRY, retryNavigation.cleanupDisposition)
            assertEquals(1, store.discarded.size, "navigation retry must not repeat cleanup")
        }

    @Test
    fun `retry cleanup confirms deletion before navigation and keeps navigation failure separate`() =
        runTest(main.dispatcher.scheduler) {
            val store = FakeDiagnosticStore()
            val model = DiagnosticExportViewModel(store, FakeShareValidator())
            model.createExport()
            runCurrent()
            store.discardFailure = exportFailure("discard-two")
            model.requestExit()
            runCurrent()
            assertInstanceOf(DiagnosticExportWorkflowState.CleanupFailed::class.java, model.state.value)

            store.discardFailure = null
            model.retry()
            runCurrent()
            val navigation = assertInstanceOf(
                DiagnosticExportWorkflowState.AwaitingNavigation::class.java,
                model.state.value,
            )
            assertEquals(ExportCleanupDisposition.CONFIRMED, navigation.cleanupDisposition)
            assertEquals(2, store.discarded.size)

            assertTrue(model.claimNavigation(navigation.id))
            model.navigationCompleted(navigation.id, SettingsNavigationResult.FAILED)
            assertInstanceOf(DiagnosticExportWorkflowState.NavigationFailed::class.java, model.state.value)
            assertEquals(2, store.discarded.size)
        }

    @Test
    fun `typed validation failure retains ready export for a fresh user retry`() =
        runTest(main.dispatcher.scheduler) {
            val validator = FakeShareValidator(
                failure = DiagnosticShareValidationFailure(
                    DiagnosticShareValidationFailureCode.EXPORT_UNAVAILABLE,
                    diagnosticId("validation"),
                ),
            )
            val model = DiagnosticExportViewModel(FakeDiagnosticStore(), validator)
            model.createExport()
            runCurrent()

            model.share()
            val first = assertInstanceOf(
                DiagnosticExportWorkflowState.LaunchRequested::class.java,
                model.state.value,
            )
            assertEquals(null, model.claimShareRequest(first.id))
            assertInstanceOf(
                DiagnosticExportWorkflowState.ShareValidationFailed::class.java,
                model.state.value,
            )
            assertEquals(1, validator.calls)

            model.retry()
            val retry = assertInstanceOf(
                DiagnosticExportWorkflowState.LaunchRequested::class.java,
                model.state.value,
            )
            assertEquals(null, model.claimShareRequest(retry.id))
            assertEquals(2, validator.calls)
            assertInstanceOf(
                DiagnosticExportWorkflowState.ShareValidationFailed::class.java,
                model.state.value,
            )
        }

    @Test
    fun `ambiguous handoff without completion is never discarded`() =
        runTest(main.dispatcher.scheduler) {
            val store = FakeDiagnosticStore()
            val model = DiagnosticExportViewModel(store, FakeShareValidator(failure = null))
            model.createExport()
            runCurrent()
            model.share()
            val pending = assertInstanceOf(
                DiagnosticExportWorkflowState.LaunchRequested::class.java,
                model.state.value,
            )
            assertTrue(model.claimShareRequest(pending.id) != null)
            assertInstanceOf(DiagnosticExportWorkflowState.HandoffAmbiguous::class.java, model.state.value)
            assertTrue(store.discarded.isEmpty())

            model.requestExit()
            runCurrent()
            val navigation = assertInstanceOf(
                DiagnosticExportWorkflowState.AwaitingNavigation::class.java,
                model.state.value,
            )
            assertEquals(ExportCleanupDisposition.HANDED_OFF, navigation.cleanupDisposition)
            assertTrue(store.discarded.isEmpty())
        }

    @Test
    fun `exit before creation needs no cleanup and validation cannot publish after exit`() =
        runTest(main.dispatcher.scheduler) {
            val store = FakeDiagnosticStore()
            val validationStarted = kotlinx.coroutines.CompletableDeferred<Unit>()
            val validator = object : DiagnosticShareValidator {
                override suspend fun validate(
                    export: DiagnosticExport,
                ): Either<DiagnosticShareValidationFailure, com.mudlej.mjgallery.diagnostics.DiagnosticShareRequest> {
                    validationStarted.complete(Unit)
                    awaitCancellation()
                }
            }
            val untouched = DiagnosticExportViewModel(store, validator)

            untouched.requestExit()
            runCurrent()
            val noExport = assertInstanceOf(
                DiagnosticExportWorkflowState.AwaitingNavigation::class.java,
                untouched.state.value,
            )
            assertEquals(ExportCleanupDisposition.NOT_REQUIRED, noExport.cleanupDisposition)
            assertTrue(store.discarded.isEmpty())

            val model = DiagnosticExportViewModel(store, validator)
            model.createExport()
            runCurrent()
            model.share()
            val pending = assertInstanceOf(
                DiagnosticExportWorkflowState.LaunchRequested::class.java,
                model.state.value,
            )
            val validation = launch { model.claimShareRequest(pending.id) }
            validationStarted.await()

            model.requestExit()
            runCurrent()
            validation.cancelAndJoin()

            val navigation = assertInstanceOf(
                DiagnosticExportWorkflowState.AwaitingNavigation::class.java,
                model.state.value,
            )
            assertEquals(ExportCleanupDisposition.CONFIRMED, navigation.cleanupDisposition)
            assertEquals(1, store.discarded.size)
        }

    @Test
    fun `failed creation is discarded before retry uses a fresh single-use request`() =
        runTest(main.dispatcher.scheduler) {
            val store = FakeDiagnosticStore().apply {
                createFailure = exportFailure("create-failed")
            }
            val model = DiagnosticExportViewModel(store, FakeShareValidator())

            model.createExport()
            runCurrent()
            val failed = assertInstanceOf(
                DiagnosticExportWorkflowState.CreateFailed::class.java,
                model.state.value,
            )

            store.createFailure = null
            model.retry()
            runCurrent()

            assertEquals(listOf(failed.request), store.discarded)
            assertEquals(2, store.prepared.size)
            assertInstanceOf(DiagnosticExportWorkflowState.Ready::class.java, model.state.value)
        }

    @Test
    fun `disposed navigation host reports failure and retry never repeats cleanup`() =
        runTest(main.dispatcher.scheduler) {
            val store = FakeDiagnosticStore()
            val model = DiagnosticExportViewModel(store, FakeShareValidator())
            model.createExport()
            runCurrent()
            model.requestExit()
            runCurrent()
            val navigation = model.state.value as DiagnosticExportWorkflowState.AwaitingNavigation
            assertTrue(model.claimNavigation(navigation.id))

            model.navigationHostDisposed()
            assertInstanceOf(DiagnosticExportWorkflowState.NavigationFailed::class.java, model.state.value)
            model.retry()

            assertInstanceOf(DiagnosticExportWorkflowState.AwaitingNavigation::class.java, model.state.value)
            assertEquals(1, store.discarded.size)
        }

    @Test
    fun `a new process owner always starts review without export lookup creation or share`() =
        runTest(main.dispatcher.scheduler) {
            val store = FakeDiagnosticStore()
            val validator = FakeShareValidator()

            val recreated = DiagnosticExportViewModel(store, validator)
            runCurrent()

            assertEquals(DiagnosticExportWorkflowState.Review, recreated.state.value)
            assertTrue(store.prepared.isEmpty())
            assertEquals(0, store.createCalls)
            assertTrue(store.discarded.isEmpty())
            assertEquals(0, validator.calls)
        }

    private inner class FakeDiagnosticStore(
        private val createNeverCompletes: Boolean = false,
    ) : DiagnosticStore {
        override val summary: StateFlow<DiagnosticSummary> = MutableStateFlow(DiagnosticSummary.EMPTY)
        val prepared = mutableListOf<DiagnosticExportRequest>()
        val discarded = mutableListOf<DiagnosticExportRequest>()
        var createCalls = 0
        var creationCancelled = false
        var discardFailure: DiagnosticExportFailure? = null
        var createFailure: DiagnosticExportFailure? = null

        override suspend fun clear(): Either<DiagnosticStoreFailure, Unit> = error("Not used")

        override fun prepareExport(): DiagnosticExportRequest {
            val request = FakeExportRequest(exportHandle("request-${prepared.size + 1}"))
            prepared += request
            return request
        }

        override suspend fun createExport(
            request: DiagnosticExportRequest,
        ): Either<DiagnosticExportFailure, DiagnosticExport> {
            createCalls += 1
            if (createNeverCompletes) {
                try {
                    awaitCancellation()
                } finally {
                    creationCancelled = true
                }
            }
            val prepared = request as FakeExportRequest
            return createFailure?.left() ?: diagnosticExport(prepared.handle).right()
        }

        override suspend fun discardExport(
            request: DiagnosticExportRequest,
        ): Either<DiagnosticExportFailure, Unit> {
            discarded += request
            return discardFailure?.left() ?: Unit.right()
        }
    }

    private inner class FakeShareValidator(
        var failure: DiagnosticShareValidationFailure? = DiagnosticShareValidationFailure(
            DiagnosticShareValidationFailureCode.EXPORT_UNAVAILABLE,
            diagnosticId("default-validation"),
        ),
    ) : DiagnosticShareValidator {
        var calls = 0

        override suspend fun validate(
            export: DiagnosticExport,
        ): Either<DiagnosticShareValidationFailure, DiagnosticShareRequest> {
            calls += 1
            return failure?.left() ?: placeholder(DiagnosticShareRequest::class.java).right()
        }
    }

    private class FakeExportRequest(val handle: DiagnosticExportHandle) : DiagnosticExportRequest

    @Suppress("UNCHECKED_CAST")
    private fun <T> placeholder(type: Class<T>): T {
        val unsafe = sun.misc.Unsafe::class.java.getDeclaredField("theUnsafe")
            .let { it.isAccessible = true; it.get(null) as sun.misc.Unsafe }
        return unsafe.allocateInstance(type) as T
    }

    private fun diagnosticExport(handle: DiagnosticExportHandle) = DiagnosticExport(
        handle = handle,
        createdAtEpochMillis = 1,
        expiresAtEpochMillis = Long.MAX_VALUE,
        byteCount = 1,
        eventCount = 0,
        review = DiagnosticExportReview,
    )

    private fun exportHandle(value: String) = DiagnosticExportHandle.create(value).getOrNull()!!

    private fun diagnosticId(value: String) = DiagnosticId.create(value).getOrNull()!!

    private fun exportFailure(value: String) = DiagnosticExportFailure.Storage(
        diagnosticId = diagnosticId(value),
        code = DiagnosticExportFailureCode.WRITE_FAILED,
    )
}
