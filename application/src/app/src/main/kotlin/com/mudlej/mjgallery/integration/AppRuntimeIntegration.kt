package com.mudlej.mjgallery.integration

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.mudlej.mjgallery.design.MjLayoutBounds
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
    is SettingsKey -> ProcessRouteCategory.SETTINGS
    AboutKey -> ProcessRouteCategory.ABOUT
    LicensesKey, is LicenseDetailsKey -> ProcessRouteCategory.LICENSES
    DiagnosticsKey, DiagnosticExportReviewKey -> ProcessRouteCategory.DIAGNOSTICS
}

internal fun AppNavKey.toStageZeroProcessSummary(): ProcessSummaryState = ProcessSummaryState(
    route = processRouteCategory(),
    activeAcceptedOperationCount = 0,
    representedOperations = emptyList(),
)

@Immutable
internal data class VisualMediaAccess(
    val available: Boolean,
    val requestAccess: () -> Unit,
)

internal fun hasVisualMediaAccess(
    imagesGranted: Boolean,
    videosGranted: Boolean,
    selectedGranted: Boolean,
): Boolean = imagesGranted || videosGranted || selectedGranted

@Composable
internal fun rememberVisualMediaAccess(activity: Activity): VisualMediaAccess {
    var permissionRevision by remember { mutableIntStateOf(0) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permissionRevision += 1
    }
    val lifecycleOwner = activity as LifecycleOwner
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) permissionRevision += 1
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val available = permissionRevision.let {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            hasVisualMediaAccess(
                imagesGranted = activity.hasPermission(Manifest.permission.READ_MEDIA_IMAGES),
                videosGranted = activity.hasPermission(Manifest.permission.READ_MEDIA_VIDEO),
                selectedGranted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
                    activity.hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED),
            )
        } else {
            activity.hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }
    val requestAccess = remember(launcher) {
        {
            val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                arrayOf(
                    Manifest.permission.READ_MEDIA_IMAGES,
                    Manifest.permission.READ_MEDIA_VIDEO,
                    Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED,
                )
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
            } else {
                arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            launcher.launch(permissions)
        }
    }
    return remember(available, requestAccess) { VisualMediaAccess(available, requestAccess) }
}

private fun Context.hasPermission(permission: String): Boolean =
    ContextCompat.checkSelfPermission(this, permission) == PackageManager.PERMISSION_GRANTED

@Composable
internal fun RootFeatureRoute(
    destination: RootDestination,
    mediaAccessAvailable: Boolean,
    onRequestMediaAccess: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    layoutRegions: List<MjLayoutBounds> = emptyList(),
) {
    if (destination == RootDestination.MEMORIES) {
        val content: MemoriesContent<Any> = if (mediaAccessAvailable) {
            MemoriesContent.AuthorityUnavailable
        } else {
            MemoriesContent.PermissionRequired(MjPermissionScope.IMAGES_AND_VIDEOS)
        }
        val callbacks = remember(onRequestMediaAccess, onOpenSettings) {
            MemoriesCallbacks<Any>(
                onOpenMemory = { _, _ -> },
                onRetry = {},
                onRequestPermission = onRequestMediaAccess,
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
    val content: BrowseContent<Any> = if (mediaAccessAvailable) {
        BrowseContent.AuthorityUnavailable
    } else {
        BrowseContent.PermissionRequired(MjPermissionScope.IMAGES_AND_VIDEOS)
    }
    val callbacks = remember(onRequestMediaAccess, onOpenSettings) {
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
            onRequestPermission = onRequestMediaAccess,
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
