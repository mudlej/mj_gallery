package com.mudlej.mjgallery.integration

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.paging.compose.LazyPagingItems
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.design.MjRootDestination
import com.mudlej.mjgallery.domain.diagnostics.ProcessRouteCategory
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryState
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
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.DiagnosticExportReviewKey
import com.mudlej.mjgallery.navigation.DiagnosticsKey
import com.mudlej.mjgallery.navigation.LicenseDetailsKey
import com.mudlej.mjgallery.navigation.LicensesKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SettingsCategoryKey
import com.mudlej.mjgallery.navigation.SettingsKey

fun interface ShellEscapeHandler {
    fun onEscape(): Boolean
}

interface ShellEscapeHost {
    var shellEscapeHandler: ShellEscapeHandler?
}

internal fun dispatchShellEscape(hasSecondaryRoute: Boolean, pop: () -> Unit): Boolean {
    if (!hasSecondaryRoute) return false
    pop()
    return true
}

internal fun MjRootDestination.toRootDestination(): RootDestination = RootDestination.valueOf(name)

internal fun AppNavKey.processRouteCategory(): ProcessRouteCategory = when (this) {
    is RootKey -> when (destination) {
        RootDestination.TIMELINE -> ProcessRouteCategory.TIMELINE
        RootDestination.ALBUMS -> ProcessRouteCategory.ALBUMS
        RootDestination.FOLDERS -> ProcessRouteCategory.FOLDERS
        RootDestination.MEMORIES -> ProcessRouteCategory.MEMORIES
        RootDestination.TRASH -> ProcessRouteCategory.TRASH
    }
    SettingsKey, is SettingsCategoryKey -> ProcessRouteCategory.SETTINGS
    AboutKey -> ProcessRouteCategory.ABOUT
    LicensesKey, is LicenseDetailsKey -> ProcessRouteCategory.LICENSES
    DiagnosticsKey, DiagnosticExportReviewKey -> ProcessRouteCategory.DIAGNOSTICS
}

internal fun AppNavKey.toStageZeroProcessSummary(): ProcessSummaryState = ProcessSummaryState(
    route = processRouteCategory(),
    activeAcceptedOperationCount = 0,
    representedOperations = emptyList(),
)

internal data class MediaAccessLauncher(
    val request: (Set<com.mudlej.mjgallery.library.MediaAccessKind>) -> Unit,
)

@Composable
internal fun rememberMediaAccessLauncher(
    activity: Activity,
    onPermissionResult: () -> Unit,
    onResume: () -> Unit,
): MediaAccessLauncher {
    val currentPermissionResult = rememberUpdatedState(onPermissionResult)
    val currentResume = rememberUpdatedState(onResume)
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        currentPermissionResult.value()
    }
    val lifecycleOwner = activity as LifecycleOwner
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) currentResume.value()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    return remember(launcher) {
        MediaAccessLauncher { kinds ->
            val permissions = com.mudlej.mjgallery.library.permissionsForMediaAccessRequest(
                android.os.Build.VERSION.SDK_INT,
                kinds,
            )
            if (permissions.isNotEmpty()) launcher.launch(permissions)
        }
    }
}

@Composable
internal fun RootFeatureRoute(
    destination: RootDestination,
    deferredMediaAccessAvailable: Boolean,
    timelineState: com.mudlej.mjgallery.feature.browse.TimelineScreenState,
    timelineItems: LazyPagingItems<com.mudlej.mjgallery.domain.media.MediaTile>,
    timelineGridConfiguration: com.mudlej.mjgallery.feature.browse.TimelineGridConfiguration,
    timelineCallbacks: com.mudlej.mjgallery.feature.browse.TimelineCallbacks,
    timelinePreview: com.mudlej.mjgallery.feature.browse.TimelinePreview,
    onRequestDeferredMediaAccess: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    layoutRegions: List<MjRootLayoutRegion> = emptyList(),
) {
    if (destination == RootDestination.TIMELINE) {
        com.mudlej.mjgallery.feature.browse.TimelineScreen(
            state = timelineState,
            items = timelineItems,
            gridConfiguration = timelineGridConfiguration,
            callbacks = timelineCallbacks,
            preview = timelinePreview,
            modifier = modifier,
            layoutRegions = layoutRegions,
        )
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
