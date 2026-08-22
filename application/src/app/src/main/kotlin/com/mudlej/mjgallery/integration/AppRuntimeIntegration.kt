package com.mudlej.mjgallery.integration

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import android.view.FrameMetrics
import android.view.PixelCopy
import android.view.View
import android.view.ViewTreeObserver
import android.view.Window
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.mudlej.mjgallery.design.MjEffectMode
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.MjPermissionScope
import com.mudlej.mjgallery.domain.diagnostics.ProcessRouteCategory
import com.mudlej.mjgallery.design.MjRootDestination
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

internal fun hasVisualMediaAccess(imagesGranted: Boolean, videosGranted: Boolean, selectedGranted: Boolean): Boolean =
    imagesGranted || videosGranted || selectedGranted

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
    onBodyRegionsChanged: (List<MjLayoutBounds>) -> Unit = {},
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
            onBodyRegionsChanged = onBodyRegionsChanged,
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
        onBodyRegionsChanged = onBodyRegionsChanged,
    )
}

internal enum class NavigationEffectPresentation { FROSTED, LIVE_SAMPLED }

@Immutable
internal data class LiveEffectPolicyInputs(
    val platformSupported: Boolean,
    val hardwareAccelerated: Boolean,
    val powerSaveEnabled: Boolean,
    val highContrastEnabled: Boolean,
    val frameBudgetMet: Boolean,
)

internal fun resolveNavigationEffectPresentation(
    effectMode: MjEffectMode,
    policy: LiveEffectPolicyInputs,
    sampleAvailable: Boolean,
): NavigationEffectPresentation = if (
    effectMode == MjEffectMode.LIVE &&
    policy.platformSupported &&
    policy.hardwareAccelerated &&
    !policy.powerSaveEnabled &&
    !policy.highContrastEnabled &&
    policy.frameBudgetMet &&
    sampleAvailable
) {
    NavigationEffectPresentation.LIVE_SAMPLED
} else {
    NavigationEffectPresentation.FROSTED
}

internal fun interface LiveEffectPolicyChangeSource {
    fun subscribe(onChanged: () -> Unit): () -> Unit
}

internal class LiveEffectPolicyListenerOwner private constructor(
    private val subscriptions: List<() -> Unit>,
) : AutoCloseable {
    private var closed = false

    override fun close() {
        if (closed) return
        closed = true
        subscriptions.asReversed().forEach { unsubscribe ->
            runCatching { unsubscribe() }
        }
    }

    companion object {
        fun attach(
            sources: List<LiveEffectPolicyChangeSource>,
            onChanged: () -> Unit,
        ): LiveEffectPolicyListenerOwner {
            val subscriptions = mutableListOf<() -> Unit>()
            try {
                sources.forEach { source ->
                    subscriptions += source.subscribe(onChanged)
                }
            } catch (failure: RuntimeException) {
                subscriptions.asReversed().forEach { unsubscribe ->
                    runCatching { unsubscribe() }
                }
                throw failure
            }
            return LiveEffectPolicyListenerOwner(subscriptions)
        }
    }
}

@Composable
internal fun rememberLiveEffectPolicy(
    activity: Activity,
    monitorFrames: Boolean,
): LiveEffectPolicyInputs {
    var revision by remember { mutableIntStateOf(0) }
    var frameBudgetMet by remember { mutableStateOf(true) }
    var highContrastEnabled by remember(activity) {
        mutableStateOf(isHighContrastTextEnabled(activity))
    }
    val lifecycleOwner = activity as LifecycleOwner
    DisposableEffect(activity, lifecycleOwner, monitorFrames) {
        val powerReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                revision += 1
            }
        }
        ContextCompat.registerReceiver(
            activity,
            powerReceiver,
            IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        val accessibility = activity.getSystemService(AccessibilityManager::class.java)
        val accessibilitySources = buildList {
            if (accessibility != null) {
                add(
                    LiveEffectPolicyChangeSource { onChanged ->
                        val listener = AccessibilityManager.AccessibilityStateChangeListener {
                            highContrastEnabled = isHighContrastTextEnabled(activity)
                            onChanged()
                        }
                        accessibility.addAccessibilityStateChangeListener(listener)
                        val unsubscribe = {
                            accessibility.removeAccessibilityStateChangeListener(listener)
                            Unit
                        }
                        unsubscribe
                    },
                )
            }
            if (Build.VERSION.SDK_INT >= 36) {
                if (accessibility != null) {
                    add(
                        highContrastTextChangeSource(
                            activity = activity,
                            accessibility = accessibility,
                            onHighContrastChanged = { enabled -> highContrastEnabled = enabled },
                        ),
                    )
                }
            } else {
                add(
                    legacyHighContrastTextChangeSource(
                        activity = activity,
                        onHighContrastChanged = { enabled -> highContrastEnabled = enabled },
                    ),
                )
            }
        }
        val accessibilityListeners = LiveEffectPolicyListenerOwner.attach(accessibilitySources) {
            revision += 1
        }
        highContrastEnabled = isHighContrastTextEnabled(activity)
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                highContrastEnabled = isHighContrastTextEnabled(activity)
                revision += 1
            }
        }
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
        val frameGate = if (monitorFrames) {
            RuntimeFrameBudgetGate(activity.window) { passes -> frameBudgetMet = passes }.also { it.start() }
        } else {
            frameBudgetMet = true
            null
        }
        onDispose {
            accessibilityListeners.close()
            frameGate?.close()
            lifecycleOwner.lifecycle.removeObserver(lifecycleObserver)
            activity.unregisterReceiver(powerReceiver)
        }
    }
    return revision.let {
        LiveEffectPolicyInputs(
            platformSupported = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S,
            hardwareAccelerated = activity.window.decorView.isHardwareAccelerated,
            powerSaveEnabled = activity.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true,
            highContrastEnabled = highContrastEnabled,
            frameBudgetMet = frameBudgetMet,
        )
    }
}

private fun isHighContrastTextEnabled(activity: Activity): Boolean {
    if (Build.VERSION.SDK_INT >= 36) {
        return activity.getSystemService(AccessibilityManager::class.java)?.isHighContrastTextEnabled != false
    }
    return try {
        Settings.Secure.getInt(activity.contentResolver, HIGH_TEXT_CONTRAST_SETTING, 0) != 0
    } catch (_: RuntimeException) {
        true
    }
}

private fun legacyHighContrastTextChangeSource(
    activity: Activity,
    onHighContrastChanged: (Boolean) -> Unit,
): LiveEffectPolicyChangeSource = LiveEffectPolicyChangeSource { onChanged ->
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            onHighContrastChanged(isHighContrastTextEnabled(activity))
            onChanged()
        }
    }
    activity.contentResolver.registerContentObserver(
        Settings.Secure.getUriFor(HIGH_TEXT_CONTRAST_SETTING),
        false,
        observer,
    )
    val unsubscribe = {
        activity.contentResolver.unregisterContentObserver(observer)
        Unit
    }
    unsubscribe
}

@RequiresApi(36)
private fun highContrastTextChangeSource(
    activity: Activity,
    accessibility: AccessibilityManager,
    onHighContrastChanged: (Boolean) -> Unit,
): LiveEffectPolicyChangeSource = LiveEffectPolicyChangeSource { onChanged ->
    val listener = AccessibilityManager.HighContrastTextStateChangeListener { enabled ->
        onHighContrastChanged(enabled)
        onChanged()
    }
    accessibility.addHighContrastTextStateChangeListener(activity.mainExecutor, listener)
    val unsubscribe = {
        accessibility.removeHighContrastTextStateChangeListener(listener)
        Unit
    }
    unsubscribe
}

internal class BackdropSampleBoundsOwner {
    private var destinationBounds: MjLayoutBounds? = null
    private var sourceBounds: MjLayoutBounds? = null
    private var density = Float.NaN

    var generation: Long = 0L
        private set

    fun update(
        destinationBounds: MjLayoutBounds,
        sourceBounds: MjLayoutBounds,
        density: Float,
    ): Boolean {
        if (
            this.destinationBounds == destinationBounds &&
            this.sourceBounds == sourceBounds &&
            this.density == density
        ) {
            return false
        }
        this.destinationBounds = destinationBounds
        this.sourceBounds = sourceBounds
        this.density = density
        advance()
        return true
    }

    fun advance() {
        generation += 1L
    }

    fun owns(requestGeneration: Long): Boolean = requestGeneration == generation
}

@Composable
internal fun LiveSampledNavigationBackdrop(
    activity: Activity,
    bounds: MjLayoutBounds,
    sourceBounds: MjLayoutBounds,
    enabled: Boolean,
    onSampleAvailabilityChanged: (Boolean) -> Unit,
) {
    val currentAvailabilityCallback by rememberUpdatedState(onSampleAvailabilityChanged)
    val density = LocalDensity.current.density
    if (!enabled || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
        LaunchedEffect(enabled) { currentAvailabilityCallback(false) }
        return
    }

    val sampler = remember(activity) {
        LiveNavigationBackdropView(activity).apply {
            sourceWindow = activity.window
            availabilityCallback = { currentAvailabilityCallback(it) }
            updateSampleBounds(bounds, sourceBounds, density)
        }
    }
    AndroidView(
        factory = { sampler },
        update = {
            it.sourceWindow = activity.window
            it.availabilityCallback = { available -> currentAvailabilityCallback(available) }
            it.updateSampleBounds(bounds, sourceBounds, density)
        },
        modifier = Modifier.layoutBounds(bounds),
    )
    DisposableEffect(sampler) {
        sampler.observeSourceFrames()
        onDispose {
            sampler.release()
            currentAvailabilityCallback(false)
        }
    }
}

private fun Modifier.layoutBounds(bounds: MjLayoutBounds): Modifier = this
    .absoluteOffset(bounds.leftDp.dp, bounds.topDp.dp)
    .width(bounds.widthDp.dp)
    .height(bounds.heightDp.dp)

@RequiresApi(Build.VERSION_CODES.S)
private class LiveNavigationBackdropView(context: Context) : View(context) {
    var sourceWindow: android.view.Window? = null
    var availabilityCallback: (Boolean) -> Unit = {}
    private var sourceOffsetXPx: Int = 0
    private var sourceOffsetYPx: Int = 0
    private val handler = Handler(Looper.getMainLooper())
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val windowPosition = IntArray(2)
    init {
        setRenderEffect(
            RenderEffect.createBlurEffect(
                LIVE_BLUR_RADIUS_PX,
                LIVE_BLUR_RADIUS_PX,
                Shader.TileMode.CLAMP,
            ),
        )
    }
    private val boundsOwner = BackdropSampleBoundsOwner()
    private var sample: Bitmap? = null
    private var sampleAvailable = false
    private var requestInFlight = false
    private var inFlightTarget: Bitmap? = null
    private var inFlightGeneration = 0L
    private var released = false
    private var ignoreOwnInvalidation = false
    private var observingSourceFrames = false
    private var sampleAfterFrameCommitScheduled = false
    private val sourceFrameObserver = ViewTreeObserver.OnPreDrawListener {
        if (ignoreOwnInvalidation) {
            ignoreOwnInvalidation = false
        } else {
            scheduleSampleAfterFrameCommit()
        }
        true
    }
    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        if (width == oldWidth && height == oldHeight) return
        boundsOwner.advance()
        sample?.takeUnless { it === inFlightTarget }?.recycle()
        sample = if (!released && width > 0 && height > 0) {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        } else {
            null
        }
        ignoreOwnInvalidation = false
        markSampleUnavailable()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        observeSourceFrames()
    }

    override fun onDetachedFromWindow() {
        stopObservingSourceFrames()
        super.onDetachedFromWindow()
    }

    fun updateSampleBounds(
        destinationBounds: MjLayoutBounds,
        sourceBounds: MjLayoutBounds,
        density: Float,
    ) {
        if (!boundsOwner.update(destinationBounds, sourceBounds, density)) return
        if (requestInFlight && sample === inFlightTarget) {
            sample = null
        }
        sourceOffsetXPx = ((sourceBounds.leftDp - destinationBounds.leftDp) * density).toInt()
        sourceOffsetYPx = ((sourceBounds.topDp - destinationBounds.topDp) * density).toInt()
        ignoreOwnInvalidation = false
        markSampleUnavailable()
        invalidate()
    }

    fun observeSourceFrames() {
        if (!isAttachedToWindow || observingSourceFrames || !viewTreeObserver.isAlive) return
        viewTreeObserver.addOnPreDrawListener(sourceFrameObserver)
        observingSourceFrames = true
        scheduleSampleAfterFrameCommit()
    }

    private fun stopObservingSourceFrames() {
        if (observingSourceFrames && viewTreeObserver.isAlive) {
            viewTreeObserver.removeOnPreDrawListener(sourceFrameObserver)
        }
        observingSourceFrames = false
    }
    private fun scheduleSampleAfterFrameCommit() {
        if (sampleAfterFrameCommitScheduled || released || !isAttachedToWindow || !viewTreeObserver.isAlive) return
        sampleAfterFrameCommitScheduled = true
        viewTreeObserver.registerFrameCommitCallback {
            sampleAfterFrameCommitScheduled = false
            if (!released && isAttachedToWindow) requestSample()
        }
    }
    fun requestSample() {
        val window = sourceWindow ?: return
        if (released || !isAttachedToWindow) return
        val requestGeneration = boundsOwner.generation
        if (requestInFlight) {
            if (requestGeneration == inFlightGeneration) return
            requestInFlight = false
            inFlightTarget = null
        }
        val target = sample ?: if (width > 0 && height > 0) {
            Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).also { sample = it }
        } else {
            return
        }
        getLocationInWindow(windowPosition)
        val source = Rect(
            windowPosition[0] + sourceOffsetXPx,
            windowPosition[1] + sourceOffsetYPx,
            windowPosition[0] + sourceOffsetXPx + width,
            windowPosition[1] + sourceOffsetYPx + height,
        )
        requestInFlight = true
        inFlightTarget = target
        inFlightGeneration = requestGeneration
        try {
            PixelCopy.request(window, source, target, { result ->
                if (target === inFlightTarget && requestGeneration == inFlightGeneration) {
                    requestInFlight = false
                    inFlightTarget = null
                }
                if (released) {
                    target.recycle()
                    return@request
                }
                if (!boundsOwner.owns(requestGeneration) || target !== sample) {
                    if (target !== sample) target.recycle()
                    if (!sampleAvailable) {
                        ignoreOwnInvalidation = false
                        invalidate()
                    }
                    return@request
                }
                val available = result == PixelCopy.SUCCESS
                sampleAvailable = available
                availabilityCallback(available)
                if (available) {
                    ignoreOwnInvalidation = true
                    invalidate()
                }
            }, handler)
        } catch (_: IllegalArgumentException) {
            if (target === inFlightTarget && requestGeneration == inFlightGeneration) {
                requestInFlight = false
                inFlightTarget = null
            }
            if (boundsOwner.owns(requestGeneration)) {
                markSampleUnavailable()
            } else {
                ignoreOwnInvalidation = false
                invalidate()
            }
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (sampleAvailable) {
            sample?.takeUnless(Bitmap::isRecycled)?.let { canvas.drawBitmap(it, 0f, 0f, paint) }
        }
    }

    private fun markSampleUnavailable() {
        val wasAvailable = sampleAvailable
        sampleAvailable = false
        availabilityCallback(false)
        if (wasAvailable) invalidate()
    }

    fun release() {
        released = true
        stopObservingSourceFrames()
        sampleAfterFrameCommitScheduled = false
        requestInFlight = false
        sampleAvailable = false
        sample?.takeUnless { it === inFlightTarget }?.recycle()
        sample = null
    }
}

private class RuntimeFrameBudgetGate(
    private val window: Window,
    private val onGateChanged: (Boolean) -> Unit,
) : AutoCloseable {
    private val samples = LongArray(FRAME_GATE_SAMPLE_COUNT)
    private var sampleCount = 0
    private var nextSample = 0
    private var passing = true
    private val listener = Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
        val duration = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        if (duration > 0L) {
            samples[nextSample] = duration
            nextSample = (nextSample + 1) % FRAME_GATE_SAMPLE_COUNT
            sampleCount = (sampleCount + 1).coerceAtMost(FRAME_GATE_SAMPLE_COUNT)
            if (sampleCount >= FRAME_GATE_MINIMUM_SAMPLES) {
                val refreshRate = window.decorView.display?.refreshRate?.takeIf { it > 0f } ?: 60f
                val deadline = (NANOS_PER_SECOND / refreshRate).toLong()
                var misses = 0
                var hardFailure = false
                for (index in 0 until sampleCount) {
                    if (samples[index] > deadline) misses += 1
                    if (samples[index] >= MAX_APP_FRAME_NANOS) hardFailure = true
                }
                val withinBudget = misses * 100 < sampleCount && !hardFailure
                if (withinBudget != passing) {
                    passing = withinBudget
                    onGateChanged(withinBudget)
                }
            }
        }
    }

    fun start() {
        window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
    }

    override fun close() {
        window.removeOnFrameMetricsAvailableListener(listener)
    }
}

private const val FRAME_GATE_SAMPLE_COUNT = 120
private const val FRAME_GATE_MINIMUM_SAMPLES = 30
private const val NANOS_PER_SECOND = 1_000_000_000f
private const val MAX_APP_FRAME_NANOS = 100_000_000L
private const val LIVE_BLUR_RADIUS_PX = 28f
private const val HIGH_TEXT_CONTRAST_SETTING = "high_text_contrast_enabled"
