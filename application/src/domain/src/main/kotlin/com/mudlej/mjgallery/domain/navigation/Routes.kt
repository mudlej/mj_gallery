package com.mudlej.mjgallery.domain.navigation

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerialName

@Serializable
enum class RootDestination {
    TIMELINE,
    ALBUMS,
    FOLDERS,
    MEMORIES,
    TRASH,
}
@Serializable
enum class SettingsCategory {
    APPEARANCE,
}

@Serializable
enum class SettingsTarget(val category: SettingsCategory) {
    APP_LANGUAGE(SettingsCategory.APPEARANCE),
    THEME(SettingsCategory.APPEARANCE),
    COLOR_PALETTE(SettingsCategory.APPEARANCE),
    COMPACT_GRID(SettingsCategory.APPEARANCE),
    EXPANDED_GRID(SettingsCategory.APPEARANCE),
}

@Serializable
sealed interface RouteDescriptor

@Serializable
sealed interface SecondaryRouteDescriptor : RouteDescriptor
@Serializable
@SerialName("root")
data class RootRouteDescriptor(val destination: RootDestination) : RouteDescriptor
@Serializable
@SerialName("settings")
data object SettingsRouteDescriptor : SecondaryRouteDescriptor

@Serializable
@SerialName("settings_category")
data class SettingsCategoryRouteDescriptor(
    val category: SettingsCategory,
    val target: SettingsTarget? = null,
) : SecondaryRouteDescriptor {
    init {
        require(target == null || target.category == category)
    }
}

@Serializable
@SerialName("about")
data object AboutRouteDescriptor : SecondaryRouteDescriptor

@Serializable
@SerialName("licenses")
data object OpenSourceLicensesRouteDescriptor : SecondaryRouteDescriptor

@Serializable
@SerialName("license_details")
data class LicenseDetailsRouteDescriptor(val stableId: String) : SecondaryRouteDescriptor

@Serializable
@SerialName("diagnostics")
data object DiagnosticsRouteDescriptor : SecondaryRouteDescriptor

@Serializable
@SerialName("diagnostic_export_review")
data object DiagnosticExportReviewRouteDescriptor : SecondaryRouteDescriptor

fun List<SecondaryRouteDescriptor>.isValidSecondaryRouteStack(): Boolean {
    if (size > MAX_SECONDARY_ROUTE_DEPTH) return false
    if (any { it is LicenseDetailsRouteDescriptor && (it.stableId.isBlank() || it.stableId.length > 256) }) {
        return false
    }
    if (isEmpty()) return true
    if (first() != SettingsRouteDescriptor) return false
    return zipWithNext().all { (parent, child) ->
        when (parent) {
            SettingsRouteDescriptor ->
                child is SettingsCategoryRouteDescriptor ||
                    child is AboutRouteDescriptor ||
                    child is DiagnosticsRouteDescriptor
            is SettingsCategoryRouteDescriptor -> false
            AboutRouteDescriptor -> child is OpenSourceLicensesRouteDescriptor || child is DiagnosticsRouteDescriptor
            OpenSourceLicensesRouteDescriptor -> child is LicenseDetailsRouteDescriptor
            is LicenseDetailsRouteDescriptor -> false
            DiagnosticsRouteDescriptor -> child is DiagnosticExportReviewRouteDescriptor
            DiagnosticExportReviewRouteDescriptor -> false
        }
    }
}

private const val MAX_SECONDARY_ROUTE_DEPTH = 4
