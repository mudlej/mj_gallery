package com.mudlej.mjgallery.integration

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.BidiFormatter
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.animation.fadeIn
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.os.LocaleListCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.flowWithLifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.compose.collectAsLazyPagingItems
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
import com.mudlej.mjgallery.design.MjSpacing
import com.mudlej.mjgallery.design.MjSizes
import com.mudlej.mjgallery.design.MjWindowWidthClass
import com.mudlej.mjgallery.design.MjSeparatingHinge
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.design.resolveMjNavigationLayout
import com.mudlej.mjgallery.diagnostics.DiagnosticShareRequestFactory
import com.mudlej.mjgallery.diagnostics.LocalDiagnosticRecorder
import com.mudlej.mjgallery.diagnostics.LocalProcessSummaryController
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExport
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticExportReview
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticHealth as DomainHealth
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticSeverityCounts
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticStore
import com.mudlej.mjgallery.domain.diagnostics.DiagnosticSummary
import com.mudlej.mjgallery.domain.diagnostics.ProcessExitCategory
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryUpdate
import com.mudlej.mjgallery.domain.diagnostics.ProcessSummaryStateMachine
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SettingsCategory
import com.mudlej.mjgallery.domain.navigation.SettingsTarget
import com.mudlej.mjgallery.domain.navigation.isValidSecondaryRouteStack
import com.mudlej.mjgallery.domain.preferences.AppLocale
import com.mudlej.mjgallery.domain.preferences.AppPalette
import com.mudlej.mjgallery.domain.preferences.AppPreferences
import com.mudlej.mjgallery.domain.preferences.AppTheme
import com.mudlej.mjgallery.domain.preferences.PreferenceLoadState
import com.mudlej.mjgallery.domain.preferences.PreferenceStore
import com.mudlej.mjgallery.domain.preferences.PreferenceUpdateFailure
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import com.mudlej.mjgallery.feature.browse.TimelineCallbacks
import com.mudlej.mjgallery.feature.browse.TimelineGridConfiguration
import com.mudlej.mjgallery.feature.browse.TimelinePreview
import com.mudlej.mjgallery.feature.browse.TimelineScreenState
import com.mudlej.mjgallery.media.PreviewRenderer
import com.mudlej.mjgallery.media.PreviewRequest
import com.mudlej.mjgallery.feature.settings.AboutCallbacks
import com.mudlej.mjgallery.feature.settings.AboutScreen
import com.mudlej.mjgallery.feature.settings.AboutState
import com.mudlej.mjgallery.feature.settings.DiagnosticCount
import com.mudlej.mjgallery.feature.settings.DiagnosticExportPhase
import com.mudlej.mjgallery.feature.settings.DiagnosticExportReviewCallbacks
import com.mudlej.mjgallery.feature.settings.DiagnosticExportReviewScreen
import com.mudlej.mjgallery.feature.settings.DiagnosticExportReviewState
import com.mudlej.mjgallery.feature.settings.DiagnosticHealth
import com.mudlej.mjgallery.feature.settings.DiagnosticsCallbacks
import com.mudlej.mjgallery.feature.settings.DiagnosticsContent
import com.mudlej.mjgallery.feature.settings.DiagnosticsScreen
import com.mudlej.mjgallery.feature.settings.DiagnosticsState
import com.mudlej.mjgallery.feature.settings.LicenseDetailsCallbacks
import com.mudlej.mjgallery.feature.settings.LicensesCallbacks
import com.mudlej.mjgallery.feature.settings.LicensesContent
import com.mudlej.mjgallery.feature.settings.LicensesState
import com.mudlej.mjgallery.feature.settings.OpenSourceLicenseDetailsScreen
import com.mudlej.mjgallery.feature.settings.OpenSourceLicensesScreen
import com.mudlej.mjgallery.feature.settings.SettingsCategoryCallbacks
import com.mudlej.mjgallery.feature.settings.SettingsCategoryScreen
import com.mudlej.mjgallery.feature.settings.SettingsCategoryState
import com.mudlej.mjgallery.feature.settings.SettingsHubCallbacks
import com.mudlej.mjgallery.feature.settings.SettingsHubDestination
import com.mudlej.mjgallery.feature.settings.SettingsHubScreen
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.AboutKey
import com.mudlej.mjgallery.navigation.DiagnosticExportReviewKey
import com.mudlej.mjgallery.navigation.DiagnosticsKey
import com.mudlej.mjgallery.navigation.LicenseDetailsKey
import com.mudlej.mjgallery.navigation.LicensesKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SettingsCategoryKey
import com.mudlej.mjgallery.navigation.SettingsKey
import com.mudlej.mjgallery.navigation.toAppNavKey
import com.mudlej.mjgallery.navigation.toSecondaryRouteDescriptor
import java.io.IOException
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch


internal fun resolveTimelineGridProfile(
    windowWidthClass: MjWindowWidthClass,
): TimelineGridProfile = when (windowWidthClass) {
    MjWindowWidthClass.COMPACT -> TimelineGridProfile.COMPACT
    MjWindowWidthClass.MEDIUM,
    MjWindowWidthClass.EXPANDED,
    -> TimelineGridProfile.EXPANDED
}

@Composable
internal fun AppShell(
    activity: Activity,
    initialPreferences: AppPreferences,
    preferenceStore: PreferenceStore,
    diagnosticStore: DiagnosticStore,
    diagnosticRecorder: LocalDiagnosticRecorder,
    licenseInventory: PackagedLicenseInventory,
    processSummaryController: LocalProcessSummaryController,
    timelineViewModel: TimelineViewModel,
    previewRenderer: PreviewRenderer,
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
    val snackbar = remember { SnackbarHostState() }
    val navigationChanges = remember { LatestNavigationCoordinator() }
    fun applyNavigation(request: NavigationRequest) {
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
    suspend fun persistNavigation(first: NavigationRequest) {
        var request = first
        var lastPersisted: NavigationRequest? = null
        while (true) {
            val result = preferenceStore.updateNavigation(
                request.selectedRoot,
                request.secondaryRoutes,
            )
            if (result is Either.Right) lastPersisted = request
            when (val completion = navigationChanges.complete(request, result is Either.Right)) {
                is NavigationCompletion.Persist -> request = completion.request
                is NavigationCompletion.Finished -> {
                    val accepted = if (result is Either.Right) request else lastPersisted
                    accepted?.let(::applyNavigation)
                    if (result is Either.Left) {
                        snackbar.showSnackbar(
                            activity.getString(R.string.mj_preference_update_failed),
                        )
                    }
                    return
                }
            }
        }
    }
    fun requestNavigation(stack: List<AppNavKey>) {
        navigationChanges.request(NavigationRequest(stack.toList()))
            ?.let { first -> scope.launch { persistNavigation(first) } }
    }
    val navigate: (AppNavKey) -> Unit = { route ->
        requestNavigation(backStack.map { it as AppNavKey } + route)
    }
    val pop = {
        if (backStack.size > 1) {
            requestNavigation(backStack.dropLast(1).map { it as AppNavKey })
        }
        Unit
    }
    val current = backStack.lastOrNull() as? AppNavKey
    val currentHasSecondaryRoute by rememberUpdatedState(backStack.size > 1)
    val currentPop by rememberUpdatedState(pop)
    DisposableEffect(activity) {
        val host = activity as? ShellEscapeHost
        val handler = ShellEscapeHandler {
            dispatchShellEscape(currentHasSecondaryRoute, currentPop)
        }
        host?.shellEscapeHandler = handler
        onDispose {
            if (host?.shellEscapeHandler === handler) host.shellEscapeHandler = null
        }
    }
    LaunchedEffect(current, processSummaryController) {
        val route = current ?: return@LaunchedEffect
        when (val publication = processSummaryController.update(route.toStageZeroProcessSummary())) {
            is Either.Left -> {
                delay(ProcessSummaryStateMachine.DEFAULT_ATTEMPT_INTERVAL_MILLIS)
                processSummaryController.refreshPending()
            }
            is Either.Right -> {
                val throttled = publication.value as? ProcessSummaryUpdate.Throttled
                if (throttled != null) {
                    delay(throttled.remainingMillis)
                    processSummaryController.refreshPending()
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
    BackHandler(enabled = backStack.size > 1, onBack = pop)
    val timelineState by timelineViewModel.state.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val lifecycleTimeline = remember(timelineViewModel.timeline, lifecycle) {
        timelineViewModel.timeline.flowWithLifecycle(lifecycle, Lifecycle.State.STARTED)
    }
    val timelineItems = lifecycleTimeline.collectAsLazyPagingItems()
    val mediaAccess = rememberMediaAccessLauncher(
        activity = activity,
        onPermissionResult = timelineViewModel::permissionResult,
        onResume = timelineViewModel::resumed,
    )
    val timelineCallbacks = TimelineCallbacks(
        onRequestAccess = { mediaAccess.request(timelineViewModel.requestAccessKinds()) },
        onChangeAccess = { mediaAccess.request(timelineViewModel.changeAccessKinds()) },
        onRetry = timelineViewModel::retry,
        onOpenSettings = { navigate(SettingsKey) },
        onGridColumnsChanged = { profile, choice ->
            scope.launch {
                if (preferenceStore.updateTimelineGridColumns(profile, choice) is Either.Left) {
                    snackbar.showSnackbar(activity.getString(R.string.mj_preference_update_failed))
                }
            }
        },
    )
    val timelinePreview = remember(previewRenderer) {
        TimelinePreview { tile, description, failure, previewModifier ->
            previewRenderer(
                PreviewRequest(
                    key = tile.key,
                    generationModified = tile.generationModified,
                    sourceSize = tile.size,
                    contentDescription = description,
                    failureDescription = failure,
                ),
                previewModifier,
            )
        }
    }
    val deferredMediaAccessAvailable = when (val state = timelineState) {
        is TimelineScreenState.Content -> !state.scope.bothDenied
        is TimelineScreenState.Empty -> !state.scope.bothDenied
        is TimelineScreenState.PermissionRequired -> false
        TimelineScreenState.Bootstrapping, TimelineScreenState.Unavailable -> true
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
            modifier = Modifier.fillMaxSize(),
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
            val timelineGridProfile = resolveTimelineGridProfile(decision.windowWidthClass)
            val timelineGridConfiguration = TimelineGridConfiguration(
                profile = timelineGridProfile,
                choice = preferences.timelineGridColumns(timelineGridProfile),
            )
            val routeBounds = if (current is RootKey) decision.safeBounds else decision.paneBounds
            val rootLayoutRegions = remember(decision) {
                decision.contentRegions.map { it.relativeTo(decision.safeBounds) }
            }
            NavDisplay(
                backStack = backStack,
                onBack = pop,
                transitionSpec = { atomicShellRouteTransition() },
                popTransitionSpec = { atomicShellRouteTransition() },
                predictivePopTransitionSpec = { _ -> atomicShellRouteTransition() },
                entryProvider = entryProvider {
                    entry<RootKey> { root ->
                        RootFeatureRoute(
                            destination = root.destination,
                            deferredMediaAccessAvailable = deferredMediaAccessAvailable,
                            timelineState = timelineState,
                            timelineItems = timelineItems,
                            timelineGridConfiguration = timelineGridConfiguration,
                            timelineCallbacks = timelineCallbacks,
                            timelinePreview = timelinePreview,
                            onRequestDeferredMediaAccess = {
                                mediaAccess.request(timelineViewModel.requestAccessKinds())
                            },
                            onOpenSettings = { navigate(SettingsKey) },
                            layoutRegions = rootLayoutRegions,
                        )
                    }
                    entry<SettingsKey> {
                        SettingsHubScreen(
                            callbacks = SettingsHubCallbacks(
                                onBack = pop,
                                onOpenDestination = { destination ->
                                    when (destination) {
                                        is SettingsHubDestination.Category -> navigate(
                                            SettingsCategoryKey(destination.category, destination.target),
                                        )
                                        SettingsHubDestination.About -> navigate(AboutKey)
                                        SettingsHubDestination.Diagnostics -> navigate(DiagnosticsKey)
                                    }
                                },
                            ),
                        )
                    }
                    entry<SettingsCategoryKey> { settings ->
                        SettingsCategoryRoute(
                            preferences = preferences,
                            store = preferenceStore,
                            category = settings.category,
                            target = settings.target,
                            onBack = pop,
                            onFailure = {
                                scope.launch {
                                    snackbar.showSnackbar(activity.getString(R.string.mj_preference_update_failed))
                                }
                            },
                        )
                    }
                    entry<AboutKey> {
                        AboutScreen(
                            AboutState(
                                stringResource(R.string.mj_app_name),
                                BuildConfig.VERSION_NAME,
                                "${BuildConfig.BUILD_TYPE}:${BuildConfig.APPLICATION_ID}",
                            ),
                            AboutCallbacks(pop, { navigate(LicensesKey) }, { navigate(DiagnosticsKey) }),
                        )
                    }
                    entry<LicensesKey> {
                        LicensesRoute(licenseInventory, pop) { navigate(LicenseDetailsKey(it)) }
                    }
                    entry<LicenseDetailsKey> { LicenseDetailsRoute(activity, it.stableId, licenseInventory, pop) }
                    entry<DiagnosticsKey> {
                        DiagnosticsRoute(diagnosticStore, diagnosticRecorder, pop) {
                            navigate(DiagnosticExportReviewKey)
                        }
                    }
                    entry<DiagnosticExportReviewKey> { ExportRoute(activity, diagnosticStore, pop) }
                },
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
    }
}

internal fun atomicShellRouteTransition() =
    fadeIn(animationSpec = snap()) togetherWith fadeOut(animationSpec = snap())


internal data class NavigationRequest(val stack: List<AppNavKey>) {
    val secondaryRoutes = stack.drop(1).map { route ->
        requireNotNull(route.toSecondaryRouteDescriptor()) {
            "A secondary navigation key cannot be encoded as a root"
        }
    }

    init {
        require(stack.firstOrNull() is RootKey) {
            "A navigation request must retain one root at index zero"
        }
        require(secondaryRoutes.isValidSecondaryRouteStack()) {
            "A navigation request contained an invalid secondary route stack"
        }
    }

    val selectedRoot: RootDestination
        get() = (stack.first() as RootKey).destination
}

internal sealed interface NavigationCompletion {
    data class Persist(val request: NavigationRequest) : NavigationCompletion
    data class Finished(val request: NavigationRequest, val succeeded: Boolean) : NavigationCompletion
}

internal fun reconcileRestoredNavigation(
    backStack: List<NavKey>,
    coldStart: AppPreferences,
): NavigationRequest? {
    val restored = NavigationRequest(backStack.map { key ->
        key as? AppNavKey ?: error("The restored Navigation stack contained a foreign key")
    })
    val expected = NavigationRequest(
        listOf(RootKey(coldStart.selectedRoot)) +
            coldStart.secondaryRoutes.map { it.toAppNavKey() },
    )
    return restored.takeUnless(expected::equals)
}

internal class LatestNavigationCoordinator {
    private var active: NavigationRequest? = null
    private var pending: NavigationRequest? = null

    fun request(request: NavigationRequest): NavigationRequest? {
        if (active == null) {
            active = request
            return request
        }
        pending = request
        return null
    }

    fun complete(request: NavigationRequest, succeeded: Boolean): NavigationCompletion {
        check(active == request) { "Only the active navigation persistence request may complete" }
        val next = pending
        if (next != null) {
            active = next
            pending = null
            return NavigationCompletion.Persist(next)
        }
        active = null
        return NavigationCompletion.Finished(request, succeeded)
    }
}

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


@Composable
private fun SettingsCategoryRoute(
    preferences: AppPreferences,
    store: PreferenceStore,
    category: SettingsCategory,
    target: SettingsTarget?,
    onBack: () -> Unit,
    onFailure: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var updating by remember { mutableStateOf(false) }
    fun update(action: suspend () -> Either<*, Unit>, success: () -> Unit = {}) {
        if (updating) return
        updating = true
        scope.launch {
            if (action() is Either.Right) success() else onFailure()
            updating = false
        }
    }
    SettingsCategoryScreen(
        state = SettingsCategoryState(
            category = category,
            target = target,
            locale = preferences.locale,
            theme = preferences.theme,
            palette = preferences.palette,
            compactTimelineGridColumns = preferences.compactTimelineGridColumns,
            expandedTimelineGridColumns = preferences.expandedTimelineGridColumns,
            updateInProgress = updating,
        ),
        callbacks = SettingsCategoryCallbacks(
            onBack = onBack,
            onSelectLocale = { locale ->
                update({ store.updateLocale(locale) }) { setLocale(locale) }
            },
            onSelectTheme = { update({ store.updateTheme(it) }) },
            onSelectPalette = { update({ store.updatePalette(it) }) },
            onSelectTimelineGridColumns = { profile, choice ->
                update({ store.updateTimelineGridColumns(profile, choice) })
            },
        ),
    )
}

@Composable
private fun LicensesRoute(inventory: PackagedLicenseInventory, onBack: () -> Unit, onOpen: (String) -> Unit) {
    var generation by remember { mutableIntStateOf(0) }
    val error = stringResource(R.string.mj_license_inventory_unavailable)
    val content by produceState<LicensesContent>(LicensesContent.Loading, generation) {
        value = when (val loaded = inventory.load()) {
            is Either.Right -> LicensesContent.Ready(loaded.value)
            is Either.Left -> LicensesContent.Error(error)
        }
    }
    OpenSourceLicensesScreen(LicensesState(content), LicensesCallbacks(onBack, { generation++ }, onOpen))
}

@Composable
private fun LicenseDetailsRoute(activity: Activity, stableId: String, inventory: PackagedLicenseInventory, onBack: () -> Unit) {
    var generation by remember { mutableIntStateOf(0) }
    val error = stringResource(R.string.mj_license_inventory_unavailable)
    val content by produceState<LicensesContent>(LicensesContent.Loading, stableId, generation) {
        value = when (val loaded = inventory.load()) {
            is Either.Right -> {
                val matching = loaded.value.filter { it.stableId == stableId }
                if (matching.size == 1) LicensesContent.Ready(matching) else LicensesContent.Error(error)
            }
            is Either.Left -> LicensesContent.Error(error)
        }
    }
    val entry = (content as? LicensesContent.Ready)?.entries?.singleOrNull()
    if (entry == null) {
        OpenSourceLicensesScreen(LicensesState(content), LicensesCallbacks(onBack, { generation++ }, {}))
    } else {
        OpenSourceLicenseDetailsScreen(
            entry,
            LicenseDetailsCallbacks(onBack) { source ->
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(source)))
                } catch (_: ActivityNotFoundException) {
                } catch (_: SecurityException) {
                }
            },
        )
    }
}

@Composable
private fun DiagnosticsRoute(store: DiagnosticStore, recorder: LocalDiagnosticRecorder, onBack: () -> Unit, onExport: () -> Unit) {
    val summary by store.summary.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val content = if (failed) DiagnosticsContent.Error(stringResource(R.string.mj_diagnostic_action_failed)) else summary.toUi(busy)
    DiagnosticsScreen(
        DiagnosticsState(content),
        DiagnosticsCallbacks(
            onBack = onBack,
            onRetry = { scope.launch { recorder.refresh(); failed = false } },
            onClear = { if (!busy) scope.launch { busy = true; failed = store.clear() is Either.Left; busy = false } },
            onReviewExport = onExport,
        ),
    )
}

internal suspend fun discardUnpublishedDiagnosticExport(
    store: DiagnosticStore,
    export: DiagnosticExport?,
    published: Boolean,
): Boolean = export == null || published || store.discardExport(export) is Either.Right

@Composable
private fun ExportRoute(activity: Activity, store: DiagnosticStore, onBack: () -> Unit) {
    val scope = rememberCoroutineScope()
    var phase by remember { mutableStateOf(DiagnosticExportPhase.REVIEW) }
    var export by remember { mutableStateOf<DiagnosticExport?>(null) }
    var published by remember { mutableStateOf(false) }
    var job by remember { mutableStateOf<Job?>(null) }
    val failure = stringResource(R.string.mj_diagnostic_export_failed)
    DiagnosticExportReviewScreen(
        DiagnosticExportReviewState(
            review = export?.review ?: DiagnosticExportReview,
            phase = phase,
            failureMessage = failure.takeIf { phase == DiagnosticExportPhase.FAILED },
        ),
        DiagnosticExportReviewCallbacks(
            onCancel = {
                val activeCreation = job
                activeCreation?.cancel()
                job = scope.launch {
                    activeCreation?.join()
                    if (discardUnpublishedDiagnosticExport(store, export, published)) {
                        export = null
                        onBack()
                    } else {
                        phase = DiagnosticExportPhase.FAILED
                    }
                }
            },
            onCreateExport = {
                if (job?.isActive != true) {
                    export = null
                    published = false
                    phase = DiagnosticExportPhase.CREATING
                    job = scope.launch {
                        when (val result = store.createExport()) {
                            is Either.Right -> {
                                export = result.value
                                phase = DiagnosticExportPhase.READY_TO_SHARE
                            }
                            is Either.Left -> phase = DiagnosticExportPhase.FAILED
                        }
                    }
                }
            },
            onCancelCreation = {
                val activeCreation = job
                activeCreation?.cancel()
                job = scope.launch {
                    activeCreation?.join()
                    if (discardUnpublishedDiagnosticExport(store, export, published)) {
                        export = null
                        phase = DiagnosticExportPhase.REVIEW
                    } else {
                        phase = DiagnosticExportPhase.FAILED
                    }
                }
            },
            onShare = {
                val realExport = export
                if (phase == DiagnosticExportPhase.READY_TO_SHARE && realExport != null) {
                    try {
                        activity.startActivity(DiagnosticShareRequestFactory.create(activity, realExport).chooserIntent)
                        published = true
                    } catch (_: IOException) {
                        phase = DiagnosticExportPhase.FAILED
                    } catch (_: IllegalArgumentException) {
                        phase = DiagnosticExportPhase.FAILED
                    } catch (_: ActivityNotFoundException) {
                        phase = DiagnosticExportPhase.FAILED
                    } catch (_: SecurityException) {
                        phase = DiagnosticExportPhase.FAILED
                    }
                }
            },
        ),
    )
}

@Composable
private fun DiagnosticSummary.toUi(busy: Boolean): DiagnosticsContent.Ready {
    val context = androidx.compose.ui.platform.LocalContext.current
    val oldestEpochMillis = retainedPeriod.oldestEpochMillis
    val newestEpochMillis = retainedPeriod.newestEpochMillis
    val period = if (oldestEpochMillis == null || newestEpochMillis == null) {
        stringResource(R.string.mj_diagnostic_none_retained)
    } else {
        val formatter = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
        stringResource(
            R.string.mj_diagnostic_period_value,
            formatter.format(Date(oldestEpochMillis)),
            formatter.format(Date(newestEpochMillis)),
        )
    }
    val counts = buildList {
        addCounts(stringResource(R.string.mj_diagnostic_persisted), persisted)
        addCounts(stringResource(R.string.mj_diagnostic_dropped), dropped)
    }
    return DiagnosticsContent.Ready(
        health = when (health) {
            DomainHealth.HEALTHY -> DiagnosticHealth.HEALTHY
            DomainHealth.DEGRADED -> DiagnosticHealth.DEGRADED
            DomainHealth.UNAVAILABLE -> DiagnosticHealth.UNAVAILABLE
        },
        retainedPeriod = period,
        retainedSize = Formatter.formatShortFileSize(context, retainedBytes),
        eventCounts = counts,
        lastExitCategory = lastProcessExit?.label(),
        clearEnabled = !busy,
        exportEnabled = !busy,
    )
}

@Composable
private fun MutableList<DiagnosticCount>.addCounts(prefix: String, counts: DiagnosticSeverityCounts) {
    val formatter = NumberFormat.getIntegerInstance()
    add(DiagnosticCount(stringResource(R.string.mj_diagnostic_count_info, prefix), formatter.format(counts.info)))
    add(DiagnosticCount(stringResource(R.string.mj_diagnostic_count_warning, prefix), formatter.format(counts.warning)))
    add(DiagnosticCount(stringResource(R.string.mj_diagnostic_count_error, prefix), formatter.format(counts.error)))
}

@Composable
private fun ProcessExitCategory.label() = stringResource(
    when (this) {
        ProcessExitCategory.CRASH -> R.string.mj_exit_crash
        ProcessExitCategory.NATIVE_CRASH -> R.string.mj_exit_native_crash
        ProcessExitCategory.ANR -> R.string.mj_exit_anr
        ProcessExitCategory.LOW_MEMORY -> R.string.mj_exit_low_memory
        ProcessExitCategory.RESOURCE_LIMIT -> R.string.mj_exit_resource_limit
        ProcessExitCategory.SIGNAL -> R.string.mj_exit_signaled
        ProcessExitCategory.PERMISSION_CHANGE -> R.string.mj_exit_permission_change
        ProcessExitCategory.APP_UPDATE -> R.string.mj_exit_app_update
        ProcessExitCategory.USER_REQUESTED -> R.string.mj_exit_user_requested
    },
)


private fun setLocale(locale: AppLocale) = AppCompatDelegate.setApplicationLocales(
    LocaleListCompat.forLanguageTags(
        when (locale) {
            AppLocale.SYSTEM -> ""
            AppLocale.ENGLISH -> "en"
            AppLocale.ARABIC -> "ar"
        },
    ),
)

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
