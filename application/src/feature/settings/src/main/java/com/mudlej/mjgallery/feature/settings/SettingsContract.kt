package com.mudlej.mjgallery.feature.settings

import androidx.compose.runtime.Immutable
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportReview
import com.mudlej.mjgallery.domain.navigation.SettingsCategory
import com.mudlej.mjgallery.domain.navigation.SettingsTarget
import com.mudlej.mjgallery.domain.preferences.AppLocale
import com.mudlej.mjgallery.domain.preferences.AppPalette
import com.mudlej.mjgallery.domain.preferences.AppTheme
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile


@Immutable
sealed interface SettingsHubDestination {
    @Immutable
    data class Category(
        val category: SettingsCategory,
        val target: SettingsTarget? = null,
    ) : SettingsHubDestination {
        init {
            require(target == null || target.category == category)
        }
    }

    data object About : SettingsHubDestination
    data object Diagnostics : SettingsHubDestination
}

@Immutable
data class SettingsHubCallbacks(
    val onBack: () -> Unit,
    val onOpenDestination: (SettingsHubDestination) -> Unit,
)

@Immutable
data class SettingsCategoryState(
    val category: SettingsCategory,
    val target: SettingsTarget?,
    val locale: AppLocale,
    val theme: AppTheme,
    val palette: AppPalette,
    val compactTimelineGridColumns: TimelineGridColumnChoice,
    val expandedTimelineGridColumns: TimelineGridColumnChoice,
    val updateInProgress: Boolean = false,
) {
    init {
        require(target == null || target.category == category)
    }
}

@Immutable
data class SettingsCategoryCallbacks(
    val onBack: () -> Unit,
    val onSelectLocale: (AppLocale) -> Unit,
    val onSelectTheme: (AppTheme) -> Unit,
    val onSelectPalette: (AppPalette) -> Unit,
    val onSelectTimelineGridColumns: (TimelineGridProfile, TimelineGridColumnChoice) -> Unit,
)
@Immutable
data class AboutState(
    val appName: String,
    val versionName: String,
    val buildIdentifier: String,
)

@Immutable
data class AboutCallbacks(
    val onBack: () -> Unit,
    val onOpenLicenses: () -> Unit,
    val onOpenDiagnostics: () -> Unit,
)

sealed interface LicensesContent {
    data object Loading : LicensesContent
    @Immutable data class Error(val message: String) : LicensesContent
    @Immutable data class Ready(val entries: List<LicenseEntry>) : LicensesContent
}

@Immutable
data class LicenseEntry(
    val stableId: String,
    val componentName: String,
    val exactVersionOrRevision: String,
    val copyrightNotice: String,
    val licenseName: String,
    val sourceUrl: String,
    val licenseText: String,
)

@Immutable
data class LicensesState(val content: LicensesContent)

@Immutable
data class LicensesCallbacks(
    val onBack: () -> Unit,
    val onRetry: () -> Unit,
    val onOpenLicense: (stableId: String) -> Unit,
)

@Immutable
data class LicenseDetailsCallbacks(
    val onBack: () -> Unit,
    val onOpenSource: (sourceUrl: String) -> Unit,
)

enum class DiagnosticHealth { HEALTHY, DEGRADED, UNAVAILABLE }

@Immutable
data class DiagnosticCount(val label: String, val localizedCount: String)

sealed interface DiagnosticsContent {
    data object Loading : DiagnosticsContent
    @Immutable data class Error(val message: String) : DiagnosticsContent
    @Immutable
    data class Ready(
        val health: DiagnosticHealth,
        val retainedPeriod: String,
        val retainedSize: String,
        val eventCounts: List<DiagnosticCount>,
        val lastExitCategory: String?,
        val clearEnabled: Boolean,
        val exportEnabled: Boolean,
    ) : DiagnosticsContent
}

@Immutable
data class DiagnosticsState(val content: DiagnosticsContent)

@Immutable
data class DiagnosticsCallbacks(
    val onBack: () -> Unit,
    val onRetry: () -> Unit,
    val onClear: () -> Unit,
    val onReviewExport: () -> Unit,
)


enum class DiagnosticExportPhase { REVIEW, CREATING, READY_TO_SHARE, FAILED }

val DiagnosticExportPhase.mayShare: Boolean
    get() = this == DiagnosticExportPhase.READY_TO_SHARE

@Immutable
data class DiagnosticExportReviewState(
    val review: DiagnosticExportReview,
    val phase: DiagnosticExportPhase,
    val failureMessage: String? = null,
)

@Immutable
data class DiagnosticExportReviewCallbacks(
    val onCancel: () -> Unit,
    val onCreateExport: () -> Unit,
    val onCancelCreation: () -> Unit,
    val onShare: () -> Unit,
)
