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
enum class SettingsPage {
    GENERAL,
    APPEARANCE,
    BROWSING,
    VIEWER,
    SHARING,
}

@Serializable
enum class SettingTarget(val page: SettingsPage) {
    APP_LANGUAGE(SettingsPage.GENERAL),
    THEME(SettingsPage.APPEARANCE),
    COLOR_PALETTE(SettingsPage.APPEARANCE),
    NAVIGATION_ANIMATIONS(SettingsPage.APPEARANCE),
    CONFIRM_TRASH(SettingsPage.GENERAL),
    COMPACT_GRID(SettingsPage.BROWSING),
    EXPANDED_GRID(SettingsPage.BROWSING),
    ALBUM_CONTENT_GRID(SettingsPage.BROWSING),
    FOLDER_MEDIA_GRID(SettingsPage.BROWSING),
    ASK_HOW_TO_SHARE(SettingsPage.SHARING),
    CLEAN_SHARED_VIDEOS(SettingsPage.SHARING),
    START_PAGE(SettingsPage.BROWSING),
    ROOT_SWIPE(SettingsPage.BROWSING),
    MEDIA_BADGES(SettingsPage.BROWSING),
    LAST_VIEWED_LABEL(SettingsPage.BROWSING),
    ALBUM_JUMP_BACK(SettingsPage.BROWSING),
    ALBUMS_LAYOUT(SettingsPage.BROWSING),
    ALBUMS_GRID(SettingsPage.BROWSING),
    PINNED_MARKER(SettingsPage.BROWSING),
    VIDEO_START(SettingsPage.VIEWER),
    VIDEO_RESUME(SettingsPage.VIEWER),
    SEEK_STEP(SettingsPage.VIEWER),
    VIDEO_KEEP_SCREEN_ON(SettingsPage.VIEWER),
    ANIMATED_AUTOPLAY(SettingsPage.VIEWER),
    DOUBLE_TAP_ZOOM(SettingsPage.VIEWER),
    VIEWER_SYSTEM_BARS(SettingsPage.VIEWER),
    MEMORY_PHOTO_TIME(SettingsPage.VIEWER),
    MEMORY_VIDEOS_MUTED(SettingsPage.VIEWER),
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
data class SettingsPageRouteDescriptor(
    val target: SettingTarget? = null,
    val page: SettingsPage = target?.page ?: SettingsPage.APPEARANCE,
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
data class FolderRouteDescriptor(val folder: FolderId, val fromShortcut: Boolean = false) : SecondaryRouteDescriptor

@Serializable
@SerialName("hidden")
data object HiddenRouteDescriptor : SecondaryRouteDescriptor

@Serializable
@SerialName("search")
data object SearchRouteDescriptor : SecondaryRouteDescriptor

@Serializable
@SerialName("favorites")
data object FavoritesRouteDescriptor : SecondaryRouteDescriptor

fun List<SecondaryRouteDescriptor>.isValidSecondaryRouteStack(): Boolean {
    if (size > MAX_SECONDARY_ROUTE_DEPTH) return false
    if (any { it is LicenseDetailsRouteDescriptor && (it.stableId.isBlank() || it.stableId.length > 256) }) {
        return false
    }
    if (any { it is SettingsPageRouteDescriptor && it.target != null && it.target.page != it.page }) return false
    if (isEmpty()) return true
    if (first() != SettingsRouteDescriptor) return false
    return zipWithNext().all { (parent, child) ->
        when (parent) {
            SettingsRouteDescriptor ->
                child is SettingsPageRouteDescriptor ||
                    child is AboutRouteDescriptor ||
                    child is DiagnosticsRouteDescriptor
            is SettingsPageRouteDescriptor -> false
            AboutRouteDescriptor -> child is OpenSourceLicensesRouteDescriptor || child is DiagnosticsRouteDescriptor
            OpenSourceLicensesRouteDescriptor -> child is LicenseDetailsRouteDescriptor
            is LicenseDetailsRouteDescriptor -> false
            DiagnosticsRouteDescriptor -> child is DiagnosticExportReviewRouteDescriptor
            DiagnosticExportReviewRouteDescriptor -> false
            is AlbumRouteDescriptor -> false
            is FolderRouteDescriptor -> false
            HiddenRouteDescriptor -> false
            SearchRouteDescriptor -> false
            FavoritesRouteDescriptor -> false
        }
    }
}

fun List<SecondaryRouteDescriptor>.isValidForRoot(root: RootDestination): Boolean = when {
    firstOrNull() == SearchRouteDescriptor -> root in SEARCH_ROOTS && drop(1).let { rest ->
        rest.isEmpty() || rest.singleOrNull() is AlbumRouteDescriptor || rest.singleOrNull() == FavoritesRouteDescriptor ||
            rest.isFolderChain(fromVolumeRoot = false)
    }
    SearchRouteDescriptor in this -> false
    FavoritesRouteDescriptor in this -> root == RootDestination.MEMORIES && size == 1
    firstOrNull() is FolderRouteDescriptor -> root == RootDestination.FOLDERS && isFolderChain(fromVolumeRoot = true)
    singleOrNull() is AlbumRouteDescriptor -> root in setOf(RootDestination.ALBUMS, RootDestination.MEMORIES)
    singleOrNull() == HiddenRouteDescriptor -> root == RootDestination.TRASH
    else -> isValidSecondaryRouteStack()
}

private fun List<SecondaryRouteDescriptor>.isFolderChain(fromVolumeRoot: Boolean): Boolean =
    isNotEmpty() && all { (it as? FolderRouteDescriptor)?.folder?.relativePath?.isNotEmpty() == true } &&
        (!fromVolumeRoot || (first() as FolderRouteDescriptor).let { it.fromShortcut || it.folder.parent == null }) &&
        drop(if (fromVolumeRoot) 1 else 0).none { (it as FolderRouteDescriptor).fromShortcut } &&
        zipWithNext().all { (parent, child) ->
            (child as FolderRouteDescriptor).folder.parent == (parent as FolderRouteDescriptor).folder
        }

private val SEARCH_ROOTS = setOf(RootDestination.TIMELINE, RootDestination.ALBUMS, RootDestination.FOLDERS)
private const val MAX_SECONDARY_ROUTE_DEPTH = 4
