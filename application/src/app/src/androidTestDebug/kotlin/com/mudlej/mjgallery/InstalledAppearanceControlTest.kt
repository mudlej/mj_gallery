package com.mudlej.mjgallery

import android.graphics.Point
import android.graphics.Rect
import android.os.SystemClock
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import java.util.Locale
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledAppearanceControlTest {
    private lateinit var fixture: InstalledShellScenarioFixture
    private lateinit var adaptive: InstalledAdaptiveFixture
    private lateinit var probe: InstalledAppearanceProbe
    private val ui get() = fixture.ui
    private val shell get() = fixture.shell

    @Before
    fun launchInstalledShell() {
        fixture = InstalledShellScenarioFixture.launch()
        adaptive = InstalledAdaptiveFixture(shell)
        probe = InstalledAppearanceProbe(shell, adaptive)
    }

    @After
    fun restoreInstalledShell() {
        if (::adaptive.isInitialized && ::fixture.isInitialized) {
            closeInstalledFixtures("WindowInfoTracker override" to adaptive, "installed shell" to fixture)
        } else if (::fixture.isInitialized) {
            fixture.close()
        }
    }

    @Test
    fun installedShellActionsMeetTouchContrastAndIndependentActivationContract() {
        fixture.deviceState.setZeroAnimations()
        ui.putSetting("system", "font_scale", "1.0")
        ui.shell("wm density 160")
        ui.shell("wm size 1000x700")
        ui.device.setOrientationLandscape()
        fixture.activity.recreate()
        shell.normalizeEnglish()
        listOf("Theme: System", "Light", "Dark").forEach { theme ->
            ALL_PALETTE_LABELS.forEach { palette ->
                shell.openAppearanceSettings()
                shell.selectSetting(theme)
                shell.selectSetting(palette)
                ui.waitUntilSelected(if (theme == "Theme: System") "System" else theme)
                ui.waitUntilSelected(palette)
                ui.device.pressBack()
                ui.waitForText("Settings")
                ui.device.pressBack()
                ui.waitForRootNavigation()
                val state = "$theme/$palette"
                probe.assertInstalledShellActionGeometryAndContrast(state)
                ROOTS.forEach { root ->
                    ui.clickSelectableText(root)
                    ui.waitUntilSelected(root)
                }
                ui.waitForSettingsAction().click()
                ui.waitForText("Settings")
            }
        }
    }

    @Test
    fun installedAppearancePixelsProveSystemDynamicAndNamedStaticSchemes() {
        fixture.deviceState.setZeroAnimations()
        ui.putSetting("system", "font_scale", "1.0")
        ui.shell("wm density 160")
        ui.shell("wm size 1000x700")
        ui.device.setOrientationLandscape()
        fixture.activity.relaunchThroughConfigurationChange(ui)
        shell.normalizeEnglish()
        val originalNightMode = probe.currentNightMode()
        var baselineGeometry: AppearanceGeometry? = null
        try {
            probe.setNightMode("no")
            probe.selectAppearance("Theme: System", "Dynamic")
            val dynamicLight = probe.dynamicAppearanceRoles(dark = false)
            val systemLight = probe.captureAndAssertAppearance("System/Dynamic light", dynamicLight)
            baselineGeometry = systemLight.geometry
            probe.setNightMode("yes")
            val dynamicDark = probe.dynamicAppearanceRoles(dark = true)
            val systemDark = probe.captureAndAssertAppearance("System/Dynamic dark", dynamicDark)
            assertEquals("System night mode changed shell geometry", baselineGeometry, systemDark.geometry)
            probe.selectAppearance("Light", "Dynamic")
            val explicitLight = probe.captureAndAssertAppearance("explicit Light under device dark", dynamicLight)
            assertEquals("Explicit Light changed shell geometry", baselineGeometry, explicitLight.geometry)
            probe.setNightMode("no")
            probe.selectAppearance("Dark", "Dynamic")
            val explicitDark = probe.captureAndAssertAppearance("explicit Dark under device light", dynamicDark)
            assertEquals("Explicit Dark changed shell geometry", baselineGeometry, explicitDark.geometry)
            mapOf("Light" to false, "Dark" to true).forEach { (theme, dark) ->
                val fingerprints = mutableSetOf<Triple<Int, Int, Int>>()
                NAMED_PALETTE_LABELS.forEach { palette ->
                    probe.selectAppearance(theme, palette)
                    val captured = probe.captureAndAssertAppearance("$theme/$palette",
                        probe.namedAppearanceRoles(palette, dark))
                    assertEquals("$theme/$palette changed shell geometry", baselineGeometry, captured.geometry)
                    fingerprints += Triple(captured.appBar, captured.navigation, captured.selectedIndicator)
                }
                assertEquals("$theme named palettes were not visually distinct", 11, fingerprints.size)
            }
        } finally {
            probe.setNightMode(originalNightMode)
        }
    }

    @Test
    fun diagnosticsTextAndStandardTopAppBarFollowLightAndDarkTheme() {
        fixture.deviceState.setZeroAnimations()
        ui.putSetting("system", "font_scale", "1.0")
        fixture.activity.recreate()
        shell.normalizeEnglish()
        probe.selectAppearance("Light", "Violet")
        shell.openTroubleshooting()
        val lightFact = ui.waitForText("Technical details").visibleBounds
        val lightTitle = ui.waitForNonSelectableTitle("Troubleshooting").visibleBounds
        val lightScreenshot = ui.automation.takeScreenshot()
            ?: throw AssertionError("Platform screenshot capture failed for light Troubleshooting")
        try {
            probe.assertRenderedContrast("Technical details", "Light/Violet Troubleshooting", lightFact, lightScreenshot)
            probe.assertColorNear("Standard light top app bar",
                probe.namedAppearanceRoles("Violet", false).surface,
                probe.averageInteriorColor(lightScreenshot, Point(ui.device.displayWidth * 3 / 4, lightTitle.centerY())),
                APP_BAR_COLOR_TOLERANCE)
        } finally {
            lightScreenshot.recycle()
        }
        ui.device.pressBack()
        ui.waitForText("MJ Gallery (Debug)")
        ui.device.pressBack()
        ui.waitForText("Settings")
        shell.openAppearanceFromSettingsHub()
        shell.selectSetting("Dark")
        ui.device.pressBack()
        ui.waitForText("Settings")
        shell.openTroubleshootingFromSettingsHub()
        val darkFact = ui.waitForText("Technical details").visibleBounds
        val darkTitle = ui.waitForNonSelectableTitle("Troubleshooting").visibleBounds
        val darkScreenshot = ui.automation.takeScreenshot()
            ?: throw AssertionError("Platform screenshot capture failed for dark Troubleshooting")
        try {
            probe.assertRenderedContrast("Technical details", "Dark/Violet Troubleshooting", darkFact, darkScreenshot)
            probe.assertColorNear("Standard dark top app bar",
                probe.namedAppearanceRoles("Violet", true).surface,
                probe.averageInteriorColor(darkScreenshot, Point(ui.device.displayWidth * 3 / 4, darkTitle.centerY())),
                APP_BAR_COLOR_TOLERANCE)
        } finally {
            darkScreenshot.recycle()
        }
    }

    @Test
    fun settingsExposeThemeAndPaletteChoicesWithoutRemovedEffectsInEnglishAndArabic() {
        shell.normalizeEnglish()
        shell.assertFinalAppearanceSettings(listOf("System", "Light", "Dark"), ALL_PALETTE_LABELS,
            REMOVED_APPEARANCE_LABELS_ENGLISH)
        shell.selectLanguage(ARABIC_CONTROL)
        shell.assertFinalAppearanceSettings(listOf("النظام", "فاتح", "داكن"), ALL_PALETTE_LABELS_ARABIC,
            REMOVED_APPEARANCE_LABELS_ARABIC)
    }

    @Test
    fun themeAndPaletteUpdatesDoNotMoveSettingsContent() {
        fixture.deviceState.setZeroAnimations()
        ui.putSetting("system", "font_scale", "1.0")
        fixture.activity.recreate()
        shell.normalizeEnglish()
        shell.openAppearanceSettings()
        val anchors = listOf("Appearance", "Theme", "Use the system, light, or dark theme.", "Color palette")
        val baseline = probe.settingsGeometry(anchors)
            ?: throw AssertionError("Settings geometry anchors were not simultaneously visible")
        fun assertStableUpdate(target: String) {
            val bounds = ui.selectableNode(target).visibleBounds
            ui.shell("input tap ${bounds.centerX()} ${bounds.centerY()}")
            val observed = buildList {
                repeat(20) {
                    probe.settingsGeometry(anchors)?.let(::add)
                    SystemClock.sleep(20)
                }
            }
            ui.waitUntilSelected(target)
            val finalGeometry = probe.settingsGeometry(anchors)
                ?: throw AssertionError("$target hid Settings geometry anchors")
            assertEquals("$target changed settled Settings geometry", baseline, finalGeometry)
            observed.forEachIndexed { index, sample ->
                assertEquals("$target moved Settings geometry at sample $index", baseline, sample)
            }
        }
        val themeTarget = if (ui.selectableNodes("Dark").any { it.isChecked || it.isSelected }) "Light" else "Dark"
        assertStableUpdate(themeTarget)
        val paletteTarget = if (ui.selectableNodes("Violet").any { it.isChecked || it.isSelected }) "Ocean" else "Violet"
        assertStableUpdate(paletteTarget)
    }

    @Test
    fun backingFromSettingsSubpageSlidesAndIsAtomicAtZeroScale() {
        fixture.deviceState.setZeroAnimations()
        shell.normalizeEnglish()
        shell.openSettings()
        ui.clickText("About")
        ui.waitForText("MJ Gallery (Debug)")
        val fullScreen = Rect(0, 0, ui.device.displayWidth, ui.device.displayHeight)
        try {
            ANIMATION_KEYS.forEach { ui.putSetting("global", it, "5") }
            SystemClock.sleep(200)
            ui.shell("input keyevent 4")
            SystemClock.sleep(150)
            val movingFrame = probe.captureRootItemPixels(fullScreen)
            ui.waitForText("Settings")
            SystemClock.sleep(1_800)
            val settledFrame = probe.captureRootItemPixels(fullScreen)
            val changedPixels = probe.changedPixelCount(movingFrame, settledFrame)
            assertTrue("Back showed no intermediate slide frame at animator scale 5 ($changedPixels changed pixels)",
                changedPixels > MAX_ATOMIC_ROUTE_CHANGED_PIXELS)
        } finally {
            fixture.deviceState.setZeroAnimations()
        }
        SystemClock.sleep(200)
        ui.clickText("About")
        ui.waitForText("MJ Gallery (Debug)")
        ui.shell("input keyevent 4")
        SystemClock.sleep(100)
        val firstFrame = probe.captureRootItemPixels(fullScreen)
        ui.waitForText("Settings")
        SystemClock.sleep(200)
        val settledFrame = probe.captureRootItemPixels(fullScreen)
        val changedPixels = probe.changedPixelCount(firstFrame, settledFrame)
        assertTrue("At zero animator scale the first Settings frame differed from its settled frame by $changedPixels pixels",
            changedPixels <= MAX_ATOMIC_ROUTE_CHANGED_PIXELS)
    }

    @Test
    fun rtlSelectionIndicatorTracksLogicalDestinationsAtPhysicalRight() {
        fixture.deviceState.setZeroAnimations()
        ui.putSetting("system", "font_scale", "1.0")
        ui.shell("wm density 160")
        ui.shell("wm size 1000x700")
        ui.device.setOrientationLandscape()
        fixture.activity.recreate()
        shell.normalizeEnglish()
        probe.selectAppearance("Light", "Violet")
        ui.clickSelectableText("Timeline")
        ui.waitUntilSelected("Timeline")
        val englishBounds = ROOTS.associateWith { ui.selectableNode(it).visibleBounds }
        assertEquals(englishBounds.values.minOf(Rect::left), englishBounds.getValue("Timeline").left)
        probe.assertColorNear("LTR Timeline indicator was not selected", probe.namedAppearanceRoles("Violet", false).selectedIndicator,
            probe.captureRootItemBackground("Timeline"), ROLE_COLOR_TOLERANCE)
        shell.selectLanguage(ARABIC_CONTROL)
        val arabicBounds = ARABIC_ROOTS.associateWith { ui.selectableNode(it).visibleBounds }
        assertEquals(arabicBounds.values.maxOf(Rect::right), arabicBounds.getValue("زمنيا").right)
        probe.assertColorNear("RTL Timeline indicator was not selected on the physical right",
            probe.namedAppearanceRoles("Violet", false).selectedIndicator, probe.captureRootItemBackground("زمنيا"), ROLE_COLOR_TOLERANCE)
        val unchangedNavigation = ui.navigationBounds("الوجهات الرئيسية")
        ui.clickSelectableText("الألبومات")
        ui.waitUntilSelected("الألبومات")
        assertEquals("RTL selection changed navigation geometry", unchangedNavigation, ui.navigationBounds("الوجهات الرئيسية"))
        probe.assertColorNear("Old RTL Timeline indicator did not clear", probe.namedAppearanceRoles("Violet", false).navigation,
            probe.captureRootItemBackground("زمنيا"), ROLE_COLOR_TOLERANCE)
        probe.assertColorNear("RTL Albums indicator did not move one physical position left",
            probe.namedAppearanceRoles("Violet", false).selectedIndicator, probe.captureRootItemBackground("الألبومات"), ROLE_COLOR_TOLERANCE)
    }

    @Test
    fun floatingNavigationIndicatorVisiblyAnimatesAtPlatformScale() {
        fixture.deviceState.setZeroAnimations()
        ui.putSetting("system", "font_scale", "1.0")
        ui.shell("wm density 160")
        ui.shell("wm size 1000x700")
        ui.device.setOrientationLandscape()
        fixture.activity.recreate()
        shell.normalizeEnglish()
        probe.selectAppearance("Light", "Violet")
        ui.clickSelectableText("Timeline")
        ui.waitUntilSelected("Timeline")
        val albumsBounds = ui.selectableNode("Albums").visibleBounds
        val baseline = probe.captureRootItemPixels(albumsBounds)
        try {
            ANIMATION_KEYS.forEach { ui.putSetting("global", it, "5") }
            SystemClock.sleep(200)
            ui.shell("input tap ${albumsBounds.centerX()} ${albumsBounds.centerY()}")
            val samples = buildList {
                repeat(10) {
                    SystemClock.sleep(60)
                    add(probe.captureRootItemPixels(albumsBounds))
                }
            }
            SystemClock.sleep(2_000)
            ui.waitUntilSelected("Albums")
            val settled = probe.captureRootItemPixels(albumsBounds)
            val settledChanged = probe.changedPixelCount(baseline, settled)
            val intermediateChanged = samples.map { probe.changedPixelCount(baseline, it) }
            assertTrue("Floating navigation selection produced no rendered change",
                settledChanged > MIN_ANIMATED_CHANGED_PIXELS)
            assertTrue("Floating navigation selection snapped without an observable intermediate frame: " +
                "samples=$intermediateChanged settled=$settledChanged",
                intermediateChanged.any { it in 1 until settledChanged })
        } finally {
            fixture.deviceState.setZeroAnimations()
        }
    }
}
