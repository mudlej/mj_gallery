package com.mudlej.mjgallery

import android.content.res.Configuration
import android.graphics.Rect
import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.window.layout.FoldingFeature
import com.mudlej.mjgallery.design.MjSizes
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledAdaptiveGeometryControlTest {
    private lateinit var fixture: InstalledShellScenarioFixture
    private lateinit var adaptive: InstalledAdaptiveFixture
    private val ui get() = fixture.ui
    private val shell get() = fixture.shell
    private val activity get() = fixture.activity

    @Before
    fun launchInstalledShell() {
        fixture = InstalledShellScenarioFixture.launch()
        adaptive = InstalledAdaptiveFixture(shell)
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
    fun compactExpandedInsetsLocaleFontAndDisplayMatrixHasUnclippedBottomNavigation() {
        fixture.assumeNoInheritedMediaAccess()
        val compactPortrait = DisplayMatrixCell("compact portrait", Configuration.ORIENTATION_PORTRAIT, 160, 320, 640)
        val compactLandscape = DisplayMatrixCell("compact landscape", Configuration.ORIENTATION_LANDSCAPE, 160, 700, 480)
        val expandedPortrait = DisplayMatrixCell("expanded portrait", Configuration.ORIENTATION_PORTRAIT, 160, 900, 1_200)
        val expandedLandscape = DisplayMatrixCell("expanded landscape", Configuration.ORIENTATION_LANDSCAPE, 160, 1_000, 700)
        val denseCompactPortrait = DisplayMatrixCell("compact portrait at 240 dpi",
            Configuration.ORIENTATION_PORTRAIT, 240, 320, 600)
        fixture.deviceState.setZeroAnimations()
        ANIMATION_KEYS.forEach { key -> assertEquals("0", ui.setting("global", key).removeSuffix(".0")) }
        adaptive.applyDisplayMatrixCell(compactPortrait)
        listOf(ENGLISH_CONTROL, ARABIC_CONTROL).forEach { language ->
            ui.putSetting("system", "font_scale", "1.0")
            activity.recreate()
            selectMatrixLanguage(language)
            listOf(1.0f, 1.3f, 2.0f).forEach { scale ->
                ui.putSetting("system", "font_scale", scale.toString())
                activity.recreate()
                adaptive.assertConfiguration(scale, expanded = false, language.roots)
                adaptive.assertNavigationInsideSafeDrawing(language.roots, language.navigationDescription)
                adaptive.assertRowPattern(listOf(3, 2), language.roots)
            }
            val layoutDirection = AtomicReference<Int>()
            activity.onActivity { layoutDirection.set(it.resources.configuration.layoutDirection) }
            assertEquals(language.layoutDirection, layoutDirection.get())
        }
        adaptive.applyDisplayMatrixCell(compactLandscape)
        listOf(ENGLISH_CONTROL, ARABIC_CONTROL).forEach { language ->
            ui.putSetting("system", "font_scale", "1.0")
            activity.recreate()
            selectMatrixLanguage(language)
            listOf(1.0f, 1.3f, 2.0f).forEach { scale ->
                ui.putSetting("system", "font_scale", scale.toString())
                activity.recreate()
                adaptive.assertConfiguration(scale, expanded = false, language.roots)
                adaptive.assertNavigationInsideSafeDrawing(language.roots, language.navigationDescription)
                adaptive.assertRowPattern(if (scale >= 1.8f) listOf(3, 2) else listOf(5), language.roots)
                InstalledAccessibilityFixture(shell).assertSpatialTraversal(
                    language.roots,
                    when {
                        scale >= 1.8f -> KeyEvent.KEYCODE_TAB
                        language.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL -> KeyEvent.KEYCODE_DPAD_LEFT
                        else -> KeyEvent.KEYCODE_DPAD_RIGHT
                    },
                )
            }
        }
        ui.putSetting("system", "font_scale", "1.0")
        selectMatrixLanguage(ENGLISH_CONTROL)
        adaptive.applyDisplayMatrixCell(expandedPortrait)
        adaptive.assertConfiguration(1.0f, expanded = true)
        adaptive.assertNavigationInsideSafeDrawing()
        adaptive.assertRowPattern(listOf(5))
        adaptive.applyDisplayMatrixCell(expandedLandscape)
        adaptive.assertConfiguration(1.0f, expanded = true)
        adaptive.assertNavigationInsideSafeDrawing()
        adaptive.assertRowPattern(listOf(5))
        shell.openAppearanceSettings()
        listOf("Light", "Dark").forEach { theme ->
            shell.selectSetting(theme)
            listOf("Dynamic", "Violet").forEach { palette ->
                shell.selectSetting(palette)
                ui.waitUntilSelected(theme)
                ui.waitUntilSelected(palette)
            }
        }
        ui.device.pressBack()
        ui.waitForText("Settings")
        ui.device.pressBack()
        ui.waitForRootNavigation()
        adaptive.applyDisplayMatrixCell(denseCompactPortrait)
        adaptive.assertConfiguration(1.0f, expanded = false)
        adaptive.assertNavigationInsideSafeDrawing()
        adaptive.assertRowPattern(listOf(3, 2))
        adaptive.applyDisplayMatrixCell(expandedLandscape)
        selectMatrixLanguage(ARABIC_CONTROL)
        adaptive.assertNavigationInsideSafeDrawing(ARABIC_ROOTS, "الوجهات الرئيسية")
        adaptive.assertRowPattern(listOf(5), ARABIC_ROOTS)
    }

    @Test
    fun floatingStripUsesCompactPhoneHeightAndExpandedWidthCap() {
        fixture.deviceState.setZeroAnimations()
        ui.putSetting("system", "font_scale", "1.0")
        shell.normalizeEnglish()
        adaptive.applyDisplayMatrixCell(DisplayMatrixCell("Telegram-sized phone strip",
            Configuration.ORIENTATION_PORTRAIT, 160, 392, 800))
        val phone = ui.navigationBounds()
        assertTrue("Phone strip width was ${phone.width()}px instead of 360dp (the 392dp width less 16dp margins)",
            kotlin.math.abs(phone.width() - 360) <= 2)
        val phoneHeight = expectedStripHeightPx(phone)
        assertTrue("Phone strip height was ${phone.height()}px instead of ${phoneHeight}dp",
            kotlin.math.abs(phone.height() - phoneHeight) <= 2)
        adaptive.applyDisplayMatrixCell(DisplayMatrixCell("capped expanded strip",
            Configuration.ORIENTATION_LANDSCAPE, 160, 1_000, 700))
        val expanded = ui.navigationBounds()
        assertTrue("Expanded strip width was ${expanded.width()}px instead of the 420dp cap",
            kotlin.math.abs(expanded.width() - 420) <= 2)
        val expandedHeight = expectedStripHeightPx(expanded)
        assertTrue("Expanded strip height was ${expanded.height()}px instead of ${expandedHeight}dp",
            kotlin.math.abs(expanded.height() - expandedHeight) <= 2)
    }

    @Test
    fun separatingHingesKeepRootNavigationInSafeGeometry() {
        fixture.assumeNoInheritedMediaAccess()
        ui.shell("wm density 160")
        ui.shell("wm size 1000x700")
        ui.device.setOrientationLandscape()
        ui.putSetting("system", "font_scale", "1.0")
        activity.relaunchThroughConfigurationChange(ui)
        val displayWidth = ui.device.displayWidth
        val displayHeight = ui.device.displayHeight
        ui.clickSelectableText("Timeline")
        ui.waitForText(PERMISSION_TITLE)
        val vertical = Rect(displayWidth * 48 / 100, 0, displayWidth * 52 / 100, displayHeight)
        adaptive.injectSeparatingHinge(vertical, FoldingFeature.Orientation.VERTICAL)
        activity.relaunchThroughConfigurationChange(ui)
        val verticalNav = ui.navigationBounds()
        val verticalHeader = ui.waitForNonSelectableTitle("Timeline").visibleBounds
        val verticalBody = adaptive.permissionBodyBounds()
        assertTrue("Vertical fold did not place the root header in the logical-start region", verticalHeader.right <= vertical.left)
        assertTrue("Vertical fold did not keep the complete root body in one safe pane: body=$verticalBody hinge=$vertical",
            verticalBody.all { it.right <= vertical.left } || verticalBody.all { it.left >= vertical.right })
        val verticalSettings = ui.waitForSettingsAction().visibleBounds
        assertTrue("Settings affordance left the logical-start pane: settings=$verticalSettings hinge=$vertical",
            verticalSettings.right <= vertical.left)
        assertTrue("Root navigation crossed the vertical hinge: nav=$verticalNav hinge=$vertical",
            verticalNav.right <= vertical.left || verticalNav.left >= vertical.right)
        adaptive.assertNoRootOrNavigationActionIntersects(vertical)
        adaptive.assertNavigationInsideSafeDrawing()
        val horizontal = Rect(0, displayHeight * 42 / 100, displayWidth, displayHeight * 48 / 100)
        adaptive.injectSeparatingHinge(horizontal, FoldingFeature.Orientation.HORIZONTAL)
        activity.relaunchThroughConfigurationChange(ui)
        val horizontalNav = ui.navigationBounds()
        val horizontalHeader = ui.waitForNonSelectableTitle("Timeline").visibleBounds
        val horizontalBody = adaptive.permissionBodyBounds()
        assertTrue("Horizontal fold did not place the root header in the upper content band",
            horizontalHeader.bottom <= horizontal.top)
        assertTrue(
            "Horizontal fold did not keep the complete root body in one safe band clear of the strip: " +
                "body=$horizontalBody hinge=$horizontal nav=$horizontalNav",
            horizontalBody.all { it.bottom <= horizontal.top } ||
                horizontalBody.all { it.top >= horizontal.bottom && it.bottom <= horizontalNav.top },
        )
        assertTrue("Root navigation did not stay wholly in the safe lower pane: nav=$horizontalNav hinge=$horizontal",
            horizontalNav.top >= horizontal.bottom)
        val horizontalSettings = ui.waitForSettingsAction().visibleBounds
        assertTrue("Settings affordance left the upper root-header region: settings=$horizontalSettings hinge=$horizontal",
            horizontalSettings.bottom <= horizontal.top)
        adaptive.assertNoRootOrNavigationActionIntersects(horizontal)
        adaptive.assertNavigationInsideSafeDrawing()
    }

    private fun expectedStripHeightPx(navigation: Rect): Int {
        val label = ui.device.findObjects(By.text("Timeline")).map { it.visibleBounds }.first(navigation::contains)
        val item = maxOf(MjSizes.minimumTouchTarget.value, MjSizes.navigationItemVerticalPadding.value * 2 +
            MjSizes.navigationIcon.value + MjSizes.navigationLabelGap.value + label.height())
        return (MjSizes.navigationVerticalPadding.value * 2 + item).roundToInt()
    }

    private fun selectMatrixLanguage(control: LanguageControl) {
        fixture.deviceState.setExternalAppLocales(
            if (control.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL) "ar" else "en",
        )
        activity.awaitResumed()
        activity.recreate()
        ui.waitForRootNavigation(control.navigationDescription)
        control.roots.forEach(ui::waitForText)
    }
}
