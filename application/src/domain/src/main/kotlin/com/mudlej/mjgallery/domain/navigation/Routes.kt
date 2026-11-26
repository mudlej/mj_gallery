package com.mudlej.mjgallery.domain.navigation

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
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
    NAVIGATION_ANIMATIONS,
    CONFIRM_TRASH,
    COMPACT_GRID,
    EXPANDED_GRID,
    ALBUM_CONTENT_GRID,
    FOLDER_MEDIA_GRID,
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

@Serializable
@SerialName("folder")
data class FolderRouteDescriptor(val folder: FolderId) : SecondaryRouteDescriptor

@Serializable
@SerialName("hidden")
data object HiddenRouteDescriptor : SecondaryRouteDescriptor

@Serializable
@SerialName("search")
data object SearchRouteDescriptor : SecondaryRouteDescriptor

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
            is FolderRouteDescriptor -> false
            HiddenRouteDescriptor -> false
            SearchRouteDescriptor -> false
        }
    }
}

fun List<SecondaryRouteDescriptor>.isValidForRoot(root: RootDestination): Boolean = when {
    firstOrNull() == SearchRouteDescriptor -> root in SEARCH_ROOTS && drop(1).let { rest ->
        rest.isEmpty() || rest.singleOrNull() is AlbumRouteDescriptor || rest.isFolderChain(fromVolumeRoot = false)
    }
    SearchRouteDescriptor in this -> false
    firstOrNull() is FolderRouteDescriptor -> root == RootDestination.FOLDERS && isFolderChain(fromVolumeRoot = true)
    singleOrNull() is AlbumRouteDescriptor -> root == RootDestination.ALBUMS
    singleOrNull() == HiddenRouteDescriptor -> root == RootDestination.TRASH
    else -> isValidSecondaryRouteStack()
}

private fun List<SecondaryRouteDescriptor>.isFolderChain(fromVolumeRoot: Boolean): Boolean =
    isNotEmpty() && all { (it as? FolderRouteDescriptor)?.folder?.relativePath?.isNotEmpty() == true } &&
        (!fromVolumeRoot || (first() as FolderRouteDescriptor).folder.parent == null) &&
        zipWithNext().all { (parent, child) ->
            (child as FolderRouteDescriptor).folder.parent == (parent as FolderRouteDescriptor).folder
        }

private val SEARCH_ROOTS = setOf(RootDestination.TIMELINE, RootDestination.ALBUMS, RootDestination.FOLDERS)
private const val MAX_SECONDARY_ROUTE_DEPTH = 4
