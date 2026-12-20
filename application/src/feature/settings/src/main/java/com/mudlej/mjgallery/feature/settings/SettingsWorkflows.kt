package com.mudlej.mjgallery.feature.settings

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.text.BidiFormatter
import android.text.format.Formatter
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import arrow.core.Either
import com.mudlej.mjgallery.diagnostics.DiagnosticCapability
import com.mudlej.mjgallery.diagnostics.DiagnosticHealth as DomainDiagnosticHealth
import com.mudlej.mjgallery.diagnostics.DiagnosticSeverityCounts
import com.mudlej.mjgallery.diagnostics.DiagnosticStoreFailure
import com.mudlej.mjgallery.diagnostics.DiagnosticSummary
import com.mudlej.mjgallery.diagnostics.ProcessExitCategory
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import javax.inject.Inject
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
internal class SettingsHubViewModel @Inject constructor(
    private val savedStateHandle: SavedStateHandle,
) : ViewModel() {
    val query: StateFlow<String> = savedStateHandle.getStateFlow(QUERY_KEY, "")

    fun updateQuery(query: String) {
        savedStateHandle[QUERY_KEY] = query.take(QUERY_MAX_LENGTH)
    }

    fun clearQuery() {
        savedStateHandle[QUERY_KEY] = ""
    }

    fun requestBack(onBack: () -> Unit) {
        if (query.value.isNotEmpty()) clearQuery() else onBack()
    }

    companion object {
        private const val QUERY_KEY = "settings_query"
        private const val QUERY_MAX_LENGTH = 200
    }
}

@Composable
fun SettingsHubRoute(
    hiltViewModelFactory: ViewModelProvider.Factory,
    onBack: () -> Unit,
    onOpenDestination: (SettingsHubDestination) -> Unit,
) {
    val model: SettingsHubViewModel = viewModel(factory = hiltViewModelFactory)
    val query by model.query.collectAsStateWithLifecycle()
    SettingsHubScreen(
        state = SettingsHubState(query),
        callbacks = SettingsHubCallbacks(
            onBack = { model.requestBack(onBack) },
            onQueryChanged = model::updateQuery,
            onClearQuery = model::clearQuery,
            onOpenDestination = onOpenDestination,
        ),
    )
}

@HiltViewModel
internal class LicensesViewModel @Inject constructor(
    private val inventory: LicenseInventoryReader,
) : ViewModel() {
    private val mutableContent = MutableStateFlow<LicensesContent>(LicensesContent.Loading)
    val content: StateFlow<LicensesContent> = mutableContent.asStateFlow()
    private var loadJob: Job? = null

    init {
        load()
    }

    fun retry() {
        if (mutableContent.value is LicensesContent.Error) load()
    }

    private fun load() {
        if (loadJob?.isActive == true) return
        mutableContent.value = LicensesContent.Loading
        loadJob = viewModelScope.launch {
            mutableContent.value = when (val loaded = inventory.load()) {
                is Either.Right -> LicensesContent.Ready(licenseProjects(loaded.value))
                is Either.Left -> LicensesContent.Error
            }
        }
    }
}

@Composable
fun LicensesRoute(
    hiltViewModelFactory: ViewModelProvider.Factory,
    onBack: () -> Unit,
    onOpenLicense: (String) -> Unit,
) {
    val model: LicensesViewModel = viewModel(factory = hiltViewModelFactory)
    val content by model.content.collectAsStateWithLifecycle()
    OpenSourceLicensesScreen(
        state = LicensesState(content),
        callbacks = LicensesCallbacks(onBack, model::retry, onOpenLicense),
    )
}

@HiltViewModel
internal class LicenseDetailsViewModel @Inject constructor(
    private val inventory: LicenseInventoryReader,
) : ViewModel() {
    private val mutableContent = MutableStateFlow<LicenseDetailsContent>(LicenseDetailsContent.Loading)
    val content: StateFlow<LicenseDetailsContent> = mutableContent.asStateFlow()
    private var stableId: String? = null
    private var loadJob: Job? = null

    fun show(requestedStableId: String, force: Boolean = false) {
        if (!force && stableId == requestedStableId) return
        if (loadJob?.isActive == true) return
        stableId = requestedStableId
        mutableContent.value = LicenseDetailsContent.Loading
        loadJob = viewModelScope.launch {
            mutableContent.value = when (val loaded = inventory.load()) {
                is Either.Left -> LicenseDetailsContent.Error
                is Either.Right -> licenseProjects(loaded.value).firstOrNull { it.contains(requestedStableId) }
                    ?.let { LicenseDetailsContent.Ready(it) }
                    ?: LicenseDetailsContent.Error
            }
        }
    }

    fun retry() {
        stableId?.let { show(it, force = true) }
    }

    fun sourceOpenFailed(failure: LicenseSourceFailure) {
        val ready = mutableContent.value as? LicenseDetailsContent.Ready ?: return
        mutableContent.value = ready.copy(sourceFailure = failure)
    }

    fun sourceOpened() {
        val ready = mutableContent.value as? LicenseDetailsContent.Ready ?: return
        if (ready.sourceFailure != null) mutableContent.value = ready.copy(sourceFailure = null)
    }
}

@Composable
fun LicenseDetailsRoute(
    hiltViewModelFactory: ViewModelProvider.Factory,
    stableId: String,
    onBack: () -> Unit,
) {
    val model: LicenseDetailsViewModel = viewModel(factory = hiltViewModelFactory)
    val content by model.content.collectAsStateWithLifecycle()
    val activity = LocalContext.current.findActivity()
    LaunchedEffect(stableId) { model.show(stableId) }
    OpenSourceLicenseDetailsRouteScreen(
        state = LicenseDetailsState(content),
        callbacks = LicenseDetailsCallbacks(
            onBack = onBack,
            onRetry = model::retry,
            onOpenSource = { source ->
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(source)))
                    model.sourceOpened()
                } catch (_: ActivityNotFoundException) {
                    model.sourceOpenFailed(LicenseSourceFailure.NO_HANDLER)
                } catch (_: SecurityException) {
                    model.sourceOpenFailed(LicenseSourceFailure.SECURITY_REJECTED)
                }
            },
        ),
    )
}

internal data class DiagnosticsWorkflowState(
    val summary: DiagnosticSummary = DiagnosticSummary.EMPTY,
    val loading: Boolean = true,
    val actionInProgress: Boolean = false,
    val failure: DiagnosticStoreFailure? = null,
)

@HiltViewModel
internal class DiagnosticsViewModel @Inject constructor(
    private val diagnostics: DiagnosticCapability,
) : ViewModel() {
    private val mutableState = MutableStateFlow(DiagnosticsWorkflowState())
    val state: StateFlow<DiagnosticsWorkflowState> = mutableState.asStateFlow()
    private var actionJob: Job? = null

    init {
        viewModelScope.launch {
            diagnostics.summary.collect { summary ->
                mutableState.update { it.copy(summary = summary) }
            }
        }
        refresh(initial = true)
    }

    fun retry() = refresh(initial = false)

    fun clear() {
        if (actionJob?.isActive == true || mutableState.value.actionInProgress) return
        mutableState.update { it.copy(actionInProgress = true, failure = null) }
        actionJob = viewModelScope.launch {
            val result = diagnostics.clear()
            mutableState.update {
                it.copy(
                    loading = false,
                    actionInProgress = false,
                    failure = when (result) {
                        is Either.Left -> result.value
                        is Either.Right -> null
                    },
                )
            }
        }
    }

    private fun refresh(initial: Boolean) {
        if (actionJob?.isActive == true || mutableState.value.actionInProgress) return
        mutableState.update {
            it.copy(
                loading = initial && it.loading,
                actionInProgress = !initial,
                failure = null,
            )
        }
        actionJob = viewModelScope.launch {
            diagnostics.refresh()
            mutableState.update { it.copy(loading = false, actionInProgress = false) }
        }
    }
}

@Composable
fun DiagnosticsRoute(
    hiltViewModelFactory: ViewModelProvider.Factory,
    onBack: () -> Unit,
    onReviewExport: () -> Unit,
) {
    val model: DiagnosticsViewModel = viewModel(factory = hiltViewModelFactory)
    val workflow by model.state.collectAsStateWithLifecycle()
    val ready = if (workflow.loading || workflow.summary.health == DomainDiagnosticHealth.UNAVAILABLE) {
        null
    } else {
        workflow.summary.toUi(
            busy = workflow.actionInProgress,
            failureMessage = workflow.failure?.let {
                stringResource(
                    R.string.settings_diagnostic_action_failed,
                    BidiFormatter.getInstance().unicodeWrap(it.diagnosticId.value),
                )
            },
        )
    }
    val content = diagnosticsContent(
        loading = workflow.loading,
        summary = workflow.summary,
        unavailableMessage = stringResource(R.string.settings_diagnostic_store_unavailable),
        ready = ready,
    )
    DiagnosticsScreen(
        state = DiagnosticsState(content),
        callbacks = DiagnosticsCallbacks(
            onBack = onBack,
            onRetry = model::retry,
            onClear = model::clear,
            onReviewExport = onReviewExport,
        ),
    )
}

internal fun diagnosticsContent(
    loading: Boolean,
    summary: DiagnosticSummary,
    unavailableMessage: String,
    ready: DiagnosticsContent.Ready?,
): DiagnosticsContent = when {
    loading -> DiagnosticsContent.Loading
    summary.health == DomainDiagnosticHealth.UNAVAILABLE -> DiagnosticsContent.Error(unavailableMessage)
    else -> checkNotNull(ready)
}

@Composable
private fun DiagnosticSummary.toUi(
    busy: Boolean,
    failureMessage: String?,
): DiagnosticsContent.Ready {
    val context = LocalContext.current
    val oldest = retainedPeriod.oldestEpochMillis
    val newest = retainedPeriod.newestEpochMillis
    val period = if (oldest == null || newest == null) {
        stringResource(R.string.settings_diagnostic_none_retained)
    } else {
        val formatter = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        stringResource(
            R.string.settings_diagnostic_period_value,
            formatter.format(Date(oldest)),
            formatter.format(Date(newest)),
        )
    }
    val counts = buildList {
        addDiagnosticCounts(stringResource(R.string.settings_diagnostic_persisted), persisted)
        addDiagnosticCounts(stringResource(R.string.settings_diagnostic_dropped), dropped)
    }
    return DiagnosticsContent.Ready(
        health = when (health) {
            DomainDiagnosticHealth.HEALTHY -> DiagnosticHealth.HEALTHY
            DomainDiagnosticHealth.DEGRADED -> DiagnosticHealth.DEGRADED
            DomainDiagnosticHealth.UNAVAILABLE -> DiagnosticHealth.UNAVAILABLE
        },
        retainedPeriod = period,
        retainedSize = Formatter.formatShortFileSize(context, retainedBytes),
        eventCounts = counts,
        lastExitCategory = lastProcessExit?.localizedLabel(),
        clearEnabled = !busy,
        exportEnabled = !busy,
        actionInProgress = busy,
        failureMessage = failureMessage,
    )
}

@Composable
private fun MutableList<DiagnosticCount>.addDiagnosticCounts(
    prefix: String,
    counts: DiagnosticSeverityCounts,
) {
    val formatter = NumberFormat.getIntegerInstance()
    add(DiagnosticCount(stringResource(R.string.settings_diagnostic_count_info, prefix), formatter.format(counts.info)))
    add(DiagnosticCount(stringResource(R.string.settings_diagnostic_count_warning, prefix), formatter.format(counts.warning)))
    add(DiagnosticCount(stringResource(R.string.settings_diagnostic_count_error, prefix), formatter.format(counts.error)))
}

@Composable
private fun ProcessExitCategory.localizedLabel(): String = stringResource(
    when (this) {
        ProcessExitCategory.CRASH -> R.string.settings_exit_crash
        ProcessExitCategory.NATIVE_CRASH -> R.string.settings_exit_native_crash
        ProcessExitCategory.ANR -> R.string.settings_exit_anr
        ProcessExitCategory.LOW_MEMORY -> R.string.settings_exit_low_memory
        ProcessExitCategory.RESOURCE_LIMIT -> R.string.settings_exit_resource_limit
        ProcessExitCategory.SIGNAL -> R.string.settings_exit_signaled
        ProcessExitCategory.PERMISSION_CHANGE -> R.string.settings_exit_permission_change
        ProcessExitCategory.APP_UPDATE -> R.string.settings_exit_app_update
        ProcessExitCategory.USER_REQUESTED -> R.string.settings_exit_user_requested
        ProcessExitCategory.DEPENDENCY_DIED -> R.string.settings_exit_dependency_died
        ProcessExitCategory.STARTUP_FAILURE -> R.string.settings_exit_startup_failure
        ProcessExitCategory.OTHER -> R.string.settings_exit_other
    },
)

internal tailrec fun Context.findActivity(): Activity = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> error("A Settings route requires the current Activity context")
}
