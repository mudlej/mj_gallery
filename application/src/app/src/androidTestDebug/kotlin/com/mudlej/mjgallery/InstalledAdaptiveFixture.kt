package com.mudlej.mjgallery

import android.app.Activity
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.WindowInsets
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowInfoTrackerDecorator
import androidx.window.layout.WindowLayoutInfo
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

internal class InstalledAdaptiveFixture(
    private val shell: InstalledShellFixture,
) : AutoCloseable {
    private val ui = shell.ui
    private val activity = shell.activity

    fun applyDisplayMatrixCell(cell: DisplayMatrixCell) {
        ui.shell("wm size reset")
        ui.shell("wm density reset")
        ui.device.waitForIdle()
        when (cell.orientation) {
            Configuration.ORIENTATION_PORTRAIT -> ui.device.setOrientationPortrait()
            Configuration.ORIENTATION_LANDSCAPE -> ui.device.setOrientationLandscape()
            else -> throw AssertionError("${cell.label}: unsupported orientation ${cell.orientation}")
        }
        ui.device.waitForIdle()
        val widthPixels = cell.expectedWidthDp * cell.densityDpi / BASE_DENSITY_DPI
        val heightPixels = cell.expectedHeightDp * cell.densityDpi / BASE_DENSITY_DPI
        check(widthPixels * BASE_DENSITY_DPI == cell.expectedWidthDp * cell.densityDpi)
        check(heightPixels * BASE_DENSITY_DPI == cell.expectedHeightDp * cell.densityDpi)
        val baseWidth = if (ui.device.isNaturalOrientation) widthPixels else heightPixels
        val baseHeight = if (ui.device.isNaturalOrientation) heightPixels else widthPixels
        ui.shell("wm density ${cell.densityDpi}")
        ui.shell("wm size ${baseWidth}x$baseHeight")
        ui.device.waitForIdle()
        activity.recreate()
        assertDisplayConfigurationConverges(cell)
    }

    fun assertConfiguration(fontScale: Float, expanded: Boolean, rootLabels: List<String> = ROOTS) {
        val observedFont = AtomicReference<Float>()
        val widthDp = AtomicReference<Int>()
        activity.onActivity {
            observedFont.set(it.resources.configuration.fontScale)
            widthDp.set(it.resources.configuration.screenWidthDp)
        }
        assertEquals(fontScale, observedFont.get(), 0.02f)
        if (expanded) {
            assertTrue("Expanded/tablet control did not reach 840dp", widthDp.get() >= 840)
        } else {
            assertTrue("Compact control unexpectedly reached the expanded breakpoint", widthDp.get() < 840)
        }
        rootLabels.forEach(ui::waitForText)
    }

    fun assertNavigationInsideSafeDrawing(
        rootLabels: List<String> = ROOTS,
        navigationDescription: String = "Main destinations",
    ) {
        val safe = AtomicReference<Rect>()
        activity.onActivity { current ->
            val decor = current.window.decorView
            val insets = decor.rootWindowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            val location = IntArray(2)
            decor.getLocationOnScreen(location)
            safe.set(Rect(location[0] + insets.left, location[1] + insets.top,
                location[0] + decor.width - insets.right, location[1] + decor.height - insets.bottom))
        }
        val nav = ui.navigationBounds(navigationDescription)
        assertTrue("Navigation left was outside safe drawing: nav=$nav safe=${safe.get()}", nav.left >= safe.get().left - 2)
        assertTrue("Navigation top was outside safe drawing: nav=$nav safe=${safe.get()}", nav.top >= safe.get().top - 2)
        assertTrue("Navigation right was outside safe drawing: nav=$nav safe=${safe.get()}", nav.right <= safe.get().right + 2)
        assertTrue("Navigation bottom was outside safe drawing: nav=$nav safe=${safe.get()}", nav.bottom <= safe.get().bottom + 2)
        assertRectOnScreen(nav)
        rootLabels.forEach { root ->
            val item = ui.selectableNode(root).visibleBounds
            assertTrue("$root was clipped outside navigation bounds: item=$item nav=$nav", nav.contains(item))
            assertTouchTarget(root, ui.selectableNode(root))
        }
    }

    fun assertRowPattern(expectedDescendingCounts: List<Int>, rootLabels: List<String> = ROOTS) {
        val centers = rootLabels.map { ui.selectableNode(it).visibleBounds.centerY() }.sorted()
        val rows = mutableListOf<MutableList<Int>>()
        centers.forEach { center ->
            val row = rows.lastOrNull()?.takeIf { kotlin.math.abs(it.average() - center) <= ROW_TOLERANCE_PX }
            if (row == null) rows += mutableListOf(center) else row += center
        }
        assertEquals(
            "Installed navigation did not use the required standard row/accessible 3+2 geometry",
            expectedDescendingCounts.sortedDescending(),
            rows.map { it.size }.sortedDescending(),
        )
    }

    fun injectSeparatingHinge(bounds: Rect, orientation: FoldingFeature.Orientation) {
        val origin = IntArray(2)
        activity.onActivity { it.window.decorView.getLocationOnScreen(origin) }
        val windowBounds = Rect(bounds).apply { offset(-origin[0], -origin[1]) }
        val layouts = MutableStateFlow(WindowLayoutInfo(listOf(TestSeparatingFoldingFeature(windowBounds, orientation))))
        WindowInfoTracker.overrideDecorator(object : WindowInfoTrackerDecorator {
            override fun decorate(tracker: WindowInfoTracker): WindowInfoTracker = object : WindowInfoTracker {
                override fun windowLayoutInfo(activity: Activity): Flow<WindowLayoutInfo> = layouts
            }
        })
    }

    fun permissionBodyBounds(): List<Rect> = listOf(
        ui.waitForText(PERMISSION_TITLE).visibleBounds,
        ui.waitForText(PERMISSION_MESSAGE).visibleBounds,
        reachablePermissionAction().visibleBounds,
    )

    fun assertNoRootOrNavigationActionIntersects(hinge: Rect) {
        val actions = buildList {
            ROOTS.forEach { root -> addAll(ui.selectableNodes(root)) }
            add(ui.waitForSettingsAction())
            add(reachablePermissionAction())
        }.distinctBy { it.visibleBounds }
        actions.forEach { action ->
            val bounds = action.visibleBounds
            assertTrue("Actionable root/navigation node had empty bounds", !bounds.isEmpty)
            assertFalse("Actionable bounds intersected separating hinge: action=$bounds hinge=$hinge", Rect.intersects(bounds, hinge))
        }
    }

    fun assertTouchTarget(label: String, action: androidx.test.uiautomator.UiObject2) {
        val density = AtomicReference<Float>()
        activity.onActivity { density.set(it.resources.displayMetrics.density) }
        val minimumPixels = PREFERRED_TOUCH_TARGET_DP * density.get() - TOUCH_TARGET_TOLERANCE_PX
        val bounds = action.visibleBounds
        assertRectOnScreen(bounds)
        assertTrue("$label touch width ${bounds.width()}px was below 48dp ($minimumPixels px)", bounds.width() >= minimumPixels)
        assertTrue("$label touch height ${bounds.height()}px was below 48dp ($minimumPixels px)", bounds.height() >= minimumPixels)
    }

    fun assertRectOnScreen(rect: Rect) {
        assertTrue("Bounds were empty: $rect", !rect.isEmpty)
        assertTrue("Bounds left/top were off screen: $rect", rect.left >= 0 && rect.top >= 0)
        assertTrue(
            "Bounds right/bottom were off screen: $rect display=${ui.device.displayWidth}x${ui.device.displayHeight}",
            rect.right <= ui.device.displayWidth && rect.bottom <= ui.device.displayHeight,
        )
    }

    override fun close() {
        WindowInfoTracker.reset()
    }

    private fun assertDisplayConfigurationConverges(cell: DisplayMatrixCell) {
        val deadline = SystemClock.uptimeMillis() + CONTROL_TIMEOUT_MILLIS
        var observed: DisplayConfigurationSnapshot? = null
        while (SystemClock.uptimeMillis() < deadline) {
            val current = AtomicReference<DisplayConfigurationSnapshot?>()
            activity.onActivity { running ->
                val insets = running.window.decorView.rootWindowInsets?.getInsetsIgnoringVisibility(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
                ) ?: return@onActivity
                val configuration = running.resources.configuration
                val density = running.resources.displayMetrics.density
                val includesInsets = Build.VERSION.SDK_INT >= 35 && running.applicationInfo.targetSdkVersion >= 35
                val excludedWidth = if (includesInsets) 0 else ((insets.left + insets.right) / density + 0.5f).toInt()
                val excludedHeight = if (includesInsets) 0 else ((insets.top + insets.bottom) / density + 0.5f).toInt()
                current.set(DisplayConfigurationSnapshot(configuration.orientation, configuration.densityDpi,
                    configuration.screenWidthDp, configuration.screenHeightDp,
                    cell.expectedWidthDp - excludedWidth, cell.expectedHeightDp - excludedHeight))
            }
            observed = current.get() ?: observed
            if (observed?.let { snapshot ->
                    snapshot.orientation == cell.orientation && snapshot.densityDpi == cell.densityDpi &&
                        kotlin.math.abs(snapshot.widthDp - snapshot.expectedWidthDp) <= CONFIGURATION_DIMENSION_TOLERANCE_DP &&
                        kotlin.math.abs(snapshot.heightDp - snapshot.expectedHeightDp) <= CONFIGURATION_HEIGHT_TOLERANCE_DP
                } == true
            ) break
            SystemClock.sleep(CONFIGURATION_POLL_INTERVAL_MILLIS)
        }
        val snapshot = observed ?: throw AssertionError("${cell.label}: configuration and stable insets never became observable")
        assertEquals("${cell.label}: wrong Configuration.orientation", cell.orientation, snapshot.orientation)
        assertEquals("${cell.label}: wrong Configuration.densityDpi", cell.densityDpi, snapshot.densityDpi)
        assertTrue("${cell.label}: expected width ${snapshot.expectedWidthDp}, observed ${snapshot.widthDp}",
            kotlin.math.abs(snapshot.widthDp - snapshot.expectedWidthDp) <= CONFIGURATION_DIMENSION_TOLERANCE_DP)
        assertTrue("${cell.label}: expected height ${snapshot.expectedHeightDp}, observed ${snapshot.heightDp}",
            kotlin.math.abs(snapshot.heightDp - snapshot.expectedHeightDp) <= CONFIGURATION_HEIGHT_TOLERANCE_DP)
    }

    private fun reachablePermissionAction() = ui.findWithScrolling(PERMISSION_ACTION)?.let(ui::clickableAncestor)
        ?: throw AssertionError("Permission action '$PERMISSION_ACTION' was not reachable")
}

private class TestSeparatingFoldingFeature(
    private val featureBounds: Rect,
    private val featureOrientation: FoldingFeature.Orientation,
) : FoldingFeature {
    override val bounds: Rect get() = Rect(featureBounds)
    override val isSeparating: Boolean get() = true
    override val occlusionType: FoldingFeature.OcclusionType get() = FoldingFeature.OcclusionType.FULL
    override val orientation: FoldingFeature.Orientation get() = featureOrientation
    override val state: FoldingFeature.State get() = FoldingFeature.State.FLAT
}
