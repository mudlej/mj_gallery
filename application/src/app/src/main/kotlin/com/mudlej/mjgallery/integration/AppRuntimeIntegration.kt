package com.mudlej.mjgallery.integration

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import com.mudlej.mjgallery.BuildConfig
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.MjRootDestination
import com.mudlej.mjgallery.diagnostics.ProcessRouteCategory
import com.mudlej.mjgallery.diagnostics.ProcessSummaryState
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.feature.browse.BrowseCallbacks
import com.mudlej.mjgallery.feature.browse.BrowseContent
import com.mudlej.mjgallery.feature.browse.BrowseLayout
import com.mudlej.mjgallery.feature.browse.BrowseRoot
import com.mudlej.mjgallery.feature.browse.BrowseScreen
import com.mudlej.mjgallery.feature.browse.BrowseState
import com.mudlej.mjgallery.feature.memories.MemoriesCallbacks
import com.mudlej.mjgallery.feature.memories.MemoriesContent
import com.mudlej.mjgallery.feature.memories.MemoriesScreen
import com.mudlej.mjgallery.feature.memories.MemoriesState
import com.mudlej.mjgallery.navigation.AboutKey
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.navigation.FolderKey
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.DiagnosticExportReviewKey
import com.mudlej.mjgallery.navigation.HiddenKey
import com.mudlej.mjgallery.navigation.DiagnosticsKey
import com.mudlej.mjgallery.navigation.LicenseDetailsKey
import com.mudlej.mjgallery.navigation.LicensesKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.AppearanceKey
import com.mudlej.mjgallery.navigation.SettingsKey


internal fun MjRootDestination.toRootDestination(): RootDestination = RootDestination.valueOf(name)

internal fun AppNavKey.processRouteCategory(): ProcessRouteCategory = when (this) {
    is RootKey -> when (destination) {
        RootDestination.TIMELINE -> ProcessRouteCategory.TIMELINE
        RootDestination.ALBUMS -> ProcessRouteCategory.ALBUMS
        RootDestination.FOLDERS -> ProcessRouteCategory.FOLDERS
        RootDestination.MEMORIES -> ProcessRouteCategory.MEMORIES
        RootDestination.TRASH -> ProcessRouteCategory.TRASH
    }
    is AlbumKey -> ProcessRouteCategory.ALBUMS
    is FolderKey -> ProcessRouteCategory.FOLDERS
    SettingsKey, is AppearanceKey -> ProcessRouteCategory.SETTINGS
    AboutKey -> ProcessRouteCategory.ABOUT
    LicensesKey, is LicenseDetailsKey -> ProcessRouteCategory.LICENSES
    DiagnosticsKey, DiagnosticExportReviewKey -> ProcessRouteCategory.DIAGNOSTICS
    HiddenKey -> ProcessRouteCategory.TRASH
}

internal fun AppNavKey.toStageZeroProcessSummary(): ProcessSummaryState = ProcessSummaryState(
    route = processRouteCategory(),
    activeAcceptedOperationCount = 0,
    representedOperations = emptyList(),
)

@Composable
internal fun RootFeatureRoute(
    destination: RootDestination,
    deferredMediaAccessAvailable: Boolean,
    timelineContent: @Composable () -> Unit,
    albumsContent: @Composable () -> Unit = {},
    foldersContent: @Composable () -> Unit = {},
    trashContent: @Composable () -> Unit = {},
    onRequestDeferredMediaAccess: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    layoutRegions: List<MjRootLayoutRegion> = emptyList(),
) {
    if (destination == RootDestination.TIMELINE) {
        timelineContent()
        return
    }
    if (destination == RootDestination.ALBUMS) {
        albumsContent()
        return
    }
    if (destination == RootDestination.FOLDERS) {
        foldersContent()
        return
    }
    if (destination == RootDestination.TRASH) {
        trashContent()
        return
    }
    if (destination == RootDestination.MEMORIES) {
        val content: MemoriesContent<Any> = if (deferredMediaAccessAvailable) {
            MemoriesContent.AuthorityUnavailable
        } else {
            MemoriesContent.PermissionRequired(MjPermissionScope.IMAGES_AND_VIDEOS)
        }
        val callbacks = remember(onRequestDeferredMediaAccess, onOpenSettings) {
            MemoriesCallbacks<Any>(
                onOpenMemory = { _, _ -> },
                onRetry = {},
                onRequestPermission = onRequestDeferredMediaAccess,
                onOpenSettings = onOpenSettings,
            )
        }
        MemoriesScreen(
            state = MemoriesState(content),
            callbacks = callbacks,
            modifier = modifier,
            layoutRegions = layoutRegions,
        )
        return
    }

    val root = BrowseRoot.valueOf(destination.name)
    val content: BrowseContent<Any> = if (deferredMediaAccessAvailable) {
        BrowseContent.AuthorityUnavailable
    } else {
        BrowseContent.PermissionRequired(MjPermissionScope.IMAGES_AND_VIDEOS)
    }
    val callbacks = remember(onRequestDeferredMediaAccess, onOpenSettings) {
        BrowseCallbacks<Any>(
            onSearch = {},
            onToggleLayout = {},
            onSortOrGroup = {},
            onToggleFavoritesFilter = {},
            onOpenSettings = onOpenSettings,
            onOpenMedia = {},
            onOpenCollection = {},
            onToggleMediaSelection = {},
            onFocusChanged = {},
            onRetry = {},
            onRequestPermission = onRequestDeferredMediaAccess,
            onCancelLoading = {},
        )
    }
    BrowseScreen(
        state = BrowseState(root, BrowseLayout.GRID, content),
        callbacks = callbacks,
        modifier = modifier,
        layoutRegions = layoutRegions,
    )
}
