package com.mudlej.mjgallery.feature.settings

import android.content.ActivityNotFoundException
import android.text.BidiFormatter
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import arrow.core.Either
import com.mudlej.mjgallery.diagnostics.DiagnosticExport
import com.mudlej.mjgallery.diagnostics.DiagnosticExportFailure
import com.mudlej.mjgallery.diagnostics.DiagnosticExportRequest
import com.mudlej.mjgallery.diagnostics.DiagnosticExportReview
import com.mudlej.mjgallery.diagnostics.DiagnosticShareRequest
import com.mudlej.mjgallery.diagnostics.DiagnosticShareValidationFailure
import com.mudlej.mjgallery.diagnostics.DiagnosticShareValidator
import com.mudlej.mjgallery.diagnostics.DiagnosticStore
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal enum class ExportCleanupDisposition {
    NOT_REQUIRED,
    CONFIRMED,
    LEFT_TO_EXPIRY,
    HANDED_OFF,
}

internal enum class ExportCleanupContinuation { NAVIGATE, CREATE }

internal enum class DiagnosticShareLaunchFailure { NO_HANDLER, SECURITY_REJECTED }

internal sealed interface DiagnosticExportWorkflowState {
    data object Review : DiagnosticExportWorkflowState
    data class Creating(val request: DiagnosticExportRequest) : DiagnosticExportWorkflowState
    data class Ready(
        val request: DiagnosticExportRequest,
        val export: DiagnosticExport,
    ) : DiagnosticExportWorkflowState
    data class CreateFailed(
        val request: DiagnosticExportRequest,
        val failure: DiagnosticExportFailure,
    ) : DiagnosticExportWorkflowState

    data class ValidatingShare(
        val id: Long,
        val request: DiagnosticExportRequest,
        val export: DiagnosticExport,
    ) : DiagnosticExportWorkflowState
    data class ShareValidationFailed(
        val request: DiagnosticExportRequest,
        val export: DiagnosticExport,
        val failure: DiagnosticShareValidationFailure,
    ) : DiagnosticExportWorkflowState

    data class LaunchRequested(
        val id: Long,
        val request: DiagnosticExportRequest,
        val export: DiagnosticExport,
    ) : DiagnosticExportWorkflowState

    data class HandoffAmbiguous(
        val id: Long,
        val request: DiagnosticExportRequest,
        val export: DiagnosticExport,
    ) : DiagnosticExportWorkflowState

    data class HandedOff(val id: Long, val export: DiagnosticExport) : DiagnosticExportWorkflowState

    data class ShareLaunchFailed(
        val request: DiagnosticExportRequest,
        val export: DiagnosticExport,
        val failure: DiagnosticShareLaunchFailure,
    ) : DiagnosticExportWorkflowState

    data object Exiting : DiagnosticExportWorkflowState

    data class CleanupFailed(
        val request: DiagnosticExportRequest,
        val failure: DiagnosticExportFailure,
        val continuation: ExportCleanupContinuation,
    ) : DiagnosticExportWorkflowState

    data class AwaitingNavigation(
        val id: Long,
        val cleanupDisposition: ExportCleanupDisposition,
    ) : DiagnosticExportWorkflowState

    data class NavigationInFlight(
        val id: Long,
        val cleanupDisposition: ExportCleanupDisposition,
    ) : DiagnosticExportWorkflowState

    data class NavigationFailed(
        val cleanupDisposition: ExportCleanupDisposition,
    ) : DiagnosticExportWorkflowState
}

@HiltViewModel
internal class DiagnosticExportViewModel @Inject constructor(
    private val store: DiagnosticStore,
    private val shareValidator: DiagnosticShareValidator,
) : ViewModel() {
    private val mutableState = MutableStateFlow<DiagnosticExportWorkflowState>(
        DiagnosticExportWorkflowState.Review,
    )
    val state: StateFlow<DiagnosticExportWorkflowState> = mutableState.asStateFlow()

    private var creationJob: Job? = null
    private var exitJob: Job? = null
    private var nextRequestId = 1L

    fun createExport() {
        if (mutableState.value != DiagnosticExportWorkflowState.Review || activeWork()) return
        startCreate()
    }

    fun share() {
        val ready = when (val current = mutableState.value) {
            is DiagnosticExportWorkflowState.Ready -> current
            is DiagnosticExportWorkflowState.ShareValidationFailed ->
                DiagnosticExportWorkflowState.Ready(current.request, current.export)
            is DiagnosticExportWorkflowState.ShareLaunchFailed ->
                DiagnosticExportWorkflowState.Ready(current.request, current.export)
            else -> return
        }
        if (activeWork()) return
        mutableState.value = DiagnosticExportWorkflowState.LaunchRequested(
            id = nextId(),
            request = ready.request,
            export = ready.export,
        )
    }

    suspend fun claimShareRequest(id: Long): DiagnosticShareRequest? {
        val requested = mutableState.value as? DiagnosticExportWorkflowState.LaunchRequested ?: return null
        if (requested.id != id) return null
        val validating = DiagnosticExportWorkflowState.ValidatingShare(
            id,
            requested.request,
            requested.export,
        )
        if (!mutableState.compareAndSet(requested, validating)) return null
        val validated = try {
            shareValidator.validate(requested.export)
        } catch (cancelled: CancellationException) {
            mutableState.compareAndSet(
                validating,
                DiagnosticExportWorkflowState.Ready(requested.request, requested.export),
            )
            throw cancelled
        }
        return when (validated) {
            is Either.Left -> {
                mutableState.compareAndSet(
                    validating,
                    DiagnosticExportWorkflowState.ShareValidationFailed(
                        requested.request,
                        requested.export,
                        validated.value,
                    ),
                )
                null
            }
            is Either.Right -> {
                val ambiguous = DiagnosticExportWorkflowState.HandoffAmbiguous(
                    id,
                    requested.request,
                    requested.export,
                )
                if (mutableState.compareAndSet(validating, ambiguous)) validated.value else null
            }
        }
    }

    fun shareLaunchCompleted(id: Long) {
        val current = mutableState.value as? DiagnosticExportWorkflowState.HandoffAmbiguous ?: return
        if (current.id == id) {
            mutableState.value = DiagnosticExportWorkflowState.HandedOff(id, current.export)
        }
    }

    fun shareLaunchFailed(id: Long, failure: DiagnosticShareLaunchFailure) {
        val current = mutableState.value as? DiagnosticExportWorkflowState.HandoffAmbiguous ?: return
        if (current.id == id) {
            mutableState.value = DiagnosticExportWorkflowState.ShareLaunchFailed(
                current.request,
                current.export,
                failure,
            )
        }
    }

    fun requestExit() {
        val current = mutableState.value
        if (
            current is DiagnosticExportWorkflowState.Exiting ||
            current is DiagnosticExportWorkflowState.AwaitingNavigation ||
            current is DiagnosticExportWorkflowState.NavigationInFlight ||
            activeExit()
        ) return
        if (current is DiagnosticExportWorkflowState.NavigationFailed) {
            queueNavigation(current.cleanupDisposition)
            return
        }
        mutableState.value = DiagnosticExportWorkflowState.Exiting
        exitJob = viewModelScope.launch {
            creationJob?.cancelAndJoin()
            val request = current.cleanupRequest()
            if (request == null) {
                queueNavigation(
                    if (
                        current is DiagnosticExportWorkflowState.HandoffAmbiguous ||
                        current is DiagnosticExportWorkflowState.HandedOff
                    ) {
                        ExportCleanupDisposition.HANDED_OFF
                    } else {
                        ExportCleanupDisposition.NOT_REQUIRED
                    },
                )
            } else {
                when (val discarded = store.discardExport(request)) {
                    is Either.Right -> queueNavigation(ExportCleanupDisposition.CONFIRMED)
                    is Either.Left -> mutableState.value = DiagnosticExportWorkflowState.CleanupFailed(
                        request = request,
                        failure = discarded.value,
                        continuation = ExportCleanupContinuation.NAVIGATE,
                    )
                }
            }
        }
    }

    fun retry() {
        when (val current = mutableState.value) {
            is DiagnosticExportWorkflowState.CreateFailed -> cleanup(
                current.request,
                ExportCleanupContinuation.CREATE,
            )
            is DiagnosticExportWorkflowState.ShareValidationFailed -> share()
            is DiagnosticExportWorkflowState.ShareLaunchFailed -> share()
            is DiagnosticExportWorkflowState.CleanupFailed -> cleanup(
                current.request,
                current.continuation,
            )
            is DiagnosticExportWorkflowState.NavigationFailed -> queueNavigation(current.cleanupDisposition)
            else -> Unit
        }
    }

    fun leaveAnyway() {
        if (mutableState.value is DiagnosticExportWorkflowState.CleanupFailed && !activeExit()) {
            queueNavigation(ExportCleanupDisposition.LEFT_TO_EXPIRY)
        }
    }

    fun claimNavigation(id: Long): Boolean {
        val current = mutableState.value as? DiagnosticExportWorkflowState.AwaitingNavigation ?: return false
        if (current.id != id) return false
        mutableState.value = DiagnosticExportWorkflowState.NavigationInFlight(id, current.cleanupDisposition)
        return true
    }

    fun navigationCompleted(id: Long, result: SettingsNavigationResult) {
        val current = mutableState.value as? DiagnosticExportWorkflowState.NavigationInFlight ?: return
        if (current.id != id) return
        mutableState.value = if (result == SettingsNavigationResult.SUCCEEDED) {
            DiagnosticExportWorkflowState.Exiting
        } else {
            DiagnosticExportWorkflowState.NavigationFailed(current.cleanupDisposition)
        }
    }

    fun navigationHostDisposed() {
        val current = mutableState.value as? DiagnosticExportWorkflowState.NavigationInFlight ?: return
        mutableState.value = DiagnosticExportWorkflowState.NavigationFailed(current.cleanupDisposition)
    }

    private fun startCreate() {
        val request = store.prepareExport()
        mutableState.value = DiagnosticExportWorkflowState.Creating(request)
        creationJob = viewModelScope.launch {
            mutableState.value = when (val created = store.createExport(request)) {
                is Either.Right -> DiagnosticExportWorkflowState.Ready(request, created.value)
                is Either.Left -> DiagnosticExportWorkflowState.CreateFailed(request, created.value)
            }
        }
    }

    private fun cleanup(
        request: DiagnosticExportRequest,
        continuation: ExportCleanupContinuation,
    ) {
        if (activeWork()) return
        mutableState.value = DiagnosticExportWorkflowState.Exiting
        exitJob = viewModelScope.launch {
            when (val discarded = store.discardExport(request)) {
                is Either.Left -> mutableState.value = DiagnosticExportWorkflowState.CleanupFailed(
                    request,
                    discarded.value,
                    continuation,
                )
                is Either.Right -> when (continuation) {
                    ExportCleanupContinuation.NAVIGATE -> queueNavigation(ExportCleanupDisposition.CONFIRMED)
                    ExportCleanupContinuation.CREATE -> startCreate()
                }
            }
        }
    }

    private fun queueNavigation(disposition: ExportCleanupDisposition) {
        mutableState.value = DiagnosticExportWorkflowState.AwaitingNavigation(nextId(), disposition)
    }

    private fun DiagnosticExportWorkflowState.cleanupRequest(): DiagnosticExportRequest? = when (this) {
        DiagnosticExportWorkflowState.Review,
        DiagnosticExportWorkflowState.Exiting,
        is DiagnosticExportWorkflowState.AwaitingNavigation,
        is DiagnosticExportWorkflowState.NavigationInFlight,
        is DiagnosticExportWorkflowState.NavigationFailed,
        is DiagnosticExportWorkflowState.HandoffAmbiguous,
        is DiagnosticExportWorkflowState.HandedOff,
        -> null
        is DiagnosticExportWorkflowState.Creating -> request
        is DiagnosticExportWorkflowState.Ready -> request
        is DiagnosticExportWorkflowState.CreateFailed -> request
        is DiagnosticExportWorkflowState.ValidatingShare -> request
        is DiagnosticExportWorkflowState.ShareValidationFailed -> request
        is DiagnosticExportWorkflowState.LaunchRequested -> request
        is DiagnosticExportWorkflowState.ShareLaunchFailed -> request
        is DiagnosticExportWorkflowState.CleanupFailed -> request
    }

    private fun activeWork(): Boolean =
        creationJob?.isActive == true || activeExit()

    private fun activeExit(): Boolean = exitJob?.isActive == true

    private fun nextId(): Long = nextRequestId++
}

@Composable
fun DiagnosticExportRoute(
    hiltViewModelFactory: ViewModelProvider.Factory,
    backNavigation: SettingsBackNavigation,
) {
    val model: DiagnosticExportViewModel = viewModel(factory = hiltViewModelFactory)
    val workflow by model.state.collectAsStateWithLifecycle()
    val activity = LocalContext.current.findActivity()

    BackHandler(onBack = model::requestExit)

    val launchId = when (val current = workflow) {
        is DiagnosticExportWorkflowState.LaunchRequested -> current.id
        is DiagnosticExportWorkflowState.ValidatingShare -> current.id
        is DiagnosticExportWorkflowState.HandoffAmbiguous -> current.id
        else -> null
    }
    LaunchedEffect(launchId) {
        val pendingId = launchId ?: return@LaunchedEffect
        val request = model.claimShareRequest(pendingId) ?: return@LaunchedEffect
        try {
            activity.startActivity(request.chooserIntent)
            model.shareLaunchCompleted(pendingId)
        } catch (_: ActivityNotFoundException) {
            model.shareLaunchFailed(pendingId, DiagnosticShareLaunchFailure.NO_HANDLER)
        } catch (_: SecurityException) {
            model.shareLaunchFailed(pendingId, DiagnosticShareLaunchFailure.SECURITY_REJECTED)
        }
    }

    val navigation = workflow as? DiagnosticExportWorkflowState.AwaitingNavigation
    LaunchedEffect(navigation?.id) {
        val pending = navigation ?: return@LaunchedEffect
        if (model.claimNavigation(pending.id)) {
            backNavigation.request { result -> model.navigationCompleted(pending.id, result) }
        }
    }
    DisposableEffect(model) {
        onDispose(model::navigationHostDisposed)
    }

    DiagnosticExportReviewScreen(
        state = workflow.toUiState(),
        callbacks = DiagnosticExportReviewCallbacks(
            onCancel = model::requestExit,
            onCreateExport = model::createExport,
            onRetry = model::retry,
            onLeaveAnyway = model::leaveAnyway,
            onShare = model::share,
        ),
    )
}

@Composable
private fun DiagnosticExportWorkflowState.toUiState(): DiagnosticExportReviewState {
    val failureMessage = when (this) {
        is DiagnosticExportWorkflowState.CreateFailed -> stringResource(
            R.string.settings_export_create_failed,
            isolate(failure.diagnosticId.value),
        )
        is DiagnosticExportWorkflowState.ShareValidationFailed -> stringResource(
            R.string.settings_export_validation_failed,
            isolate(failure.diagnosticId.value),
        )
        is DiagnosticExportWorkflowState.ShareLaunchFailed -> when (failure) {
            DiagnosticShareLaunchFailure.NO_HANDLER -> stringResource(R.string.settings_export_launch_no_handler)
            DiagnosticShareLaunchFailure.SECURITY_REJECTED -> stringResource(R.string.settings_export_launch_rejected)
        }
        is DiagnosticExportWorkflowState.CleanupFailed -> stringResource(
            R.string.settings_cleanup_failure_detail,
            isolate(failure.diagnosticId.value),
        )
        else -> null
    }
    return DiagnosticExportReviewState(
        review = when (this) {
            is DiagnosticExportWorkflowState.Ready -> export.review
            is DiagnosticExportWorkflowState.ValidatingShare -> export.review
            is DiagnosticExportWorkflowState.ShareValidationFailed -> export.review
            is DiagnosticExportWorkflowState.LaunchRequested -> export.review
            is DiagnosticExportWorkflowState.HandoffAmbiguous -> export.review
            is DiagnosticExportWorkflowState.HandedOff -> export.review
            is DiagnosticExportWorkflowState.ShareLaunchFailed -> export.review
            else -> DiagnosticExportReview
        },
        phase = when (this) {
            DiagnosticExportWorkflowState.Review -> DiagnosticExportPhase.REVIEW
            is DiagnosticExportWorkflowState.Creating -> DiagnosticExportPhase.CREATING
            is DiagnosticExportWorkflowState.Ready -> DiagnosticExportPhase.READY_TO_SHARE
            is DiagnosticExportWorkflowState.ValidatingShare -> DiagnosticExportPhase.VALIDATING_SHARE
            is DiagnosticExportWorkflowState.LaunchRequested -> DiagnosticExportPhase.VALIDATING_SHARE
            is DiagnosticExportWorkflowState.HandoffAmbiguous,
            is DiagnosticExportWorkflowState.HandedOff -> DiagnosticExportPhase.HANDED_OFF
            is DiagnosticExportWorkflowState.CreateFailed -> DiagnosticExportPhase.CREATE_FAILED
            is DiagnosticExportWorkflowState.ShareValidationFailed,
            is DiagnosticExportWorkflowState.ShareLaunchFailed,
            -> DiagnosticExportPhase.SHARE_FAILED
            DiagnosticExportWorkflowState.Exiting,
            is DiagnosticExportWorkflowState.AwaitingNavigation,
            is DiagnosticExportWorkflowState.NavigationInFlight,
            -> DiagnosticExportPhase.EXITING
            is DiagnosticExportWorkflowState.CleanupFailed -> DiagnosticExportPhase.CLEANUP_FAILED
            is DiagnosticExportWorkflowState.NavigationFailed -> DiagnosticExportPhase.NAVIGATION_FAILED
        },
        failureMessage = failureMessage,
        cleanupLeftToExpiry =
            (this as? DiagnosticExportWorkflowState.NavigationFailed)?.cleanupDisposition ==
                ExportCleanupDisposition.LEFT_TO_EXPIRY,
    )
}

private fun isolate(value: String): String = BidiFormatter.getInstance().unicodeWrap(value)
