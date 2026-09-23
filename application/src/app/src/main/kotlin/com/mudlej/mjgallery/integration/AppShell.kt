package com.mudlej.mjgallery.integration

import android.text.BidiFormatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.snap
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.runtime.NavKey
import androidx.navigation3.runtime.entryProvider
import androidx.navigation3.runtime.rememberNavBackStack
import androidx.navigation3.ui.NavDisplay
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import arrow.core.Either
import com.mudlej.mjgallery.BuildConfig
import com.mudlej.mjgallery.R
import com.mudlej.mjgallery.design.AdaptiveRootNavigation
import com.mudlej.mjgallery.design.MjErrorState
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjHingeOrientation
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjRootDestination
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.design.MjSafeInsets
import com.mudlej.mjgallery.design.MjSeparatingHinge
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.resolveMjNavigationLayout
import com.mudlej.mjgallery.diagnostics.PROCESS_SUMMARY_MINIMUM_ATTEMPT_INTERVAL_MILLIS
import com.mudlej.mjgallery.diagnostics.ProcessSummaryController
import com.mudlej.mjgallery.diagnostics.ProcessSummaryUpdate
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.feature.browse.TimelineRoute
import com.mudlej.mjgallery.feature.browse.AlbumsRoute
import com.mudlej.mjgallery.feature.browse.AlbumDetailRoute
import com.mudlej.mjgallery.feature.browse.FoldersRoute
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.navigation.FolderKey
import com.mudlej.mjgallery.library.LibraryCoordinator
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.MediaAccessKind
import com.mudlej.mjgallery.library.RefreshTrigger
import com.mudlej.mjgallery.library.permissionsForMediaAccessRequest
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.preferences.AppPalette
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.AppTheme
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.PreferenceUpdateFailure
import com.mudlej.mjgallery.feature.settings.AboutCallbacks
import com.mudlej.mjgallery.feature.settings.AboutScreen
import com.mudlej.mjgallery.feature.settings.AboutState
import com.mudlej.mjgallery.feature.settings.AppearanceRoute
import com.mudlej.mjgallery.feature.settings.DiagnosticExportRoute
import com.mudlej.mjgallery.feature.settings.DiagnosticsRoute
import com.mudlej.mjgallery.feature.settings.LicenseDetailsRoute
import com.mudlej.mjgallery.feature.settings.LicensesRoute
import com.mudlej.mjgallery.feature.settings.SettingsBackNavigation
import com.mudlej.mjgallery.feature.settings.SettingsHubDestination
import com.mudlej.mjgallery.feature.settings.SettingsHubRoute
import com.mudlej.mjgallery.feature.settings.SettingsNavigationResult
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.AboutKey
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.navigation.DiagnosticExportReviewKey
import com.mudlej.mjgallery.navigation.DiagnosticsKey
import com.mudlej.mjgallery.navigation.LicenseDetailsKey
import com.mudlej.mjgallery.navigation.LicensesKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.AppearanceKey
import com.mudlej.mjgallery.navigation.SettingsKey
import com.mudlej.mjgallery.navigation.toAppNavKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

@Composable
internal fun AppShell(
    activity: AppCompatActivity,
    hiltViewModelFactory: ViewModelProvider.Factory,
    initialPreferences: AppPreferences,
    preferenceStore: PreferenceStore,
    processSummaryController: ProcessSummaryController,
    libraryCoordinator: LibraryCoordinator,
    previewRenderer: PreviewRenderer,
    previewPrefetchLifecycle: PreviewPrefetchLifecycle,
) {
    val loaded by preferenceStore.state.collectAsStateWithLifecycle(PreferenceLoadState.Ready(initialPreferences))
    var preferences by remember { mutableStateOf(initialPreferences) }
    LaunchedEffect(loaded) {
        when (val state = loaded) {
            PreferenceLoadState.Loading -> Unit
            is PreferenceLoadState.Ready -> preferences = state.preferences
            is PreferenceLoadState.Failed -> Unit
        }
    }
    val readFailure = loaded as? PreferenceLoadState.Failed
    if (readFailure != null) {
        MjGalleryTheme(
            themeMode = preferences.theme.toMjThemeMode(),
            palette = preferences.palette.toMjPalette(),
        ) {
            MjErrorState(
                message = activity.getString(
                    R.string.mj_preference_load_failed,
                    BidiFormatter.getInstance().unicodeWrap(readFailure.failure.diagnosticId.value),
                ),
                onRetry = activity::recreate,
            )
        }
        return
    }

    val initialNavigationKeys = remember(
        initialPreferences.selectedRoot,
        initialPreferences.secondaryRoutes,
    ) {
        arrayOf<NavKey>(
            RootKey(initialPreferences.selectedRoot),
            *initialPreferences.secondaryRoutes.map { it.toAppNavKey() }.toTypedArray(),
        )
    }
    val backStack = rememberNavBackStack(*initialNavigationKeys)
    var navigationReconciled by remember(backStack, initialNavigationKeys) {
        mutableStateOf(backStack == initialNavigationKeys.asList())
    }
    var navigationReconcileFailure by remember(backStack, initialNavigationKeys) {
        mutableStateOf<PreferenceUpdateFailure?>(null)
    }
    LaunchedEffect(backStack, initialPreferences) {
        val restored = reconcileRestoredNavigation(backStack, initialPreferences)
        if (restored != null) {
            when (
                val result = preferenceStore.updateNavigation(
                    restored.selectedRoot,
                    restored.secondaryRoutes,
                )
            ) {
                is Either.Left -> navigationReconcileFailure = result.value
                is Either.Right -> Unit
            }
        }
        navigationReconciled = true
    }
    if (!navigationReconciled) return
    val reconcileFailure = navigationReconcileFailure
    if (reconcileFailure != null) {
        MjGalleryTheme(
            themeMode = preferences.theme.toMjThemeMode(),
            palette = preferences.palette.toMjPalette(),
        ) {
            MjErrorState(
                message = activity.getString(R.string.mj_preference_update_failed),
                onRetry = activity::recreate,
            )
        }
        return
    }
    val scope = rememberCoroutineScope()
    val viewer = rememberViewerNavigation(activity, hiltViewModelFactory)
    val snackbar = remember { SnackbarHostState() }
    val navigationChanges = remember(preferenceStore) {
        LatestNavigationCoordinator { request ->
            preferenceStore.updateNavigation(
                request.selectedRoot,
                request.secondaryRoutes,
            ) is Either.Right
        }
    }
    fun applyNavigation(request: NavigationRequest) {
        viewer.cancelPending()
        val desired = request.stack
        var sharedCount = backStack.indices
            .takeWhile { it < desired.size && backStack[it] == desired[it] }
            .count()
        if (sharedCount == 0) {
            backStack[0] = desired[0]
            sharedCount = 1
        }
        while (backStack.size > sharedCount) backStack.removeLastOrNull()
        desired.drop(sharedCount).forEach(backStack::add)
    }
    fun requestNavigation(
        stack: List<AppNavKey>,
        onCompleted: ((Boolean) -> Unit)? = null,
    ) {
        viewer.cancelPending()
        navigationChanges.request(NavigationRequest(stack.toList()), onCompleted)
            ?.let { first ->
                scope.launch {
                    val result = navigationChanges.persist(first)
                    result.acceptedRequest?.let(::applyNavigation)
                    if (result.latestWriteFailed) {
                        snackbar.showSnackbar(
                            activity.getString(R.string.mj_preference_update_failed),
                        )
                    }
                }
            }
    }
    val navigate: (AppNavKey) -> Unit = { route ->
        requestNavigation(backStack.map { it as AppNavKey } + route)
    }
    fun resolveFolder(folder: FolderId?, completed: (Boolean) -> Unit) {
        val index = if (folder == null) 0 else backStack.indexOf(FolderKey(folder))
        if (index < 0) completed(false)
        else requestNavigation(backStack.take(index + 1).map { it as AppNavKey }, completed)
    }
    fun pop(onCompleted: ((Boolean) -> Unit)? = null) {
        if (backStack.size > 1) {
            requestNavigation(backStack.dropLast(1).map { it as AppNavKey }, onCompleted)
        } else {
            onCompleted?.invoke(false)
        }
    }
    val current = backStack.lastOrNull() as? AppNavKey
    LaunchedEffect(current, viewer.returned.value) { viewer.routeChanged(current) }
    LaunchedEffect(current, processSummaryController) {
        val route = current ?: return@LaunchedEffect
        when (val publication = processSummaryController.updateProcessSummary(route.toStageZeroProcessSummary())) {
            is Either.Left -> {
                delay(PROCESS_SUMMARY_MINIMUM_ATTEMPT_INTERVAL_MILLIS)
                processSummaryController.refreshPendingProcessSummary()
            }
            is Either.Right -> {
                val throttled = publication.value as? ProcessSummaryUpdate.Throttled
                if (throttled != null) {
                    delay(throttled.remainingMillis)
                    processSummaryController.refreshPendingProcessSummary()
                }
            }
        }
    }

    val separatingFeature by produceState<FoldingFeature?>(initialValue = null, activity) {
        WindowInfoTracker.getOrCreate(activity).windowLayoutInfo(activity).collect { layout ->
            value = layout.displayFeatures
                .filterIsInstance<FoldingFeature>()
                .firstOrNull(FoldingFeature::isSeparating)
        }
    }
    BackHandler(enabled = backStack.size > 1) { pop() }
    val libraryState by libraryCoordinator.state.collectAsStateWithLifecycle()
    val deferredMediaAccessAvailable = when (val state = libraryState) {
        is LibraryState.Denied -> false
        is LibraryState.Ready -> !state.scope.bothDenied
        LibraryState.Bootstrapping, is LibraryState.Unavailable -> true
    }
    val deferredAccessLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        libraryCoordinator.requestRefresh(RefreshTrigger.PERMISSION_RESULT)
    }
    val requestDeferredMediaAccess = {
        val permissions = permissionsForMediaAccessRequest(
            android.os.Build.VERSION.SDK_INT,
            setOf(MediaAccessKind.IMAGE, MediaAccessKind.VIDEO),
        )
        if (permissions.isNotEmpty()) deferredAccessLauncher.launch(permissions)
    }
    MjGalleryTheme(
        themeMode = preferences.theme.toMjThemeMode(),
        palette = preferences.palette.toMjPalette(),
    ) {
        val statusBarIsLight =
            MaterialTheme.colorScheme.surfaceContainer.luminance() >
                MaterialTheme.colorScheme.onSurface.luminance()
        val navigationBarIsLight =
            MaterialTheme.colorScheme.background.luminance() >
                MaterialTheme.colorScheme.onBackground.luminance()
        SideEffect {
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .isAppearanceLightStatusBars = statusBarIsLight
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .isAppearanceLightNavigationBars = navigationBarIsLight
        }
        Surface(
            modifier = Modifier.fillMaxSize().then(viewer.returnPlacement),
            color = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.onBackground,
        ) {
            BoxWithConstraints(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = AbsoluteAlignment.TopLeft,
            ) {
                val density = LocalDensity.current
                val layoutDirection = LocalLayoutDirection.current
                val safeDrawing = WindowInsets.safeDrawing
                val safeLeft = safeDrawing.getLeft(density, layoutDirection) / density.density
                val safeRight = safeDrawing.getRight(density, layoutDirection) / density.density
                val safeInsets = MjSafeInsets(
                    startDp = if (layoutDirection == LayoutDirection.Ltr) safeLeft else safeRight,
                    topDp = safeDrawing.getTop(density) / density.density,
                    endDp = if (layoutDirection == LayoutDirection.Ltr) safeRight else safeLeft,
                    bottomDp = safeDrawing.getBottom(density) / density.density,
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(safeInsets.topDp.dp)
                        .background(MaterialTheme.colorScheme.surfaceContainer),
                )
            val separatingHinge = separatingFeature?.let { feature ->
                MjSeparatingHinge(
                    orientation = when (feature.orientation) {
                        FoldingFeature.Orientation.VERTICAL -> MjHingeOrientation.VERTICAL
                        FoldingFeature.Orientation.HORIZONTAL -> MjHingeOrientation.HORIZONTAL
                        else -> return@let null
                    },
                    startDp = if (feature.orientation == FoldingFeature.Orientation.VERTICAL) {
                        feature.bounds.left / density.density
                    } else {
                        feature.bounds.top / density.density
                    },
                    endDp = if (feature.orientation == FoldingFeature.Orientation.VERTICAL) {
                        feature.bounds.right / density.density
                    } else {
                        feature.bounds.bottom / density.density
                    },
                )
            }
            val decision = resolveMjNavigationLayout(
                widthDp = maxWidth.value,
                heightDp = maxHeight.value,
                fontScale = LocalConfiguration.current.fontScale,
                layoutDirection = layoutDirection,
                safeInsets = safeInsets,
                hinge = separatingHinge,
            )
            val routeBounds = if (current is RootKey) decision.safeBounds else decision.paneBounds
            val rootLayoutRegions = remember(decision) {
                decision.contentRegions.map { it.relativeTo(decision.safeBounds) }
            }
            val appEntryProvider = entryProvider<AppNavKey> {
                    entry<RootKey> { root ->
                        RootFeatureRoute(
                            destination = root.destination,
                            deferredMediaAccessAvailable = deferredMediaAccessAvailable,
                            timelineContent = {
                                TimelineRoute(
                                    hiltViewModelFactory = hiltViewModelFactory,
                                    legacyViewModelStoreOwner = activity,
                                    initialPreferences = initialPreferences,
                                    preferenceStore = preferenceStore,
                                    previewRenderer = previewRenderer,
                                    previewPrefetchLifecycle = previewPrefetchLifecycle,
                                    onOpenSettings = { navigate(SettingsKey) },
                                    layoutRegions = rootLayoutRegions,
                                    renderIdentityMarkers = BuildConfig.BUILD_TYPE == "benchmark",
                                    onOpenMedia = viewer.open,
                                    viewerReturn = viewer.returned.value,
                                    onViewerReturnPlaced = viewer.returnPlaced,
                                )
                            },
                            albumsContent = {
                                AlbumsRoute(
                                    hiltViewModelFactory = hiltViewModelFactory,
                                    initialPreferences = initialPreferences,
                                    preferenceStore = preferenceStore,
                                    previewRenderer = previewRenderer, previewPrefetchLifecycle = previewPrefetchLifecycle,
                                    onOpenAlbum = { navigate(AlbumKey(it)) },
                                    onOpenSettings = { navigate(SettingsKey) },
                                    layoutRegions = rootLayoutRegions,
                                )
                            },
                            foldersContent = {
                                FoldersRoute(
                                    folder = null, hiltViewModelFactory = hiltViewModelFactory,
                                    initialPreferences = initialPreferences, preferenceStore = preferenceStore,
                                    previewRenderer = previewRenderer, previewPrefetchLifecycle = previewPrefetchLifecycle,
                                    onOpenFolder = { navigate(FolderKey(it)) },
                                    onBack = { pop() },
                                    onOpenSettings = { navigate(SettingsKey) },
                                    onResolveFolder = ::resolveFolder,
                                    layoutRegions = rootLayoutRegions,
                                    onOpenMedia = viewer.open,
                                    viewerReturn = viewer.returned.value,
                                    onViewerReturnPlaced = viewer.returnPlaced,
                                )
                            },
                            onRequestDeferredMediaAccess = requestDeferredMediaAccess,
                            onOpenSettings = { navigate(SettingsKey) },
                            layoutRegions = rootLayoutRegions,
                        )
                    }
                    entry<AlbumKey> { key ->
                        AlbumDetailRoute(
                            album = key.album,
                            hiltViewModelFactory = hiltViewModelFactory,
                            initialPreferences = initialPreferences,
                            preferenceStore = preferenceStore,
                            previewRenderer = previewRenderer, previewPrefetchLifecycle = previewPrefetchLifecycle,
                            onBack = { pop() },
                            onOpenMedia = viewer.open,
                            viewerReturn = viewer.returned.value,
                            onViewerReturnPlaced = viewer.returnPlaced,
                        )
                    }
                    entry<FolderKey> { key ->
                        FoldersRoute(
                            folder = key.folder,
                            hiltViewModelFactory = hiltViewModelFactory,
                            initialPreferences = initialPreferences, preferenceStore = preferenceStore,
                            previewRenderer = previewRenderer, previewPrefetchLifecycle = previewPrefetchLifecycle,
                            onOpenFolder = { navigate(FolderKey(it)) },
                            onBack = { pop() },
                            onOpenSettings = { navigate(SettingsKey) },
                            onResolveFolder = ::resolveFolder,
                            onOpenMedia = viewer.open,
                            viewerReturn = viewer.returned.value,
                            onViewerReturnPlaced = viewer.returnPlaced,
                            layoutRegions = decision.contentRegions.map {
                                it.copy(bottomOverlayClearanceDp = 0f).relativeTo(routeBounds)
                            },
                        )
                    }
                    entry<SettingsKey> {
                        SettingsHubRoute(
                            hiltViewModelFactory = hiltViewModelFactory,
                            onBack = { pop() },
                            onOpenDestination = { destination ->
                                when (destination) {
                                    is SettingsHubDestination.Appearance -> navigate(
                                        AppearanceKey(destination.target),
                                    )
                                    SettingsHubDestination.About -> navigate(AboutKey)
                                    SettingsHubDestination.Diagnostics -> navigate(DiagnosticsKey)
                                }
                            },
                        )
                    }
                    entry<AppearanceKey> { appearance ->
                        AppearanceRoute(
                            hiltViewModelFactory = hiltViewModelFactory,
                            target = appearance.target,
                            onBack = { pop() },
                        )
                    }
                    entry<AboutKey> {
                        AboutScreen(
                            AboutState(
                                stringResource(R.string.mj_app_name),
                                BuildConfig.VERSION_NAME,
                                "${BuildConfig.BUILD_TYPE}:${BuildConfig.APPLICATION_ID}",
                            ),
                            AboutCallbacks({ pop() }, { navigate(LicensesKey) }, { navigate(DiagnosticsKey) }),
                        )
                    }
                    entry<LicensesKey> {
                        LicensesRoute(
                            hiltViewModelFactory,
                            onBack = { pop() },
                            onOpenLicense = { navigate(LicenseDetailsKey(it)) },
                        )
                    }
                    entry<LicenseDetailsKey> {
                        LicenseDetailsRoute(
                            hiltViewModelFactory,
                            stableId = it.stableId,
                            onBack = { pop() },
                        )
                    }
                    entry<DiagnosticsKey> {
                        DiagnosticsRoute(
                            hiltViewModelFactory,
                            onBack = { pop() },
                            onReviewExport = { navigate(DiagnosticExportReviewKey) },
                        )
                    }
                    entry<DiagnosticExportReviewKey> {
                        DiagnosticExportRoute(
                            hiltViewModelFactory = hiltViewModelFactory,
                            backNavigation = SettingsBackNavigation { completed ->
                                pop { succeeded ->
                                    completed(
                                        if (succeeded) SettingsNavigationResult.SUCCEEDED
                                        else SettingsNavigationResult.FAILED,
                                    )
                                }
                            },
                        )
                    }
                }
            val decoratedEntries = rememberRetainedAppNavEntries(
                backStack = backStack.map { it as AppNavKey },
                entryProvider = appEntryProvider,
                retainBrowseRoots = true,
            )
            NavDisplay(
                entries = decoratedEntries,
                sceneStrategies = listOf(rememberBrowseRetentionStrategy(current, decoratedEntries.last().contentKey)),
                onBack = { pop() },
                transitionSpec = { atomicShellRouteTransition() },
                popTransitionSpec = { atomicShellRouteTransition() },
                predictivePopTransitionSpec = { _ -> atomicShellRouteTransition() },
                modifier = Modifier.layoutBounds(routeBounds),
            )
            if (current is RootKey) {
                AdaptiveRootNavigation(
                    selected = MjRootDestination.valueOf(current.destination.name),
                    onSelect = { selected ->
                        val root = selected.toRootDestination()
                        if (root != current.destination) {
                            requestNavigation(listOf(RootKey(root)))
                        }
                    },
                    decision = decision,
                    modifier = Modifier.width(maxWidth).height(maxHeight),
                )
            }
            val snackbarBounds = if (current is RootKey) decision.contentBounds else routeBounds
            Box(modifier = Modifier.layoutBounds(snackbarBounds)) {
                SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter))
            }
        }
        }
        viewer.opening()
    }
}
internal fun AppNavKey?.showsRootNavigation(): Boolean = this is RootKey

internal fun atomicShellRouteTransition() =
    androidx.compose.animation.fadeIn(animationSpec = snap()) togetherWith fadeOut(animationSpec = snap())

private fun Modifier.layoutBounds(bounds: MjLayoutBounds): Modifier = this
    .absoluteOffset(bounds.leftDp.dp, bounds.topDp.dp)
    .width(bounds.widthDp.dp)
    .height(bounds.heightDp.dp)

private fun MjLayoutBounds.relativeTo(parent: MjLayoutBounds): MjLayoutBounds = MjLayoutBounds(
    leftDp = leftDp - parent.leftDp,
    topDp = topDp - parent.topDp,
    rightDp = rightDp - parent.leftDp,
    bottomDp = bottomDp - parent.topDp,
)

private fun MjRootLayoutRegion.relativeTo(parent: MjLayoutBounds): MjRootLayoutRegion =
    copy(bounds = bounds.relativeTo(parent))

internal fun AppTheme.toMjThemeMode(): MjThemeMode = when (this) {
    AppTheme.SYSTEM -> MjThemeMode.SYSTEM
    AppTheme.LIGHT -> MjThemeMode.LIGHT
    AppTheme.DARK -> MjThemeMode.DARK
}

internal fun AppPalette.toMjPalette(): MjPalette = when (this) {
    AppPalette.DYNAMIC -> MjPalette.DYNAMIC
    AppPalette.VIOLET -> MjPalette.VIOLET
    AppPalette.INDIGO -> MjPalette.INDIGO
    AppPalette.BLUE -> MjPalette.BLUE
    AppPalette.OCEAN -> MjPalette.OCEAN
    AppPalette.TEAL -> MjPalette.TEAL
    AppPalette.FOREST -> MjPalette.FOREST
    AppPalette.LIME -> MjPalette.LIME
    AppPalette.AMBER -> MjPalette.AMBER
    AppPalette.ORANGE -> MjPalette.ORANGE
    AppPalette.RED -> MjPalette.RED
    AppPalette.ROSE -> MjPalette.ROSE
}
