package com.mudlej.mjgallery.feature.settings

import androidx.compose.runtime.Immutable
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportReview
import com.mudlej.mjgallery.domain.navigation.SettingsSection
import com.mudlej.mjgallery.domain.preferences.PinnedPaletteSeed

enum class SettingsLocale { SYSTEM, ENGLISH, ARABIC }
enum class SettingsTheme { SYSTEM, LIGHT, DARK }
enum class SettingsPalette { DYNAMIC, PINNED }
enum class SettingsPinnedPalette(val seed: PinnedPaletteSeed) {
    VIOLET(PinnedPaletteSeed.VIOLET),
    OCEAN(PinnedPaletteSeed.OCEAN),
    FOREST(PinnedPaletteSeed.FOREST),
    ROSE(PinnedPaletteSeed.ROSE),
    ;

    companion object {
        fun fromSeed(seed: PinnedPaletteSeed): SettingsPinnedPalette? = entries.firstOrNull { it.seed == seed }
    }
}
enum class SettingsEffect { LIVE, FROSTED }

@Immutable
data class SettingsState(
    val locale: SettingsLocale,
    val theme: SettingsTheme,
    val palette: SettingsPalette,
    val pinnedPalette: SettingsPinnedPalette?,
    val effect: SettingsEffect,
    val updateInProgress: Boolean = false,
    val section: SettingsSection? = null,
)

@Immutable
data class SettingsCallbacks(
    val onBack: () -> Unit,
    val onSelectLocale: (SettingsLocale) -> Unit,
    val onSelectTheme: (SettingsTheme) -> Unit,
    val onSelectPalette: (SettingsPalette) -> Unit,
    val onSelectPinnedPalette: (SettingsPinnedPalette) -> Unit,
    val onSelectEffect: (SettingsEffect) -> Unit,
    val onOpenAbout: () -> Unit,
    val onOpenDiagnostics: () -> Unit,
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
