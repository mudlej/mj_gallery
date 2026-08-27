package com.mudlej.mjgallery.navigation

import androidx.navigation3.runtime.NavKey
import com.mudlej.mjgallery.domain.navigation.AboutRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.DiagnosticExportReviewRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.DiagnosticsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.LicenseDetailsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.OpenSourceLicensesRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SettingsCategory
import com.mudlej.mjgallery.domain.navigation.SettingsCategoryRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsTarget
import kotlinx.serialization.Serializable

@Serializable
sealed interface AppNavKey : NavKey

@Serializable
data class RootKey(val destination: RootDestination) : AppNavKey

@Serializable
data object SettingsKey : AppNavKey

@Serializable
data class SettingsCategoryKey(
    val category: SettingsCategory,
    val target: SettingsTarget? = null,
) : AppNavKey {
    init {
        require(target == null || target.category == category)
    }
}

@Serializable
data object AboutKey : AppNavKey

@Serializable
data object LicensesKey : AppNavKey

@Serializable
data class LicenseDetailsKey(val stableId: String) : AppNavKey

@Serializable
data object DiagnosticsKey : AppNavKey

@Serializable
data object DiagnosticExportReviewKey : AppNavKey

internal fun AppNavKey.toSecondaryRouteDescriptor(): SecondaryRouteDescriptor? = when (this) {
    is RootKey -> null
    SettingsKey -> SettingsRouteDescriptor
    is SettingsCategoryKey -> SettingsCategoryRouteDescriptor(category, target)
    AboutKey -> AboutRouteDescriptor
    LicensesKey -> OpenSourceLicensesRouteDescriptor
    is LicenseDetailsKey -> LicenseDetailsRouteDescriptor(stableId)
    DiagnosticsKey -> DiagnosticsRouteDescriptor
    DiagnosticExportReviewKey -> DiagnosticExportReviewRouteDescriptor
}

internal fun SecondaryRouteDescriptor.toAppNavKey(): AppNavKey = when (this) {
    SettingsRouteDescriptor -> SettingsKey
    is SettingsCategoryRouteDescriptor -> SettingsCategoryKey(category, target)
    AboutRouteDescriptor -> AboutKey
    OpenSourceLicensesRouteDescriptor -> LicensesKey
    is LicenseDetailsRouteDescriptor -> LicenseDetailsKey(stableId)
    DiagnosticsRouteDescriptor -> DiagnosticsKey
    DiagnosticExportReviewRouteDescriptor -> DiagnosticExportReviewKey
}
