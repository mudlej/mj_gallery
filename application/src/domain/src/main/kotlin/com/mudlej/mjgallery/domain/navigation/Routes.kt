package com.mudlej.mjgallery.domain.navigation

import com.mudlej.mjgallery.domain.media.AlbumId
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
enum class AppearanceTarget {
    APP_LANGUAGE,
    THEME,
    COLOR_PALETTE,
    COMPACT_GRID,
    EXPANDED_GRID,
    COMPACT_ALBUMS_GRID,
    EXPANDED_ALBUMS_GRID,
    COMPACT_ALBUM_CONTENT_GRID,
    EXPANDED_ALBUM_CONTENT_GRID,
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
@SerialName("appearance")
data class AppearanceRouteDescriptor(
    val target: AppearanceTarget? = null,
) : SecondaryRouteDescriptor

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

@Serializable
@SerialName("album")
data class AlbumRouteDescriptor(val album: AlbumId) : SecondaryRouteDescriptor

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
                child is AppearanceRouteDescriptor ||
                    child is AboutRouteDescriptor ||
                    child is DiagnosticsRouteDescriptor
            is AppearanceRouteDescriptor -> false
            AboutRouteDescriptor -> child is OpenSourceLicensesRouteDescriptor || child is DiagnosticsRouteDescriptor
            OpenSourceLicensesRouteDescriptor -> child is LicenseDetailsRouteDescriptor
            is LicenseDetailsRouteDescriptor -> false
            DiagnosticsRouteDescriptor -> child is DiagnosticExportReviewRouteDescriptor
            DiagnosticExportReviewRouteDescriptor -> false
            is AlbumRouteDescriptor -> false
        }
    }
}

fun List<SecondaryRouteDescriptor>.isValidForRoot(root: RootDestination): Boolean =
    if (singleOrNull() is AlbumRouteDescriptor) root == RootDestination.ALBUMS
    else isValidSecondaryRouteStack()

private const val MAX_SECONDARY_ROUTE_DEPTH = 4
