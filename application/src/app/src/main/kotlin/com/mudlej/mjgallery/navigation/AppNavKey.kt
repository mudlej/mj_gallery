package com.mudlej.mjgallery.navigation

import androidx.navigation3.runtime.NavKey
import com.mudlej.mjgallery.domain.navigation.AboutRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.AlbumRouteDescriptor
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.navigation.FolderRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.HiddenRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsPageRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.DiagnosticExportReviewRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.DiagnosticsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.LicenseDetailsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.OpenSourceLicensesRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SettingTarget
import com.mudlej.mjgallery.domain.navigation.SettingsPage
import com.mudlej.mjgallery.domain.navigation.SearchRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import kotlinx.serialization.Serializable

@Serializable
sealed interface AppNavKey : NavKey

@Serializable
data class RootKey(val destination: RootDestination) : AppNavKey

@Serializable
data class AlbumKey(val album: AlbumId) : AppNavKey

@Serializable
data class FolderKey(val folder: FolderId) : AppNavKey

@Serializable
data object SettingsKey : AppNavKey

@Serializable
data class SettingsPageKey(
    val target: SettingTarget? = null,
    val page: SettingsPage = target?.page ?: SettingsPage.APPEARANCE,
) : AppNavKey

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

@Serializable
data object HiddenKey : AppNavKey

@Serializable
data object SearchKey : AppNavKey

internal fun AppNavKey.toSecondaryRouteDescriptor(): SecondaryRouteDescriptor? = when (this) {
    is RootKey -> null
    is AlbumKey -> AlbumRouteDescriptor(album)
    is FolderKey -> FolderRouteDescriptor(folder)
    SettingsKey -> SettingsRouteDescriptor
    is SettingsPageKey -> SettingsPageRouteDescriptor(target, page)
    AboutKey -> AboutRouteDescriptor
    LicensesKey -> OpenSourceLicensesRouteDescriptor
    is LicenseDetailsKey -> LicenseDetailsRouteDescriptor(stableId)
    DiagnosticsKey -> DiagnosticsRouteDescriptor
    DiagnosticExportReviewKey -> DiagnosticExportReviewRouteDescriptor
    HiddenKey -> HiddenRouteDescriptor
    SearchKey -> SearchRouteDescriptor
}

internal fun SecondaryRouteDescriptor.toAppNavKey(): AppNavKey = when (this) {
    is AlbumRouteDescriptor -> AlbumKey(album)
    is FolderRouteDescriptor -> FolderKey(folder)
    SettingsRouteDescriptor -> SettingsKey
    is SettingsPageRouteDescriptor -> SettingsPageKey(target, page)
    AboutRouteDescriptor -> AboutKey
    OpenSourceLicensesRouteDescriptor -> LicensesKey
    is LicenseDetailsRouteDescriptor -> LicenseDetailsKey(stableId)
    DiagnosticsRouteDescriptor -> DiagnosticsKey
    DiagnosticExportReviewRouteDescriptor -> DiagnosticExportReviewKey
    HiddenRouteDescriptor -> HiddenKey
    SearchRouteDescriptor -> SearchKey
}
