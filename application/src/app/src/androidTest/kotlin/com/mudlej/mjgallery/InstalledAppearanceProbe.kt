package com.mudlej.mjgallery

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Point
import android.graphics.Rect
import android.os.SystemClock
import android.view.WindowInsets
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.test.uiautomator.By
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

internal class InstalledAppearanceProbe(
    private val shell: InstalledShellFixture,
    private val adaptive: InstalledAdaptiveFixture,
) {
    private val ui = shell.ui
    private val activity = shell.activity

    fun assertInstalledShellActionGeometryAndContrast(appearanceState: String) {
        val actions = linkedMapOf<String, androidx.test.uiautomator.UiObject2>()
        ROOTS.forEach { root -> actions[root] = ui.selectableNode(root) }
        actions["Settings"] = ui.waitForSettingsAction()
        assertEquals(
            "Shell actions were merged into non-independent semantic bounds in $appearanceState",
            actions.size,
            actions.values.map { it.visibleBounds }.distinct().size,
        )
        actions.entries.toList().forEachIndexed { index, first ->
            actions.entries.drop(index + 1).forEach { second ->
                assertFalse(
                    "${first.key} and ${second.key} had overlapping activation bounds in $appearanceState",
                    Rect.intersects(first.value.visibleBounds, second.value.visibleBounds),
                )
            }
        }
        actions.forEach { (label, action) ->
            assertTrue("$label was neither independently clickable nor selected in $appearanceState",
                action.isClickable || action.isSelected)
            assertTrue("$label was disabled in $appearanceState", action.isEnabled)
            assertTrue("$label did not expose focus semantics in $appearanceState", action.isFocusable)
            adaptive.assertTouchTarget("$label in $appearanceState", action)
        }
        ui.device.waitForIdle()
        val screenshot = ui.automation.takeScreenshot()
            ?: throw AssertionError("Platform screenshot capture failed for $appearanceState")
        try {
            actions.forEach { (label, action) ->
                val renderedNodes = if (label == "Settings") ui.device.findObjects(By.desc("Settings"))
                    else ui.device.findObjects(By.text(label))
                val renderedBounds = renderedNodes.firstOrNull { action.visibleBounds.contains(it.visibleBounds) }?.visibleBounds
                    ?: throw AssertionError("$label had no independently rendered icon or label in $appearanceState")
                assertRenderedContrast(label, appearanceState, renderedBounds, screenshot)
            }
        } finally {
            screenshot.recycle()
        }
    }

    fun selectAppearance(theme: String, palette: String) {
        shell.openAppearanceSettings()
        shell.selectSetting(theme)
        shell.selectSetting(palette)
        ui.device.pressBack()
        ui.waitForText("Settings")
        ui.device.pressBack()
        ui.waitForRootNavigation()
        ui.clickSelectableText("Timeline")
        ui.waitForNonSelectableTitle("Timeline")
    }

    fun currentNightMode(): String {
        val current = ui.shell("cmd uimode night").lowercase(Locale.ROOT)
        return when {
            "yes" in current -> "yes"
            "no" in current -> "no"
            else -> "auto"
        }
    }

    fun setNightMode(mode: String) {
        val changed = currentNightMode() != mode
        val before = activity.currentActivity()
        ui.shell("cmd uimode night $mode")
        if (changed) activity.awaitRelaunchFrom(before) else activity.awaitResumed()
        repeat(20) {
            if (ui.device.findObject(By.desc("Main destinations")) != null ||
                ui.device.findObject(By.desc("الوجهات الرئيسية")) != null
            ) return
            SystemClock.sleep(100)
        }
        ui.device.pressBack()
        ui.waitForAnyRootNavigation()
    }

    fun dynamicAppearanceRoles(dark: Boolean): AppearanceRoleColors {
        val result = AtomicReference<AppearanceRoleColors>()
        activity.onActivity { running ->
            val scheme = if (dark) dynamicDarkColorScheme(running) else dynamicLightColorScheme(running)
            result.set(navigationRoleColors(scheme.primary.toArgb(), scheme.surfaceContainerLowest.toArgb(),
                scheme.surfaceContainerHigh.toArgb(), scheme.surface.toArgb(), dark))
        }
        return result.get()
    }

    fun namedAppearanceRoles(palette: String, dark: Boolean): AppearanceRoleColors =
        NAMED_APPEARANCE_ROLES.getValue("$palette/${if (dark) "Dark" else "Light"}")

    fun captureAndAssertAppearance(state: String, expected: AppearanceRoleColors): AppearancePixels {
        val captured = captureAppearancePixels(state, expected.navigation, expected.surface)
        assertColorNear("$state status bar", expected.surface, captured.statusBar, APP_BAR_COLOR_TOLERANCE)
        assertColorNear("$state app bar", expected.surface, captured.appBar, APP_BAR_COLOR_TOLERANCE)
        assertColorNear("$state navigation", expected.navigation, captured.navigation, ROLE_COLOR_TOLERANCE)
        assertColorNear("$state status/app bar match", captured.appBar, captured.statusBar, CHROME_MATCH_TOLERANCE)
        assertColorNear("$state selected indicator", expected.selectedIndicator, captured.selectedIndicator, ROLE_COLOR_TOLERANCE)
        return captured
    }

    fun captureRootItemBackground(label: String): Int {
        val probe = rootItemIndicatorProbe(ui.selectableNode(label).visibleBounds)
        ui.device.waitForIdle()
        val screenshot = ui.automation.takeScreenshot()
            ?: throw AssertionError("Platform screenshot capture failed for $label")
        return try {
            averageInteriorColor(screenshot, probe)
        } finally {
            screenshot.recycle()
        }
    }

    fun captureRootItemPixels(bounds: Rect): IntArray {
        val clipped = Rect(
            bounds.left.coerceIn(0, ui.device.displayWidth),
            bounds.top.coerceIn(0, ui.device.displayHeight),
            bounds.right.coerceIn(0, ui.device.displayWidth),
            bounds.bottom.coerceIn(0, ui.device.displayHeight),
        )
        val screenshot = ui.automation.takeScreenshot()
            ?: throw AssertionError("Platform screenshot capture failed for animated root item")
        return try {
            IntArray(clipped.width() * clipped.height()).also { pixels ->
                screenshot.getPixels(pixels, 0, clipped.width(), clipped.left, clipped.top, clipped.width(), clipped.height())
            }
        } finally {
            screenshot.recycle()
        }
    }

    fun changedPixelCount(first: IntArray, second: IntArray): Int {
        assertEquals("Animated root-item captures changed size", first.size, second.size)
        return first.indices.count { maximumChannelDelta(first[it], second[it]) > ANIMATED_PIXEL_DELTA }
    }

    fun settingsGeometry(anchors: List<String>): Map<String, Rect>? {
        repeat(5) {
            val snapshot = runCatching {
                anchors.associateWith { label -> Rect(requireNotNull(ui.device.findObject(By.text(label))).visibleBounds) }
            }.getOrNull()
            if (snapshot != null) return snapshot
            SystemClock.sleep(10)
        }
        return null
    }

    fun assertRenderedContrast(label: String, appearanceState: String, bounds: Rect, screenshot: Bitmap) {
        val clipped = Rect(
            bounds.left.coerceIn(0, screenshot.width),
            bounds.top.coerceIn(0, screenshot.height),
            bounds.right.coerceIn(0, screenshot.width),
            bounds.bottom.coerceIn(0, screenshot.height),
        )
        assertTrue("No rendered pixels were available for $label in $appearanceState", !clipped.isEmpty)
        val pixels = IntArray(clipped.width() * clipped.height())
        screenshot.getPixels(pixels, 0, clipped.width(), clipped.left, clipped.top, clipped.width(), clipped.height())
        val buckets = mutableMapOf<Int, RenderedColorBucket>()
        pixels.forEach { color ->
            val key = (Color.red(color) shr 4 shl 8) or (Color.green(color) shr 4 shl 4) or (Color.blue(color) shr 4)
            buckets.getOrPut(key, ::RenderedColorBucket).add(color)
        }
        val background = buckets.maxByOrNull { it.value.count }?.value
            ?: throw AssertionError("No background color was rendered for $label in $appearanceState")
        val minimumForegroundPixels = maxOf(MIN_RENDERED_FOREGROUND_PIXELS, pixels.size / 200)
        val foreground = buckets.values.asSequence().filter { it !== background && it.count >= minimumForegroundPixels }
            .maxByOrNull { contrastRatio(background.averageColor(), it.averageColor()) }
            ?: throw AssertionError("$label in $appearanceState did not render a stable foreground over its background")
        val contrast = contrastRatio(background.averageColor(), foreground.averageColor())
        assertTrue("$label rendered contrast $contrast:1 below $MIN_RENDERED_CONTRAST:1 in $appearanceState",
            contrast >= MIN_RENDERED_CONTRAST)
    }

    fun assertColorNear(message: String, expected: Int, actual: Int, tolerance: Int) {
        assertTrue(
            "$message: expected=${colorHex(expected)} actual=${colorHex(actual)} tolerance=$tolerance",
            maximumChannelDelta(expected, actual) <= tolerance,
        )
    }

    fun averageInteriorColor(bitmap: Bitmap, center: Point): Int {
        val left = (center.x - APPEARANCE_PROBE_RADIUS_PX).coerceIn(0, bitmap.width - 1)
        val right = (center.x + APPEARANCE_PROBE_RADIUS_PX).coerceIn(left, bitmap.width - 1)
        val top = (center.y - APPEARANCE_PROBE_RADIUS_PX).coerceIn(0, bitmap.height - 1)
        val bottom = (center.y + APPEARANCE_PROBE_RADIUS_PX).coerceIn(top, bitmap.height - 1)
        var red = 0
        var green = 0
        var blue = 0
        var count = 0
        for (y in top..bottom) for (x in left..right) {
            val color = bitmap.getPixel(x, y)
            red += Color.red(color)
            green += Color.green(color)
            blue += Color.blue(color)
            count += 1
        }
        return Color.rgb(red / count, green / count, blue / count)
    }

    private fun captureAppearancePixels(state: String, expectedNavigationColor: Int, expectedTopChromeColor: Int): AppearancePixels {
        val navigationBounds = ui.navigationBounds()
        val titleBounds = ui.waitForNonSelectableTitle("Timeline").visibleBounds
        val selectedBounds = ui.selectableNode("Timeline").visibleBounds
        val geometry = AppearanceGeometry(Rect(navigationBounds), ROOTS.associateWith { Rect(ui.selectableNode(it).visibleBounds) })
        val statusBarInset = AtomicReference<Int>()
        activity.onActivity { running ->
            statusBarInset.set(running.window.decorView.rootWindowInsets?.getInsets(WindowInsets.Type.statusBars())?.top ?: 0)
        }
        assertTrue("Status-bar inset was too small for a stable pixel probe: ${statusBarInset.get()}px",
            statusBarInset.get() > APPEARANCE_PROBE_RADIUS_PX * 2)
        val navigationProbe = Point(navigationBounds.centerX(), navigationBounds.top + APPEARANCE_PROBE_INSET_PX)
        val statusBarProbe = Point(ui.device.displayWidth / 2, statusBarInset.get() / 2)
        val appBarProbe = Point(ui.device.displayWidth / 2, titleBounds.centerY())
        val indicatorProbe = rootItemIndicatorProbe(selectedBounds)
        var last: AppearancePixels? = null
        repeat(APPEARANCE_CAPTURE_ATTEMPTS) {
            ui.device.waitForIdle()
            val screenshot = ui.automation.takeScreenshot() ?: throw AssertionError("Platform screenshot capture failed for $state")
            val captured = try {
                AppearancePixels(averageInteriorColor(screenshot, navigationProbe), averageInteriorColor(screenshot, statusBarProbe),
                    averageInteriorColor(screenshot, appBarProbe), averageInteriorColor(screenshot, indicatorProbe), geometry)
            } finally {
                screenshot.recycle()
            }
            last = captured
            val topSettled = maximumChannelDelta(captured.statusBar, expectedTopChromeColor) <= APP_BAR_COLOR_TOLERANCE &&
                maximumChannelDelta(captured.appBar, expectedTopChromeColor) <= APP_BAR_COLOR_TOLERANCE &&
                maximumChannelDelta(captured.statusBar, captured.appBar) <= CHROME_MATCH_TOLERANCE
            if (topSettled && maximumChannelDelta(captured.navigation, expectedNavigationColor) <= ROLE_COLOR_TOLERANCE) return captured
            SystemClock.sleep(APPEARANCE_CAPTURE_INTERVAL_MILLIS)
        }
        throw AssertionError("$state never rendered expected chrome pixels; top expected=${colorHex(expectedTopChromeColor)} " +
            "status=${colorHex(last?.statusBar ?: Color.TRANSPARENT)} appBar=${colorHex(last?.appBar ?: Color.TRANSPARENT)} " +
            "navigation expected=${colorHex(expectedNavigationColor)} actual=${colorHex(last?.navigation ?: Color.TRANSPARENT)}")
    }

    private fun rootItemIndicatorProbe(bounds: Rect): Point {
        val density = AtomicReference<Float>()
        activity.onActivity { density.set(it.resources.displayMetrics.density) }
        val horizontalOffset = (20f * density.get()).toInt()
        return Point((bounds.centerX() + horizontalOffset).coerceAtMost(bounds.right - 2), bounds.top + bounds.height() * 2 / 5)
    }

    private fun maximumChannelDelta(first: Int, second: Int): Int = maxOf(
        kotlin.math.abs(Color.red(first) - Color.red(second)),
        kotlin.math.abs(Color.green(first) - Color.green(second)),
        kotlin.math.abs(Color.blue(first) - Color.blue(second)),
    )

    private fun colorHex(color: Int): String = String.format(Locale.ROOT, "#%08X", color.toLong() and 0xffff_ffffL)

    private fun contrastRatio(first: Int, second: Int): Double {
        val firstLuminance = relativeLuminance(first)
        val secondLuminance = relativeLuminance(second)
        return (maxOf(firstLuminance, secondLuminance) + 0.05) / (minOf(firstLuminance, secondLuminance) + 0.05)
    }

    private fun relativeLuminance(color: Int): Double {
        fun channel(value: Int): Double {
            val normalized = value / 255.0
            return if (normalized <= 0.04045) normalized / 12.92 else Math.pow((normalized + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(Color.red(color)) + 0.7152 * channel(Color.green(color)) +
            0.0722 * channel(Color.blue(color))
    }
}
