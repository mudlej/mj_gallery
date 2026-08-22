package com.mudlej.mjgallery.navigation

import androidx.navigation3.runtime.NavKey
import com.mudlej.mjgallery.domain.navigation.AboutRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.DiagnosticExportReviewRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.DiagnosticsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.LicenseDetailsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.OpenSourceLicensesRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsSection
import kotlinx.serialization.Serializable

@Serializable
sealed interface AppNavKey : NavKey

@Serializable
data class RootKey(val destination: RootDestination) : AppNavKey

@Serializable
data class SettingsKey(val section: SettingsSection? = null) : AppNavKey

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
    is SettingsKey -> SettingsRouteDescriptor(section)
    AboutKey -> AboutRouteDescriptor
    LicensesKey -> OpenSourceLicensesRouteDescriptor
    is LicenseDetailsKey -> LicenseDetailsRouteDescriptor(stableId)
    DiagnosticsKey -> DiagnosticsRouteDescriptor
    DiagnosticExportReviewKey -> DiagnosticExportReviewRouteDescriptor
}

internal fun SecondaryRouteDescriptor.toAppNavKey(): AppNavKey = when (this) {
    is SettingsRouteDescriptor -> SettingsKey(section)
    AboutRouteDescriptor -> AboutKey
    OpenSourceLicensesRouteDescriptor -> LicensesKey
    is LicenseDetailsRouteDescriptor -> LicenseDetailsKey(stableId)
    DiagnosticsRouteDescriptor -> DiagnosticsKey
    DiagnosticExportReviewRouteDescriptor -> DiagnosticExportReviewKey
}
