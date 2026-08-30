package com.mudlej.mjgallery

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.ActivityManager
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import android.view.View
import android.view.WindowInsets
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.ui.graphics.toArgb
import androidx.test.core.app.ActivityScenario
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.UiScrollable
import androidx.test.uiautomator.UiSelector
import androidx.test.uiautomator.Until
import androidx.window.layout.FoldingFeature
import androidx.window.layout.WindowInfoTracker
import androidx.window.layout.WindowInfoTrackerDecorator
import androidx.window.layout.WindowLayoutInfo
import com.mudlej.mjgallery.diagnostics.BackupRestoreDeviceControl
import com.mudlej.mjgallery.domain.preferences.AppLocale
import com.mudlej.mjgallery.domain.preferences.AppPreferences
import com.mudlej.mjgallery.domain.preferences.AppPalette
import com.mudlej.mjgallery.domain.preferences.PreferenceLoadState
import com.mudlej.mjgallery.domain.preferences.PreferenceStore
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import java.text.NumberFormat
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import java.util.regex.Pattern
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestName
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledStageZeroControlTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val configurator = Configurator.getInstance()
    private val originalUiAutomationFlags = configurator.uiAutomationFlags
    private val controlUiAutomationFlags: Int
        get() = if (accessibilityServiceProof) {
            originalUiAutomationFlags or
                UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES or
                AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        } else {
            originalUiAutomationFlags
        }
    private val uiAutomation: UiAutomation
        get() = instrumentation.getUiAutomation(controlUiAutomationFlags)
    private val device by lazy(LazyThreadSafetyMode.NONE) {
        configurator.setUiAutomationFlags(controlUiAutomationFlags)
        instrumentation.getUiAutomation(controlUiAutomationFlags)
        UiDevice.getInstance(instrumentation)
    }
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var originalFontScale: String
    private lateinit var originalAnimationScales: Map<String, String>
    private lateinit var originalAccelerometerRotation: String
    private lateinit var originalUserRotation: String
    private lateinit var originalAccessibilityEnabled: String
    private lateinit var originalAccessibilityServices: String
    private lateinit var originalAppLocales: String
    private lateinit var originalPreferences: AppPreferences
    private var originalSizeOverride: String? = null
    private var originalDensityOverride: String? = null
    private var originalSizeWasRead = false
    private var originalDensityWasRead = false
    private var accessibilityServiceProof = false

    @get:Rule
    val testName = TestName()

    @Before
    fun launchInstalledShell() {
        assertEquals(DEBUG_PACKAGE, instrumentation.targetContext.packageName)
        if (testName.methodName == FINISH_AND_REMOVE_TASK_METHOD) return
        if (testName.methodName in ACCESSIBILITY_SERVICE_PROOF_METHODS) {
            accessibilityServiceProof = true
            if (testName.methodName == "verifyExactAccessibilityServiceState") return
            val launcherIntent = Intent(Intent.ACTION_MAIN)
                .setClass(instrumentation.targetContext, MainActivity::class.java)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            scenario = ActivityScenario.launch(launcherIntent)
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            return
        }
        originalFontScale = setting("system", "font_scale")
        originalAnimationScales = ANIMATION_KEYS.associateWith { setting("global", it) }
        originalAccelerometerRotation = setting("system", "accelerometer_rotation")
        originalUserRotation = setting("system", "user_rotation")
        originalAccessibilityEnabled = setting("secure", "accessibility_enabled")
        originalAccessibilityServices = setting("secure", "enabled_accessibility_services")
        originalAppLocales = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            externalAppLocales()
        } else {
            ""
        }
        originalSizeOverride = Regex("""Override size: (\d+x\d+)""").find(shell("wm size"))?.groupValues?.get(1)
        originalSizeWasRead = true
        originalDensityOverride = Regex("""Override density: (\d+)""").find(shell("wm density"))?.groupValues?.get(1)
        originalDensityWasRead = true
        launchScenario()
        waitForAnyRootNavigation()

        originalPreferences = currentAppPreferences()
        normalizeEnglish()
    }

    @After
    fun restoreDeviceAndCloseActivity() {
        val failures = mutableListOf<Throwable>()
        fun restore(label: String, block: () -> Unit) {
            try {
                block()
            } catch (failure: Throwable) {
                failures += AssertionError("Failed to restore $label").apply { initCause(failure) }
            }
        }

        restore("WindowInfoTracker override") { WindowInfoTracker.reset() }
        if (accessibilityServiceProof) {
            try {
                if (::scenario.isInitialized) scenario.close()
            } finally {
                configurator.setUiAutomationFlags(originalUiAutomationFlags)
            }
            return
        }
        restore("rotation thaw") { shell("wm user-rotation free") }
        if (::originalAccelerometerRotation.isInitialized) {
            restore("accelerometer rotation") {
                putSetting("system", "accelerometer_rotation", originalAccelerometerRotation)
            }
            restore("user rotation") { putSetting("system", "user_rotation", originalUserRotation) }
        }
        if (originalSizeWasRead) {
            restore("display size") {
                shell(originalSizeOverride?.let { "wm size $it" } ?: "wm size reset")
            }
        }
        if (originalDensityWasRead) {
            restore("display density") {
                shell(originalDensityOverride?.let { "wm density $it" } ?: "wm density reset")
            }
        }
        if (::originalFontScale.isInitialized) {
            restore("font scale") { putSetting("system", "font_scale", originalFontScale) }
        }
        if (::scenario.isInitialized && ::originalPreferences.isInitialized) {
            restore("app-owned preferences and navigation") {
                if (device.currentPackageName != DEBUG_PACKAGE) launchScenario()
                recreateScenario()
                val store = preferenceStore()
                runBlocking {
                    store.updateNavigation(
                        originalPreferences.selectedRoot,
                        originalPreferences.secondaryRoutes,
                    ).onLeft { throw AssertionError("navigation restoration was rejected: $it") }
                    store.updateLocale(originalPreferences.locale)
                        .onLeft { throw AssertionError("locale restoration was rejected: $it") }
                    store.updateTheme(originalPreferences.theme)
                        .onLeft { throw AssertionError("theme restoration was rejected: $it") }
                    store.updatePalette(originalPreferences.palette)
                        .onLeft { throw AssertionError("palette restoration was rejected: $it") }
                    store.updateTimelineGridColumns(
                        TimelineGridProfile.COMPACT,
                        originalPreferences.compactTimelineGridColumns,
                    ).onLeft { throw AssertionError("compact grid restoration was rejected: $it") }
                    store.updateTimelineGridColumns(
                        TimelineGridProfile.EXPANDED,
                        originalPreferences.expandedTimelineGridColumns,
                    ).onLeft { throw AssertionError("expanded grid restoration was rejected: $it") }
                }
            }
        }
        if (::scenario.isInitialized) {
            restore("ActivityScenario") { scenario.close() }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && ::originalAppLocales.isInitialized) {
            restore("platform App Languages") {
                setExternalAppLocales(originalAppLocales)
                assertEquals(
                    "Platform App Languages restoration was not authoritative",
                    normalizedLocaleTags(originalAppLocales),
                    normalizedLocaleTags(externalAppLocales()),
                )
            }
        }
        if (::originalAnimationScales.isInitialized) {
            originalAnimationScales.forEach { (key, value) ->
                restore(key) { putSetting("global", key, value) }
            }
        }
        if (::originalAccessibilityServices.isInitialized) {
            restore("enabled accessibility services") {
                putSetting("secure", "enabled_accessibility_services", originalAccessibilityServices)
            }
            restore("accessibility enabled state") {
                putSetting("secure", "accessibility_enabled", originalAccessibilityEnabled)
            }
        }
        restore("UiAutomator automation flags") {
            configurator.setUiAutomationFlags(originalUiAutomationFlags)
        }

        if (failures.isNotEmpty()) {
            throw AssertionError(
                failures.joinToString(prefix = "Device restoration failed: ", separator = "; ") { it.message.orEmpty() },
            ).also { combined -> failures.forEach(combined::addSuppressed) }
        }
    }

    @Test
    fun rootsRenderTheirInstalledFeatureTitleAndFinalStateAndSecondaryRoutesPop() {
        ROOTS.forEach { root ->
            clickSelectableText(root)
            waitUntilSelected(root)
            assertRootSurface(root)
        }

        openSettings()
        shell(
            "input swipe ${device.displayWidth / 2} ${device.displayHeight * 3 / 4} " +
                "${device.displayWidth / 2} ${device.displayHeight / 2} 200",
        )
        device.waitForIdle()
        val aboutText = findVisible("About", TIMEOUT_MILLIS)
            ?: throw AssertionError("About did not become visible after scrolling Settings")
        val aboutCard = clickableAncestor(aboutText)
            ?: throw AssertionError("About had no actionable Settings card")
        val aboutBounds = aboutCard.visibleBounds
        shell("input tap ${aboutBounds.centerX()} ${aboutBounds.centerY()}")
        waitForNonSelectableTitle("About")
        assertNotNull("About app identity was not reachable", findWithScrolling("MJ Gallery (Debug)"))
        clickText("Open-source licenses")
        waitForText("Open-source licenses")
        assertFalse(
            "The reviewed inventory remained in a loading state",
            waitForOptionalTextToDisappear("Loading packaged license inventory"),
        )
        device.pressBack()
        waitForText("Diagnostics")
        clickText("Diagnostics")
        waitForText("Recorder health")
        clickText("Review export")
        waitForText("Review diagnostic export")
        device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        waitForText("Recorder health")
        clickText("Review export")
        waitForText("Review diagnostic export")
        assertTextsReachableInCurrentScroll(INCLUDED_EXPORT_ROWS + EXCLUDED_EXPORT_ROWS + "Create export")
        clickText("Create export")
        waitForText("Export is ready for the Android Sharesheet.", EXPORT_TIMEOUT_MILLIS)
        assertTextsReachableInCurrentScroll(listOf("Share", "Cancel"))
        clickText("Cancel")
        waitForText("Recorder health")
        device.pressBack()
        waitForText("MJ Gallery (Debug)")
        device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        waitForText("Settings")
        device.pressBack()
        waitUntilSelected("Trash")
        assertEquals(DEBUG_PACKAGE, device.currentPackageName)

        device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        waitUntilSelected("Trash")
        assertRootSurface("Trash")

        clickSelectableText("Memories")
        assertRootSurface("Memories")
        recreateScenario()
        waitUntilSelected("Memories")
        assertRootSurface("Memories")

        device.pressBack()
        assertTrue(
            "System Back at a retained root did not finish the installed activity",
            device.wait(Until.gone(By.pkg(DEBUG_PACKAGE)), TIMEOUT_MILLIS),
        )
    }

    @Test
    fun settingsHubSearchSubpagesAndGridProfilesPersistAcrossRecreation() {
        val store = preferenceStore()
        runBlocking {
            store.updateTimelineGridColumns(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.AUTOMATIC,
            ).onLeft { throw AssertionError("Could not reset compact grid: $it") }
            store.updateTimelineGridColumns(
                TimelineGridProfile.EXPANDED,
                TimelineGridColumnChoice.AUTOMATIC,
            ).onLeft { throw AssertionError("Could not reset expanded grid: $it") }
        }
        waitForGridPreferences(
            TimelineGridColumnChoice.AUTOMATIC,
            TimelineGridColumnChoice.AUTOMATIC,
        )

        openSettings()
        waitForText("Appearance")
        assertFalse(device.hasObject(By.text("App language")))
        assertFalse(device.hasObject(By.text("Timeline grid")))
        val search = waitForSettingsSearchInput()
        search.setText("Compact grid size")
        waitForText("Compact grid size")
        search.setText("folded")
        waitForText("Compact grid size")
        assertFalse(
            "Search results were mixed with landing categories",
            device.hasObject(By.text("Diagnostics")),
        )
        waitForAnyActionableText("Compact grid size").click()
        waitForFocusedText("Compact grid size")
        device.pressBack()
        waitForText("Compact grid size")
        assertFalse(device.hasObject(By.text("Diagnostics")))
        recreateScenario()
        waitForText("Compact grid size")
        assertFalse(device.hasObject(By.text("Diagnostics")))
        device.pressBack()
        waitForText("Appearance")
        device.pressBack()
        waitForRootNavigation()

        openSettings()
        val appBarSearch = waitForSettingsSearchInput()
        appBarSearch.setText("folded")
        waitForText("Compact grid size")
        clickSettingsBackButton("Back")
        waitForText("Appearance")
        clickSettingsBackButton("Back")
        waitForRootNavigation()

        openSettings()
        waitForText("Appearance")

        waitForAnyActionableText("Appearance").click()
        val compactGrid = requireNotNull(findWithScrolling("Compact grid size"))
        requireNotNull(clickableAncestor(compactGrid)).click()
        waitForText("Automatic")
        listOf(2, 3, 4, 5).forEach { waitForText("$it columns") }
        assertFalse("Compact grid exposed six columns", device.hasObject(By.text("6 columns")))
        waitForAnySelectableText("2 columns").click()
        waitForGridPreferences(
            TimelineGridColumnChoice.TWO,
            TimelineGridColumnChoice.AUTOMATIC,
        )

        waitForAnyActionableText("Expanded grid size").click()
        assertNotNull("Expanded grid size did not expose ten columns", findWithScrolling("10 columns"))
        waitForAnySelectableText("8 columns").click()
        waitForGridPreferences(
            TimelineGridColumnChoice.TWO,
            TimelineGridColumnChoice.EIGHT,
        )

        recreateScenario()
        waitForText("Expanded grid size")
        waitForText("8 columns")
        scenario.close()
        launchScenario()
        assertNotNull("Expanded grid size was not reachable after relaunch", findWithScrolling("Expanded grid size"))
        waitForAnyActionableText("Compact grid size").click()
        waitForAnySelectableText("3 columns").click()
        waitForGridPreferences(
            TimelineGridColumnChoice.THREE,
            TimelineGridColumnChoice.EIGHT,
        )

        device.pressBack()
        waitForText("Settings")
        waitForAnyActionableText("Appearance").click()
        waitForAnyActionableText("App language").click()
        waitForAnySelectableText("العربية").click()
        waitForResumedActivity()
        waitForText("لغة التطبيق")
        device.pressBack()
        waitForText("الإعدادات")
        val arabicSearch = waitForSettingsSearchInput()
        arabicSearch.setText("حجم الشبكة المدمجة")
        waitForText("حجم الشبكة المدمجة")
        arabicSearch.setText("مطوي")
        waitForText("حجم الشبكة المدمجة")
        assertFalse(
            "نتائج البحث اختلطت بفئات الإعدادات",
            device.hasObject(By.text("التشخيصات")),
        )
        waitForAnyActionableText("حجم الشبكة المدمجة").click()
        waitForFocusedText("حجم الشبكة المدمجة")
        device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        waitForText("حجم الشبكة المدمجة")
        device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        waitForText("المظهر")
        device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        waitForRootNavigation("الوجهات الرئيسية")
    }

    @Test
    fun compactExpandedInsetsLocaleFontAndDisplayMatrixHasUnclippedBottomNavigation() {
        val compactPortrait = DisplayMatrixCell(
            label = "compact portrait",
            orientation = Configuration.ORIENTATION_PORTRAIT,
            densityDpi = 160,
            expectedWidthDp = 320,
            expectedHeightDp = 640,
        )
        val compactLandscape = DisplayMatrixCell(
            label = "compact landscape",
            orientation = Configuration.ORIENTATION_LANDSCAPE,
            densityDpi = 160,
            expectedWidthDp = 700,
            expectedHeightDp = 480,
        )
        val expandedPortrait = DisplayMatrixCell(
            label = "expanded portrait",
            orientation = Configuration.ORIENTATION_PORTRAIT,
            densityDpi = 160,
            expectedWidthDp = 900,
            expectedHeightDp = 1_200,
        )
        val expandedLandscape = DisplayMatrixCell(
            label = "expanded landscape",
            orientation = Configuration.ORIENTATION_LANDSCAPE,
            densityDpi = 160,
            expectedWidthDp = 1_000,
            expectedHeightDp = 700,
        )
        val denseCompactPortrait = DisplayMatrixCell(
            label = "compact portrait at 240 dpi",
            orientation = Configuration.ORIENTATION_PORTRAIT,
            densityDpi = 240,
            expectedWidthDp = 320,
            expectedHeightDp = 600,
        )

        setZeroAnimations()
        ANIMATION_KEYS.forEach { key ->
            assertEquals("0", setting("global", key).removeSuffix(".0"))
        }
        applyDisplayMatrixCell(compactPortrait)

        listOf(
            LanguageControl("English", ROOTS, "Main destinations", View.LAYOUT_DIRECTION_LTR),
            LanguageControl("العربية", ARABIC_ROOTS, "الوجهات الرئيسية", View.LAYOUT_DIRECTION_RTL),
        ).forEach { language ->
            selectLanguage(language)
            listOf(1.0f, 1.3f, 2.0f).forEach { scale ->
                putSetting("system", "font_scale", scale.toString())
                recreateScenario()
                assertConfiguration(fontScale = scale, expanded = false, rootLabels = language.roots)
                assertNavigationInsideSafeDrawing(language.roots, language.navigationDescription)
                assertRowPattern(listOf(3, 2), language.roots)
            }
            val layoutDirection = AtomicReference<Int>()
            onScenarioActivity { layoutDirection.set(it.resources.configuration.layoutDirection) }
            assertEquals(language.layoutDirection, layoutDirection.get())
        }

        applyDisplayMatrixCell(compactLandscape)
        listOf(
            LanguageControl("English", ROOTS, "Main destinations", View.LAYOUT_DIRECTION_LTR),
            LanguageControl("العربية", ARABIC_ROOTS, "الوجهات الرئيسية", View.LAYOUT_DIRECTION_RTL),
        ).forEach { language ->
            selectLanguage(language)
            listOf(1.0f, 1.3f, 2.0f).forEach { scale ->
                putSetting("system", "font_scale", scale.toString())
                recreateScenario()
                assertConfiguration(fontScale = scale, expanded = false, rootLabels = language.roots)
                assertNavigationInsideSafeDrawing(language.roots, language.navigationDescription)
                assertRowPattern(if (scale >= 1.8f) listOf(3, 2) else listOf(5), language.roots)
                assertSpatialTraversal(
                    language.roots,
                    when {
                        scale >= 1.8f -> KeyEvent.KEYCODE_TAB
                        language.layoutDirection == View.LAYOUT_DIRECTION_RTL -> KeyEvent.KEYCODE_DPAD_LEFT
                        else -> KeyEvent.KEYCODE_DPAD_RIGHT
                    },
                )
            }
        }

        normalizeEnglish()
        putSetting("system", "font_scale", "1.0")
        applyDisplayMatrixCell(expandedPortrait)
        assertConfiguration(fontScale = 1.0f, expanded = true, rootLabels = ROOTS)
        assertNavigationInsideSafeDrawing()
        assertRowPattern(listOf(5))

        applyDisplayMatrixCell(expandedLandscape)
        assertConfiguration(fontScale = 1.0f, expanded = true, rootLabels = ROOTS)
        assertNavigationInsideSafeDrawing()
        assertRowPattern(listOf(5))

        openAppearanceSettings()
        listOf("Light", "Dark").forEach { theme ->
            selectSetting(theme)
            listOf("Dynamic", "Violet").forEach { palette ->
                selectSetting(palette)
                waitUntilSelected(theme)
                waitUntilSelected(palette)
            }
        }
        device.pressBack()
        waitForText("Settings")
        device.pressBack()
        waitForRootNavigation()

        applyDisplayMatrixCell(denseCompactPortrait)
        assertConfiguration(fontScale = 1.0f, expanded = false, rootLabels = ROOTS)
        assertNavigationInsideSafeDrawing()
        assertRowPattern(listOf(3, 2))

        applyDisplayMatrixCell(expandedLandscape)
        selectLanguage(LanguageControl("العربية", ARABIC_ROOTS, "الوجهات الرئيسية", View.LAYOUT_DIRECTION_RTL))
        assertNavigationInsideSafeDrawing(ARABIC_ROOTS, "الوجهات الرئيسية")
        assertRowPattern(listOf(5), ARABIC_ROOTS)
    }

    @Test
    fun floatingStripUsesCompactPhoneHeightAndExpandedWidthCap() {
        setZeroAnimations()
        putSetting("system", "font_scale", "1.0")
        normalizeEnglish()

        applyDisplayMatrixCell(
            DisplayMatrixCell(
                label = "Telegram-sized phone strip",
                orientation = Configuration.ORIENTATION_PORTRAIT,
                densityDpi = 160,
                expectedWidthDp = 392,
                expectedHeightDp = 800,
            ),
        )
        val phone = navigationBounds()
        assertTrue("Phone strip width was ${phone.width()}px instead of 352dp", kotlin.math.abs(phone.width() - 352) <= 2)
        assertTrue("Phone strip height was ${phone.height()}px instead of 68dp", kotlin.math.abs(phone.height() - 68) <= 2)

        applyDisplayMatrixCell(
            DisplayMatrixCell(
                label = "capped expanded strip",
                orientation = Configuration.ORIENTATION_LANDSCAPE,
                densityDpi = 160,
                expectedWidthDp = 1_000,
                expectedHeightDp = 700,
            ),
        )
        val expanded = navigationBounds()
        assertTrue(
            "Expanded strip width was ${expanded.width()}px instead of the 480dp cap",
            kotlin.math.abs(expanded.width() - 480) <= 2,
        )
        assertTrue(
            "Expanded strip height was ${expanded.height()}px instead of 68dp",
            kotlin.math.abs(expanded.height() - 68) <= 2,
        )
    }

    @Test
    fun separatingHingesKeepRootNavigationInSafeGeometry() {
        shell("wm density 160")
        shell("wm size 1000x700")
        device.setOrientationLandscape()
        putSetting("system", "font_scale", "1.0")
        recreateScenario()
        val displayWidth = device.displayWidth
        val displayHeight = device.displayHeight
        clickSelectableText("Timeline")
        waitForText(PERMISSION_TITLE)

        val vertical = Rect(displayWidth * 48 / 100, 0, displayWidth * 52 / 100, displayHeight)
        injectSeparatingHinge(vertical, FoldingFeature.Orientation.VERTICAL)
        recreateScenario()
        val verticalNav = navigationBounds()
        val verticalHeader = waitForNonSelectableTitle("Timeline").visibleBounds
        val verticalBody = permissionBodyBounds()
        assertTrue("Vertical fold did not place the root header in the logical-start region", verticalHeader.right <= vertical.left)
        val bodyInOneSafePane =
            verticalBody.all { it.right <= vertical.left } ||
                verticalBody.all { it.left >= vertical.right }
        assertTrue(
            "Vertical fold did not keep the complete root body in one safe pane: body=$verticalBody hinge=$vertical",
            bodyInOneSafePane,
        )
        val verticalSettings = waitForSettingsAction().visibleBounds
        assertTrue(
            "Settings affordance left the logical-start pane: settings=$verticalSettings hinge=$vertical",
            verticalSettings.right <= vertical.left,
        )
        assertTrue(
            "Root navigation crossed the vertical hinge: nav=$verticalNav hinge=$vertical",
            verticalNav.right <= vertical.left || verticalNav.left >= vertical.right,
        )
        assertNoRootOrNavigationActionIntersects(vertical)
        assertNavigationInsideSafeDrawing()

        val horizontal = Rect(0, displayHeight * 42 / 100, displayWidth, displayHeight * 48 / 100)
        injectSeparatingHinge(horizontal, FoldingFeature.Orientation.HORIZONTAL)
        recreateScenario()
        val horizontalNav = navigationBounds()
        val horizontalHeader = waitForNonSelectableTitle("Timeline").visibleBounds
        val horizontalBody = permissionBodyBounds()
        assertTrue("Horizontal fold did not place the root header in the upper content band", horizontalHeader.bottom <= horizontal.top)
        assertTrue(
            "Horizontal fold did not keep the complete root body in the safe upper content band: body=$horizontalBody hinge=$horizontal",
            horizontalBody.all { it.bottom <= horizontal.top },
        )
        assertTrue(
            "Root navigation did not stay wholly in the safe lower pane: nav=$horizontalNav hinge=$horizontal",
            horizontalNav.top >= horizontal.bottom,
        )
        val horizontalSettings = waitForSettingsAction().visibleBounds
        assertTrue(
            "Settings affordance left the upper root-header region: settings=$horizontalSettings hinge=$horizontal",
            horizontalSettings.bottom <= horizontal.top,
        )
        assertNoRootOrNavigationActionIntersects(horizontal)
        assertNavigationInsideSafeDrawing()

    }

    @Test
    fun keyboardDpadFocusAndAccessibilityServicesExposeOneActionableTabPerRoot() {
        setZeroAnimations()
        putSetting("system", "font_scale", "1.0")
        shell("wm density 160")
        shell("wm size 1000x700")
        device.setOrientationLandscape()
        recreateScenario()
        normalizeEnglish()
        assertSpatialTraversal(ROOTS, KeyEvent.KEYCODE_DPAD_RIGHT)
        device.pressEnter()
        waitUntilSelected("Trash")
        assertRootSurface("Trash")
        assertEquals("Activation did not retain focus on the selected destination", "Trash", waitForFocusedRoot(ROOTS))
        recreateScenario()
        assertEquals(
            "Configuration recreation did not restore deterministic root focus",
            "Trash",
            waitForFocusedRoot(ROOTS),
        )

        selectLanguage(LanguageControl("العربية", ARABIC_ROOTS, "الوجهات الرئيسية", View.LAYOUT_DIRECTION_RTL))
        assertSpatialTraversal(ARABIC_ROOTS, KeyEvent.KEYCODE_DPAD_LEFT)
        device.pressEnter()
        waitUntilSelected("المهملات")
        assertEquals("RTL activation did not retain focus", "المهملات", waitForFocusedRoot(ARABIC_ROOTS))
        normalizeEnglish()

    }

    @Test
    fun installedShellActionsMeetTouchContrastAndIndependentActivationContract() {
        setZeroAnimations()
        putSetting("system", "font_scale", "1.0")
        shell("wm density 160")
        shell("wm size 1000x700")
        device.setOrientationLandscape()
        recreateScenario()
        normalizeEnglish()

        listOf("Theme: System", "Light", "Dark").forEach { theme ->
            ALL_PALETTE_LABELS.forEach { palette ->
                openAppearanceSettings()
                selectSetting(theme)
                selectSetting(palette)
                waitUntilSelected(if (theme == "Theme: System") "System" else theme)
                waitUntilSelected(palette)
                device.pressBack()
                waitForText("Settings")
                device.pressBack()
                waitForRootNavigation()

                val state = "$theme/$palette"
                assertInstalledShellActionGeometryAndContrast(state)
                ROOTS.forEach { root ->
                    clickSelectableText(root)
                    waitUntilSelected(root)
                }
                waitForSettingsAction().click()
                waitForText("Settings")
            }
        }
    }

    @Test
    fun installedAppearancePixelsProveSystemDynamicAndNamedStaticSchemes() {
        setZeroAnimations()
        putSetting("system", "font_scale", "1.0")
        shell("wm density 160")
        shell("wm size 1000x700")
        device.setOrientationLandscape()
        recreateScenario()
        normalizeEnglish()
        val originalNightMode = currentNightMode()
        var baselineGeometry: AppearanceGeometry? = null

        try {
            setNightMode("no")
            selectAppearance("Theme: System", "Dynamic")
            val dynamicLight = dynamicAppearanceRoles(dark = false)
            val systemLight = captureAndAssertAppearance("System/Dynamic light", dynamicLight)
            baselineGeometry = systemLight.geometry

            setNightMode("yes")
            val dynamicDark = dynamicAppearanceRoles(dark = true)
            val systemDark = captureAndAssertAppearance("System/Dynamic dark", dynamicDark)
            assertEquals("System night mode changed shell geometry", baselineGeometry, systemDark.geometry)

            selectAppearance("Light", "Dynamic")
            val explicitLight = captureAndAssertAppearance("explicit Light under device dark", dynamicLight)
            assertEquals("Explicit Light changed shell geometry", baselineGeometry, explicitLight.geometry)

            setNightMode("no")
            selectAppearance("Dark", "Dynamic")
            val explicitDark = captureAndAssertAppearance("explicit Dark under device light", dynamicDark)
            assertEquals("Explicit Dark changed shell geometry", baselineGeometry, explicitDark.geometry)

            mapOf(
                "Light" to false,
                "Dark" to true,
            ).forEach { (theme, dark) ->
                val namedFingerprints = mutableSetOf<Triple<Int, Int, Int>>()
                NAMED_PALETTE_LABELS.forEach { palette ->
                    selectAppearance(theme, palette)
                    val expected = namedAppearanceRoles(palette, dark)
                    val captured = captureAndAssertAppearance("$theme/$palette", expected)
                    assertEquals("$theme/$palette changed shell geometry", baselineGeometry, captured.geometry)
                    namedFingerprints += Triple(captured.appBar, captured.navigation, captured.selectedIndicator)
                }
                assertEquals("$theme named palettes were not visually distinct", 11, namedFingerprints.size)
            }
        } finally {
            setNightMode(originalNightMode)
        }
    }

    @Test
    fun diagnosticsTextAndStandardTopAppBarFollowLightAndDarkTheme() {
        setZeroAnimations()
        putSetting("system", "font_scale", "1.0")
        recreateScenario()
        normalizeEnglish()
        selectAppearance("Light", "Violet")

        openSettings()
        clickText("Diagnostics")
        val lightFact = waitForText("Recorder health").visibleBounds
        val lightTitle = waitForNonSelectableTitle("Diagnostics").visibleBounds
        val lightScreenshot = uiAutomation.takeScreenshot()
            ?: throw AssertionError("Platform screenshot capture failed for light Diagnostics")
        try {
            assertRenderedContrast("Recorder health", "Light/Violet Diagnostics", lightFact, lightScreenshot)
            assertColorNear(
                "Standard light top app bar",
                namedAppearanceRoles("Violet", dark = false).surfaceContainer,
                averageInteriorColor(
                    lightScreenshot,
                    android.graphics.Point(device.displayWidth * 3 / 4, lightTitle.centerY()),
                ),
                APP_BAR_COLOR_TOLERANCE,
            )
        } finally {
            lightScreenshot.recycle()
        }

        device.pressBack()
        waitForText("Settings")
        openAppearanceFromSettingsHub()
        selectSetting("Dark")
        device.pressBack()
        waitForText("Settings")
        clickText("Diagnostics")
        val darkFact = waitForText("Recorder health").visibleBounds
        val darkTitle = waitForNonSelectableTitle("Diagnostics").visibleBounds
        val darkScreenshot = uiAutomation.takeScreenshot()
            ?: throw AssertionError("Platform screenshot capture failed for dark Diagnostics")
        try {
            assertRenderedContrast("Recorder health", "Dark/Violet Diagnostics", darkFact, darkScreenshot)
            assertColorNear(
                "Standard dark top app bar",
                namedAppearanceRoles("Violet", dark = true).surfaceContainer,
                averageInteriorColor(
                    darkScreenshot,
                    android.graphics.Point(device.displayWidth * 3 / 4, darkTitle.centerY()),
                ),
                APP_BAR_COLOR_TOLERANCE,
            )
        } finally {
            darkScreenshot.recycle()
        }
    }

    @Test
    fun settingsExposeThemeAndPaletteChoicesWithoutRemovedEffectsInEnglishAndArabic() {
        normalizeEnglish()
        assertFinalAppearanceSettings(
            themeLabels = listOf("System", "Light", "Dark"),
            paletteLabels = ALL_PALETTE_LABELS,
            removedLabels = REMOVED_APPEARANCE_LABELS_ENGLISH,
        )

        selectLanguage(LanguageControl("العربية", ARABIC_ROOTS, "الوجهات الرئيسية", View.LAYOUT_DIRECTION_RTL))
        assertFinalAppearanceSettings(
            themeLabels = listOf("النظام", "فاتح", "داكن"),
            paletteLabels = ALL_PALETTE_LABELS_ARABIC,
            removedLabels = REMOVED_APPEARANCE_LABELS_ARABIC,
        )
    }

    @Test
    fun themeAndPaletteUpdatesDoNotMoveSettingsContent() {
        setZeroAnimations()
        putSetting("system", "font_scale", "1.0")
        recreateScenario()
        normalizeEnglish()
        openAppearanceSettings()

        val anchors = listOf("App language", "Appearance", "Theme", "Color palette")
        fun geometry(): Map<String, Rect>? {
            repeat(5) {
                val snapshot = runCatching {
                    anchors.associateWith { label ->
                        Rect(requireNotNull(device.findObject(By.text(label))).visibleBounds)
                    }
                }.getOrNull()
                if (snapshot != null) return snapshot
                SystemClock.sleep(10)
            }
            return null
        }
        val baseline = geometry()
            ?: throw AssertionError("Settings geometry anchors were not simultaneously visible")

        fun assertStableUpdate(target: String) {
            val targetBounds = selectableNode(target).visibleBounds
            shell("input tap ${targetBounds.centerX()} ${targetBounds.centerY()}")
            val observed = buildList {
                repeat(20) {
                    geometry()?.let(::add)
                    SystemClock.sleep(20)
                }
            }
            waitUntilSelected(target)
            geometry()?.let { finalGeometry ->
                assertEquals("$target changed settled Settings geometry", baseline, finalGeometry)
            } ?: throw AssertionError("$target hid Settings geometry anchors")
            observed.forEachIndexed { index, sample ->
                assertEquals("$target moved Settings geometry at sample $index", baseline, sample)
            }
        }

        val themeTarget = if (selectableNodes("Dark").any { it.isChecked || it.isSelected }) "Light" else "Dark"
        assertStableUpdate(themeTarget)
        val paletteTarget = if (selectableNodes("Violet").any { it.isChecked || it.isSelected }) "Ocean" else "Violet"
        assertStableUpdate(paletteTarget)
    }

    @Test
    fun backingFromSettingsSubpageHasNoOverlappingFrame() {
        setZeroAnimations()
        normalizeEnglish()
        openSettings()
        clickText("About")
        waitForText("MJ Gallery (Debug)")
        val fullScreen = Rect(0, 0, device.displayWidth, device.displayHeight)

        try {
            ANIMATION_KEYS.forEach { putSetting("global", it, "5") }
            SystemClock.sleep(200)
            shell("input keyevent 4")
            SystemClock.sleep(100)
            val firstSettingsFrame = captureRootItemPixels(fullScreen)
            val outgoingTextVisible = device.findObjects(By.text("MJ Gallery (Debug)")).any { node ->
                runCatching { !node.visibleBounds.isEmpty }.getOrDefault(false)
            }
            assertFalse(
                "Outgoing About text remained in the first Settings frame",
                outgoingTextVisible,
            )
            waitForText("Settings")
            SystemClock.sleep(100)
            val settledSettingsFrame = captureRootItemPixels(fullScreen)
            val changedPixels = changedPixelCount(firstSettingsFrame, settledSettingsFrame)
            assertTrue(
                "The first Settings frame differed from its settled frame by $changedPixels pixels, indicating overlap or timed transition",
                changedPixels <= MAX_ATOMIC_ROUTE_CHANGED_PIXELS,
            )
        } finally {
            setZeroAnimations()
        }
    }

    @Test
    fun rtlSelectionIndicatorTracksLogicalDestinationsAtPhysicalRight() {
        setZeroAnimations()
        putSetting("system", "font_scale", "1.0")
        shell("wm density 160")
        shell("wm size 1000x700")
        device.setOrientationLandscape()
        recreateScenario()
        normalizeEnglish()
        selectAppearance("Light", "Violet")
        clickSelectableText("Timeline")
        waitUntilSelected("Timeline")
        val englishBounds = ROOTS.associateWith { selectableNode(it).visibleBounds }
        assertEquals(englishBounds.values.minOf(Rect::left), englishBounds.getValue("Timeline").left)
        assertColorNear(
            "LTR Timeline indicator was not selected",
            VIOLET_LIGHT_SECONDARY_CONTAINER,
            captureRootItemBackground("Timeline"),
            ROLE_COLOR_TOLERANCE,
        )

        selectLanguage(LanguageControl("العربية", ARABIC_ROOTS, "الوجهات الرئيسية", View.LAYOUT_DIRECTION_RTL))
        val arabicBounds = ARABIC_ROOTS.associateWith { selectableNode(it).visibleBounds }
        assertEquals(arabicBounds.values.maxOf(Rect::right), arabicBounds.getValue("زمنيا").right)
        assertColorNear(
            "RTL Timeline indicator was not selected on the physical right",
            VIOLET_LIGHT_SECONDARY_CONTAINER,
            captureRootItemBackground("زمنيا"),
            ROLE_COLOR_TOLERANCE,
        )
        val unchangedNavigation = navigationBounds("الوجهات الرئيسية")

        clickSelectableText("الألبومات")
        waitUntilSelected("الألبومات")
        assertEquals(
            "RTL selection changed navigation geometry",
            unchangedNavigation,
            navigationBounds("الوجهات الرئيسية"),
        )
        assertColorNear(
            "Old RTL Timeline indicator did not clear",
            VIOLET_LIGHT_SURFACE_CONTAINER,
            captureRootItemBackground("زمنيا"),
            ROLE_COLOR_TOLERANCE,
        )
        assertColorNear(
            "RTL Albums indicator did not move one physical position left",
            VIOLET_LIGHT_SECONDARY_CONTAINER,
            captureRootItemBackground("الألبومات"),
            ROLE_COLOR_TOLERANCE,
        )
    }

    @Test
    fun floatingNavigationIndicatorVisiblyAnimatesAtPlatformScale() {
        setZeroAnimations()
        putSetting("system", "font_scale", "1.0")
        shell("wm density 160")
        shell("wm size 1000x700")
        device.setOrientationLandscape()
        recreateScenario()
        normalizeEnglish()
        selectAppearance("Light", "Violet")
        clickSelectableText("Timeline")
        waitUntilSelected("Timeline")

        val albumsBounds = selectableNode("Albums").visibleBounds
        val baseline = captureRootItemPixels(albumsBounds)
        try {
            ANIMATION_KEYS.forEach { putSetting("global", it, "5") }
            SystemClock.sleep(200)
            shell("input tap ${albumsBounds.centerX()} ${albumsBounds.centerY()}")

            val samples = buildList {
                repeat(10) {
                    SystemClock.sleep(60)
                    add(captureRootItemPixels(albumsBounds))
                }
            }
            SystemClock.sleep(2_000)
            waitUntilSelected("Albums")
            val settled = captureRootItemPixels(albumsBounds)
            val settledChangedPixels = changedPixelCount(baseline, settled)
            val intermediateChangedPixels = samples.map { changedPixelCount(baseline, it) }

            assertTrue(
                "Floating navigation selection produced no rendered change",
                settledChangedPixels > MIN_ANIMATED_CHANGED_PIXELS,
            )
            assertTrue(
                "Floating navigation selection snapped without an observable intermediate frame: " +
                    "samples=$intermediateChangedPixels settled=$settledChangedPixels",
                intermediateChangedPixels.any { it in 1 until settledChangedPixels },
            )
        } finally {
            setZeroAnimations()
        }
    }

    @Test
    fun api33PlatformAppLanguagesRecreateUiAndPersistAuthority() {
        assertTrue(
            "The installed App Languages control requires API 33+ and must never be skipped",
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
        )
        val controls = listOf(
            PlatformLocaleControl("en", AppLocale.ENGLISH, ROOTS, "Main destinations"),
            PlatformLocaleControl("ar", AppLocale.ARABIC, ARABIC_ROOTS, "الوجهات الرئيسية"),
            PlatformLocaleControl("", AppLocale.SYSTEM, null, null),
        )
        controls.forEach { control ->
            returnToRoot()
            setExternalAppLocales(control.tags)
            assertEquals(
                "Platform rejected externally requested App Languages '${control.tags}'",
                normalizedLocaleTags(control.tags),
                normalizedLocaleTags(externalAppLocales()),
            )
            waitForResumedActivity()
            recreateScenario()
            waitForResumedActivity()

            val expectedRoots: List<String>
            val expectedNavigation: String
            if (control.roots != null && control.navigationDescription != null) {
                expectedRoots = control.roots
                expectedNavigation = control.navigationDescription
            } else {
                val recreatedLanguage = AtomicReference<String>()
                onScenarioActivity { recreatedLanguage.set(it.resources.configuration.locales[0].language) }
                val arabicSystem = recreatedLanguage.get() == "ar"
                expectedRoots = if (arabicSystem) ARABIC_ROOTS else ROOTS
                expectedNavigation = if (arabicSystem) "الوجهات الرئيسية" else "Main destinations"
            }
            waitForRootNavigation(expectedNavigation)
            expectedRoots.forEach(::waitForText)
            assertPersistedLocale(control.locale)
        }
    }
    @Test
    @BackupRestoreDeviceControl
    fun verifyExactAccessibilityServiceState() {
        val expectedEnabled = expectedAccessibilityComponents(EXPECTED_ENABLED_ACCESSIBILITY_SERVICES_ARGUMENT)
        val expectedBound = expectedAccessibilityComponents(EXPECTED_BOUND_ACCESSIBILITY_SERVICES_ARGUMENT)
        val manager = instrumentation.targetContext.getSystemService(AccessibilityManager::class.java)
            ?: throw AssertionError("AccessibilityManager was unavailable")
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MILLIS
        var observedEnabled = emptySet<ComponentName>()
        var observedBound = emptySet<ComponentName>()
        do {
            observedEnabled = accessibilityComponents(
                setting("secure", "enabled_accessibility_services"),
                "platform enabled accessibility-service setting",
            )
            observedBound = boundAccessibilityComponents(manager)
            if (observedEnabled == expectedEnabled && observedBound == expectedBound) return
            SystemClock.sleep(CONFIGURATION_POLL_INTERVAL_MILLIS)
        } while (SystemClock.uptimeMillis() < deadline)

        throw AssertionError(
            "Accessibility services did not converge: expected enabled=" +
                "${flattenedComponents(expectedEnabled)}, bound=${flattenedComponents(expectedBound)}; " +
                "observed enabled=${flattenedComponents(observedEnabled)}, " +
                "bound=${flattenedComponents(observedBound)}",
        )
    }


    @Test
    @BackupRestoreDeviceControl
    fun verifyRealAccessibilityServiceIsActive() {
        val expectedComponentName = InstrumentationRegistry.getArguments()
            .getString(EXPECTED_ACCESSIBILITY_SERVICE_ARGUMENT)
            ?.takeIf(String::isNotBlank)
            ?.let(ComponentName::unflattenFromString)
            ?: throw AssertionError("Host did not name a valid accessibility service component under proof")
        val manager = instrumentation.targetContext.getSystemService(AccessibilityManager::class.java)
            ?: throw AssertionError("AccessibilityManager was unavailable")
        assertTrue("Platform accessibility was not enabled", manager.isEnabled)
        assertEquals(
            "The exact service under proof was not the sole configured platform component",
            setOf(expectedComponentName),
            accessibilityComponents(
                setting("secure", "enabled_accessibility_services"),
                "platform enabled accessibility-service setting",
            ),
        )
        assertEquals(
            "The exact service under proof was not the sole bound platform component",
            setOf(expectedComponentName),
            boundAccessibilityComponents(manager),
        )
        assertEquals(Lifecycle.State.RESUMED, scenario.state)
        waitForAnyRootNavigation()

        val rootLabels = if (device.hasObject(By.desc("الوجهات الرئيسية"))) ARABIC_ROOTS else ROOTS
        when (expectedComponentName) {
            ComponentName.unflattenFromString(TALKBACK_SERVICE) ->
                exerciseTalkBackTraversalAndActivation(rootLabels)
            ComponentName.unflattenFromString(SWITCH_ACCESS_SERVICE) ->
                exerciseSwitchAccessCompatibleNavigationAndActivation(
                    manager,
                    expectedComponentName,
                    rootLabels,
                )
            else -> throw AssertionError("No exact real-service control exists for $expectedComponentName")
        }
    }
 

    @Test
    @BackupRestoreDeviceControl
    fun finishAndRemoveTargetTaskPreservingData() {
        launchScenario()
        onScenarioActivity { activity ->
            val appTasks = activity.getSystemService(ActivityManager::class.java).appTasks
            assertTrue("No target app task existed before finishAndRemoveTask", appTasks.isNotEmpty())
            appTasks.forEach { task -> task.finishAndRemoveTask() }
        }
        assertTrue(
            "Target activity did not leave the foreground after finishAndRemoveTask",
            device.wait(Until.gone(By.pkg(DEBUG_PACKAGE)), TIMEOUT_MILLIS),
        )
        assertEquals(Lifecycle.State.DESTROYED, scenario.state)
    }

    @Test
    @BackupRestoreDeviceControl
    fun verifyRevokedMediaPermission() {
        assertPermissionState(MediaPermissionState.REVOKED)
        assertRevokedRootSurfaces()
    }

    @Test
    @BackupRestoreDeviceControl
    fun verifyFullMediaPermission() {
        assertPermissionState(MediaPermissionState.FULL)
        assertGrantedRootChromeHasNoInventedBody()
    }

    @Test
    @BackupRestoreDeviceControl
    fun verifySelectedMediaPermission() {
        assertTrue("Selected-media access exists only on API 34+", Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        assertPermissionState(MediaPermissionState.SELECTED)
        assertGrantedRootChromeHasNoInventedBody()
    }

    @Test
    @BackupRestoreDeviceControl
    fun verifyPostRevokeMediaPermission() {
        assertPermissionState(MediaPermissionState.REVOKED)
        assertRevokedRootSurfaces()
    }

    private fun launchScenario() {
        if (::scenario.isInitialized) runCatching { scenario.close() }
        val launcherIntent = Intent(Intent.ACTION_MAIN)
            .setClass(instrumentation.targetContext, MainActivity::class.java)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        scenario = ActivityScenario.launch(launcherIntent)
        assertEquals(Lifecycle.State.RESUMED, scenario.state)
        device.waitForIdle()
    }
    private fun recreateScenario() {
        if (scenario.state == Lifecycle.State.DESTROYED) {
            launchScenario()
            return
        }
        try {
            scenario.recreate()
        } catch (failure: IllegalStateException) {
            if (scenario.state != Lifecycle.State.DESTROYED) throw failure
            launchScenario()
            return
        }
        waitForResumedActivity()
    }
    private fun onScenarioActivity(action: (MainActivity) -> Unit) {
        if (scenario.state == Lifecycle.State.DESTROYED) launchScenario()
        try {
            scenario.onActivity(action)
        } catch (failure: IllegalStateException) {
            if (scenario.state != Lifecycle.State.DESTROYED) throw failure
            launchScenario()
            scenario.onActivity(action)
        }
    }




    private fun normalizeEnglish() {
        returnToRoot()
        waitForSettingsAction().click()
        device.waitForIdle()
        waitForAnyText("Settings", "الإعدادات")
        selectLanguageOption(listOf("English"))
        device.pressBack()
        waitForText("Settings")
        device.pressBack()
        waitForRootNavigation()
    }

    private fun openSettings() {
        returnToRoot()
        waitForSettingsAction().click()
        device.waitForIdle()
        waitForAnyText("Settings", "الإعدادات")
    }
    private fun openAppearanceSettings() {
        openSettings()
        openAppearanceFromSettingsHub()
    }

    private fun openAppearanceFromSettingsHub() {
        waitForAnyActionableText("Appearance", "المظهر").click()
        device.waitForIdle()
        waitForAnyText("App language", "لغة التطبيق")
    }


    private fun openLanguagePicker() {
        val languageLabels = arrayOf("App language", "لغة التطبيق")
        val currentLanguageAction = languageLabels.firstNotNullOfOrNull { label ->
            findWithScrolling(label)?.let(::clickableAncestor)
        }
        val languageAction = currentLanguageAction ?: run {
            waitForAnyActionableText("Appearance", "المظهر").click()
            device.waitForIdle()
            waitForAnyActionableText(*languageLabels)
        }
        languageAction.click()
        device.waitForIdle()
        waitForAnyText("English")
    }

    private fun selectLanguageOption(optionLabels: List<String>) {
        openLanguagePicker()
        val option = waitForAnySelectableText(*optionLabels.toTypedArray())
        if (option.isSelected || option.isChecked) {
            device.pressBack()
        } else {
            assertTrue("${optionLabels.first()} language option was not clickable", option.isClickable)
            option.click()
            waitForResumedActivity()
        }
        waitForLanguagePickerToDisappear()
        waitForAnyText("App language", "لغة التطبيق")
        waitForAnyText(*optionLabels.toTypedArray())
    }

    private fun waitForLanguagePickerToDisappear() {
        repeat(40) {
            if (!device.hasObject(By.text("Cancel")) && !device.hasObject(By.text("إلغاء"))) return
            SystemClock.sleep(250)
        }
        throw AssertionError("Language picker did not close")
    }

    private fun waitForSettingsAction(): UiObject2 {
        val described = device.wait(
            Until.findObject(By.desc(Pattern.compile("^(?:Settings|الإعدادات)$"))),
            5_000,
        )
        return described?.let(::clickableAncestor)
            ?: waitForAnyActionableText("Settings", "الإعدادات")
    }

    private fun assertRootSurface(root: String) {
        waitUntilSelected(root)
        repeat(40) {
            val title = device.findObjects(By.text(root)).firstOrNull { selectableAncestor(it) == null }
            val body = ROOT_FINAL_STATES.getValue(root).firstOrNull { device.hasText(it) }
            if (title != null && body != null) {
                assertTrue("Feature title '$root' was clipped", !title.visibleBounds.isEmpty)
                assertTrue("Final-state body '$body' was clipped", !waitForText(body).visibleBounds.isEmpty)
                return
            }
            SystemClock.sleep(250)
        }
        throw AssertionError(
            "Root '$root' did not render its feature title plus a permission/empty final state; " +
                "accepted bodies=${ROOT_FINAL_STATES.getValue(root)}",
        )
    }

    private fun applyDisplayMatrixCell(cell: DisplayMatrixCell) {
        shell("wm size reset")
        shell("wm density reset")
        device.waitForIdle()
        when (cell.orientation) {
            Configuration.ORIENTATION_PORTRAIT -> device.setOrientationPortrait()
            Configuration.ORIENTATION_LANDSCAPE -> device.setOrientationLandscape()
            else -> throw AssertionError("${cell.label}: unsupported orientation ${cell.orientation}")
        }
        device.waitForIdle()

        val widthPixels = cell.expectedWidthDp * cell.densityDpi / BASE_DENSITY_DPI
        val heightPixels = cell.expectedHeightDp * cell.densityDpi / BASE_DENSITY_DPI
        check(widthPixels * BASE_DENSITY_DPI == cell.expectedWidthDp * cell.densityDpi)
        check(heightPixels * BASE_DENSITY_DPI == cell.expectedHeightDp * cell.densityDpi)

        val naturalOrientation = device.isNaturalOrientation
        val baseWidthPixels = if (naturalOrientation) widthPixels else heightPixels
        val baseHeightPixels = if (naturalOrientation) heightPixels else widthPixels
        shell("wm density ${cell.densityDpi}")
        shell("wm size ${baseWidthPixels}x$baseHeightPixels")
        device.waitForIdle()
        recreateScenario()
        assertDisplayConfigurationConverges(cell)
    }

    private fun assertDisplayConfigurationConverges(cell: DisplayMatrixCell) {
        val deadline = SystemClock.uptimeMillis() + TIMEOUT_MILLIS
        var observed: DisplayConfigurationSnapshot? = null
        while (SystemClock.uptimeMillis() < deadline) {
            val current = AtomicReference<DisplayConfigurationSnapshot?>()
            onScenarioActivity { activity ->
                val insets = activity.window.decorView.rootWindowInsets
                    ?.getInsetsIgnoringVisibility(
                        WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
                    )
                    ?: return@onScenarioActivity
                val configuration = activity.resources.configuration
                val density = activity.resources.displayMetrics.density
                val configurationIncludesInsets =
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM &&
                        activity.applicationInfo.targetSdkVersion >= Build.VERSION_CODES.VANILLA_ICE_CREAM
                val excludedWidthDp = if (configurationIncludesInsets) {
                    0
                } else {
                    ((insets.left + insets.right) / density + 0.5f).toInt()
                }
                val excludedHeightDp = if (configurationIncludesInsets) {
                    0
                } else {
                    ((insets.top + insets.bottom) / density + 0.5f).toInt()
                }
                current.set(
                    DisplayConfigurationSnapshot(
                        orientation = configuration.orientation,
                        densityDpi = configuration.densityDpi,
                        widthDp = configuration.screenWidthDp,
                        heightDp = configuration.screenHeightDp,
                        expectedWidthDp = cell.expectedWidthDp - excludedWidthDp,
                        expectedHeightDp = cell.expectedHeightDp - excludedHeightDp,
                    ),
                ) }
            observed = current.get() ?: observed
            if (observed != null &&
                observed.orientation == cell.orientation &&
                observed.densityDpi == cell.densityDpi &&
                kotlin.math.abs(observed.widthDp - observed.expectedWidthDp) <=
                CONFIGURATION_DIMENSION_TOLERANCE_DP &&
                kotlin.math.abs(observed.heightDp - observed.expectedHeightDp) <=
                CONFIGURATION_HEIGHT_TOLERANCE_DP
            ) {
                break
            }
            SystemClock.sleep(CONFIGURATION_POLL_INTERVAL_MILLIS)
        }

        val snapshot = observed
            ?: throw AssertionError("${cell.label}: configuration and stable insets never became observable")
        assertEquals(
            "${cell.label}: wrong Configuration.orientation",
            cell.orientation,
            snapshot.orientation,
        )
        assertEquals(
            "${cell.label}: wrong Configuration.densityDpi",
            cell.densityDpi,
            snapshot.densityDpi,
        )
        assertTrue(
            "${cell.label}: expected Configuration.screenWidthDp=${snapshot.expectedWidthDp} " +
                "±$CONFIGURATION_DIMENSION_TOLERANCE_DP but observed ${snapshot.widthDp}",
            kotlin.math.abs(snapshot.widthDp - snapshot.expectedWidthDp) <=
                CONFIGURATION_DIMENSION_TOLERANCE_DP,
        )
        assertTrue(
            "${cell.label}: expected Configuration.screenHeightDp=${snapshot.expectedHeightDp} " +
                "±$CONFIGURATION_HEIGHT_TOLERANCE_DP but observed ${snapshot.heightDp}",
            kotlin.math.abs(snapshot.heightDp - snapshot.expectedHeightDp) <=
                CONFIGURATION_HEIGHT_TOLERANCE_DP,
        )
    }

    private fun assertConfiguration(
        fontScale: Float,
        expanded: Boolean,
        rootLabels: List<String> = ROOTS,
    ) {
        val observedFont = AtomicReference<Float>()
        val widthDp = AtomicReference<Int>()
        onScenarioActivity { observedFont.set(it.resources.configuration.fontScale)
        widthDp.set(it.resources.configuration.screenWidthDp) }
        assertEquals(fontScale, observedFont.get(), 0.02f)
        if (expanded) {
            assertTrue("Expanded/tablet control did not reach 840dp", widthDp.get() >= 840)
        } else {
            assertTrue("Compact control unexpectedly reached the expanded breakpoint", widthDp.get() < 840)
        }
        rootLabels.forEach(::waitForText)
    }

    private fun assertNavigationInsideSafeDrawing(
        rootLabels: List<String> = ROOTS,
        navigationDescription: String = "Main destinations",
    ) {
        val safe = AtomicReference<Rect>()
        onScenarioActivity { activity ->
            val decor = activity.window.decorView
            val insets = decor.rootWindowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            val location = IntArray(2)
            decor.getLocationOnScreen(location)
            safe.set(
                Rect(
                    location[0] + insets.left,
                    location[1] + insets.top,
                    location[0] + decor.width - insets.right,
                    location[1] + decor.height - insets.bottom,
                ),
            ) }
        val nav = navigationBounds(navigationDescription)
        assertTrue("Navigation left was outside safe drawing: nav=$nav safe=${safe.get()}", nav.left >= safe.get().left - 2)
        assertTrue("Navigation top was outside safe drawing: nav=$nav safe=${safe.get()}", nav.top >= safe.get().top - 2)
        assertTrue("Navigation right was outside safe drawing: nav=$nav safe=${safe.get()}", nav.right <= safe.get().right + 2)
        assertTrue("Navigation bottom was outside safe drawing: nav=$nav safe=${safe.get()}", nav.bottom <= safe.get().bottom + 2)
        assertRectOnScreen(nav)
        rootLabels.forEach { root ->
            val item = selectableNode(root).visibleBounds
            assertTrue("$root was clipped outside navigation bounds: item=$item nav=$nav", nav.contains(item))
            assertTouchTarget(root, selectableNode(root))
        }
    }

    private fun assertInstalledShellActionGeometryAndContrast(appearanceState: String) {
        val actions = linkedMapOf<String, UiObject2>()
        ROOTS.forEach { root -> actions[root] = selectableNode(root) }
        actions["Settings"] = waitForSettingsAction()
        assertEquals(
            "Shell actions were merged into non-independent semantic bounds in $appearanceState",
            actions.size,
            actions.values.map { it.visibleBounds }.distinct().size,
        )
        val actionEntries = actions.entries.toList()
        actionEntries.forEachIndexed { index, first ->
            actionEntries.drop(index + 1).forEach { second ->
                assertFalse(
                    "${first.key} and ${second.key} had overlapping activation bounds in $appearanceState",
                    Rect.intersects(first.value.visibleBounds, second.value.visibleBounds),
                )
            }
        }
        actions.forEach { (label, action) ->
            assertTrue(
                "$label was neither independently clickable nor the selected root in $appearanceState",
                action.isClickable || action.isSelected,
            )
            assertTrue("$label was disabled in $appearanceState", action.isEnabled)
            assertTrue("$label did not expose focus semantics in $appearanceState", action.isFocusable)
            assertTouchTarget("$label in $appearanceState", action)
        }

        device.waitForIdle()
        val screenshot = uiAutomation.takeScreenshot()
            ?: throw AssertionError("Platform screenshot capture failed for $appearanceState")
        try {
            actions.forEach { (label, action) ->
                val renderedNodes = if (label == "Settings") {
                    device.findObjects(By.desc("Settings"))
                } else {
                    device.findObjects(By.text(label))
                }
                val renderedBounds = renderedNodes
                    .firstOrNull { node -> action.visibleBounds.contains(node.visibleBounds) }
                    ?.visibleBounds
                    ?: throw AssertionError("$label had no independently rendered icon or label in $appearanceState")
                assertRenderedContrast(label, appearanceState, renderedBounds, screenshot)
            }
        } finally {
            screenshot.recycle()
        }
    }

    private fun selectAppearance(theme: String, palette: String) {
        openAppearanceSettings()
        selectSetting(theme)
        selectSetting(palette)
        device.pressBack()
        waitForText("Settings")
        device.pressBack()
        waitForRootNavigation()
        clickSelectableText("Timeline")
        waitForNonSelectableTitle("Timeline")
    }

    private fun currentNightMode(): String {
        val current = shell("cmd uimode night").lowercase(Locale.ROOT)
        return when {
            "yes" in current -> "yes"
            "no" in current -> "no"
            else -> "auto"
        }
    }

    private fun setNightMode(mode: String) {
        shell("cmd uimode night $mode")
        recreateScenario()
        repeat(20) {
            if (device.findObject(By.desc("Main destinations")) != null ||
                device.findObject(By.desc("الوجهات الرئيسية")) != null
            ) {
                return
            }
            SystemClock.sleep(100)
        }
        device.pressBack()
        waitForAnyRootNavigation()
    }

    private fun dynamicAppearanceRoles(dark: Boolean): AppearanceRoleColors {
        val result = AtomicReference<AppearanceRoleColors>()
        onScenarioActivity { activity ->
            val scheme = if (dark) dynamicDarkColorScheme(activity) else dynamicLightColorScheme(activity)
            result.set(
                AppearanceRoleColors(
                    surfaceContainer = scheme.surfaceContainer.toArgb(),
                    secondaryContainer = scheme.secondaryContainer.toArgb(),
                ),
            )
        }
        return result.get()
    }

    private fun namedAppearanceRoles(palette: String, dark: Boolean): AppearanceRoleColors =
        NAMED_APPEARANCE_ROLES.getValue("$palette/${if (dark) "Dark" else "Light"}")

    private fun captureAndAssertAppearance(
        state: String,
        expected: AppearanceRoleColors,
    ): AppearancePixels {
        val captured = captureAppearancePixels(state, expected.surfaceContainer, expected.surfaceContainer)
        assertColorNear("$state status bar", expected.surfaceContainer, captured.statusBar, APP_BAR_COLOR_TOLERANCE)
        assertColorNear("$state app bar", expected.surfaceContainer, captured.appBar, APP_BAR_COLOR_TOLERANCE)
        assertColorNear("$state navigation", expected.surfaceContainer, captured.navigation, ROLE_COLOR_TOLERANCE)
        assertColorNear("$state status/app bar match", captured.appBar, captured.statusBar, CHROME_MATCH_TOLERANCE)
        assertColorNear("$state app/bottom bar match", captured.navigation, captured.appBar, CHROME_MATCH_TOLERANCE)
        assertColorNear("$state selected indicator", expected.secondaryContainer, captured.selectedIndicator, ROLE_COLOR_TOLERANCE)
        return captured
    }

    private fun captureAppearancePixels(
        state: String,
        expectedNavigationColor: Int,
        expectedTopChromeColor: Int,
    ): AppearancePixels {
        val navigationBounds = navigationBounds()
        val titleBounds = waitForNonSelectableTitle("Timeline").visibleBounds
        val selectedBounds = selectableNode("Timeline").visibleBounds
        val geometry = AppearanceGeometry(
            navigation = Rect(navigationBounds),
            rootItems = ROOTS.associateWith { Rect(selectableNode(it).visibleBounds) },
        )
        val statusBarInset = AtomicReference<Int>()
        onScenarioActivity { activity ->
            statusBarInset.set(
                activity.window.decorView.rootWindowInsets
                    ?.getInsets(WindowInsets.Type.statusBars())
                    ?.top
                    ?: 0,
            )
        }
        assertTrue(
            "Status-bar inset was too small for a stable pixel probe: ${statusBarInset.get()}px",
            statusBarInset.get() > APPEARANCE_PROBE_RADIUS_PX * 2,
        )
        val navigationProbe = android.graphics.Point(
            navigationBounds.centerX(),
            navigationBounds.top + APPEARANCE_PROBE_INSET_PX,
        )
        val statusBarProbe = android.graphics.Point(device.displayWidth / 2, statusBarInset.get() / 2)
        val appBarProbe = android.graphics.Point(device.displayWidth / 2, titleBounds.centerY())
        val indicatorProbe = rootItemIndicatorProbe(selectedBounds)
        var last: AppearancePixels? = null
        repeat(APPEARANCE_CAPTURE_ATTEMPTS) {
            device.waitForIdle()
            val screenshot = uiAutomation.takeScreenshot()
                ?: throw AssertionError("Platform screenshot capture failed for $state")
            val captured = try {
                AppearancePixels(
                    navigation = averageInteriorColor(screenshot, navigationProbe),
                    statusBar = averageInteriorColor(screenshot, statusBarProbe),
                    appBar = averageInteriorColor(screenshot, appBarProbe),
                    selectedIndicator = averageInteriorColor(screenshot, indicatorProbe),
                    geometry = geometry,
                )
            } finally {
                screenshot.recycle()
            }
            last = captured
            val topChromeSettled =
                maximumChannelDelta(captured.statusBar, expectedTopChromeColor) <= APP_BAR_COLOR_TOLERANCE &&
                    maximumChannelDelta(captured.appBar, expectedTopChromeColor) <= APP_BAR_COLOR_TOLERANCE
            if (
                topChromeSettled &&
                maximumChannelDelta(captured.navigation, expectedNavigationColor) <= ROLE_COLOR_TOLERANCE
            ) {
                return captured
            }
            SystemClock.sleep(APPEARANCE_CAPTURE_INTERVAL_MILLIS)
        }
        throw AssertionError(
            "$state never rendered expected chrome pixels; top expected=" +
                colorHex(expectedTopChromeColor) +
                " status=${colorHex(last?.statusBar ?: Color.TRANSPARENT)}" +
                " appBar=${colorHex(last?.appBar ?: Color.TRANSPARENT)}" +
                " navigation expected=${colorHex(expectedNavigationColor)}" +
                " actual=${colorHex(last?.navigation ?: Color.TRANSPARENT)}",
        )
    }

    private fun captureRootItemBackground(label: String): Int {
        val bounds = selectableNode(label).visibleBounds
        val probe = rootItemIndicatorProbe(bounds)
        device.waitForIdle()
        val screenshot = uiAutomation.takeScreenshot()
            ?: throw AssertionError("Platform screenshot capture failed for $label")
        return try {
            averageInteriorColor(screenshot, probe)
        } finally {
            screenshot.recycle()
        }
    }

    private fun rootItemIndicatorProbe(bounds: Rect): android.graphics.Point {
        val density = AtomicReference<Float>()
        onScenarioActivity { activity ->
            density.set(activity.resources.displayMetrics.density)
        }
        val horizontalOffset = (20f * density.get()).toInt()
        return android.graphics.Point(
            (bounds.centerX() + horizontalOffset).coerceAtMost(bounds.right - 2),
            bounds.top + bounds.height() * 2 / 5,
        )
    }

    private fun captureRootItemPixels(bounds: Rect): IntArray {
        val clipped = Rect(
            bounds.left.coerceIn(0, device.displayWidth),
            bounds.top.coerceIn(0, device.displayHeight),
            bounds.right.coerceIn(0, device.displayWidth),
            bounds.bottom.coerceIn(0, device.displayHeight),
        )
        val screenshot = uiAutomation.takeScreenshot()
            ?: throw AssertionError("Platform screenshot capture failed for animated root item")
        return try {
            IntArray(clipped.width() * clipped.height()).also { pixels ->
                screenshot.getPixels(
                    pixels,
                    0,
                    clipped.width(),
                    clipped.left,
                    clipped.top,
                    clipped.width(),
                    clipped.height(),
                )
            }
        } finally {
            screenshot.recycle()
        }
    }

    private fun changedPixelCount(first: IntArray, second: IntArray): Int {
        assertEquals("Animated root-item captures changed size", first.size, second.size)
        return first.indices.count { index ->
            maximumChannelDelta(first[index], second[index]) > ANIMATED_PIXEL_DELTA
        }
    }

    private fun assertFinalAppearanceSettings(
        themeLabels: List<String>,
        paletteLabels: List<String>,
        removedLabels: List<String>,
    ) {
        openAppearanceSettings()
        themeLabels.forEach { assertNotNull("Theme '$it' was unreachable", findWithScrolling(it)) }
        paletteLabels.forEach { assertNotNull("Palette '$it' was unreachable", findWithScrolling(it)) }
        assertEquals(1, themeLabels.flatMap(::selectableNodes).count { it.isSelected || it.isChecked })
        assertEquals(1, paletteLabels.flatMap(::selectableNodes).count { it.isSelected || it.isChecked })
        removedLabels.forEach { label ->
            assertEquals("Removed appearance control '$label' remained reachable", null, findWithScrolling(label))
        }
        device.pressBack()
        waitForAnyText("Settings", "الإعدادات")
        device.pressBack()
        waitForAnyRootNavigation()
    }

    private fun averageInteriorColor(bitmap: Bitmap, center: android.graphics.Point): Int {
        val left = (center.x - APPEARANCE_PROBE_RADIUS_PX).coerceIn(0, bitmap.width - 1)
        val right = (center.x + APPEARANCE_PROBE_RADIUS_PX).coerceIn(left, bitmap.width - 1)
        val top = (center.y - APPEARANCE_PROBE_RADIUS_PX).coerceIn(0, bitmap.height - 1)
        val bottom = (center.y + APPEARANCE_PROBE_RADIUS_PX).coerceIn(top, bitmap.height - 1)
        var red = 0
        var green = 0
        var blue = 0
        var count = 0
        for (y in top..bottom) {
            for (x in left..right) {
                val color = bitmap.getPixel(x, y)
                red += Color.red(color)
                green += Color.green(color)
                blue += Color.blue(color)
                count += 1
            }
        }
        return Color.rgb(red / count, green / count, blue / count)
    }

    private fun assertColorNear(message: String, expected: Int, actual: Int, tolerance: Int) {
        assertTrue(
            "$message: expected=${colorHex(expected)} actual=${colorHex(actual)} tolerance=$tolerance",
            maximumChannelDelta(expected, actual) <= tolerance,
        )
    }


    private fun maximumChannelDelta(first: Int, second: Int): Int = maxOf(
        kotlin.math.abs(Color.red(first) - Color.red(second)),
        kotlin.math.abs(Color.green(first) - Color.green(second)),
        kotlin.math.abs(Color.blue(first) - Color.blue(second)),
    )


    private fun colorHex(color: Int): String =
        String.format(Locale.ROOT, "#%08X", color.toLong() and 0xffff_ffffL)


    private fun assertTouchTarget(label: String, action: UiObject2) {
        val density = AtomicReference<Float>()
        onScenarioActivity { density.set(it.resources.displayMetrics.density) }
        val minimumPixels = PREFERRED_TOUCH_TARGET_DP * density.get() - TOUCH_TARGET_TOLERANCE_PX
        val bounds = action.visibleBounds
        assertRectOnScreen(bounds)
        assertTrue(
            "$label touch width ${bounds.width()}px was below 48dp ($minimumPixels px)",
            bounds.width() >= minimumPixels,
        )
        assertTrue(
            "$label touch height ${bounds.height()}px was below 48dp ($minimumPixels px)",
            bounds.height() >= minimumPixels,
        )
    }

    private fun assertRenderedContrast(
        label: String,
        appearanceState: String,
        bounds: Rect,
        screenshot: Bitmap,
    ) {
        val clipped = Rect(
            bounds.left.coerceIn(0, screenshot.width),
            bounds.top.coerceIn(0, screenshot.height),
            bounds.right.coerceIn(0, screenshot.width),
            bounds.bottom.coerceIn(0, screenshot.height),
        )
        assertTrue("No rendered pixels were available for $label in $appearanceState", !clipped.isEmpty)
        val pixels = IntArray(clipped.width() * clipped.height())
        screenshot.getPixels(
            pixels,
            0,
            clipped.width(),
            clipped.left,
            clipped.top,
            clipped.width(),
            clipped.height(),
        )
        val buckets = mutableMapOf<Int, RenderedColorBucket>()
        pixels.forEach { color ->
            val key =
                (Color.red(color) shr 4 shl 8) or
                    (Color.green(color) shr 4 shl 4) or
                    (Color.blue(color) shr 4)
            buckets.getOrPut(key, ::RenderedColorBucket).add(color)
        }
        val background = buckets.maxByOrNull { it.value.count }?.value
            ?: throw AssertionError("No background color was rendered for $label in $appearanceState")
        val minimumForegroundPixels = maxOf(MIN_RENDERED_FOREGROUND_PIXELS, pixels.size / 200)
        val foreground = buckets.values
            .asSequence()
            .filter { it !== background && it.count >= minimumForegroundPixels }
            .maxByOrNull { contrastRatio(background.averageColor(), it.averageColor()) }
            ?: throw AssertionError(
                "$label in $appearanceState did not render a stable foreground over its background",
            )
        val contrast = contrastRatio(background.averageColor(), foreground.averageColor())
        assertTrue(
            "$label rendered contrast $contrast:1 below $MIN_RENDERED_CONTRAST:1 in $appearanceState",
            contrast >= MIN_RENDERED_CONTRAST,
        )
    }

    private fun contrastRatio(first: Int, second: Int): Double {
        val firstLuminance = relativeLuminance(first)
        val secondLuminance = relativeLuminance(second)
        return (maxOf(firstLuminance, secondLuminance) + 0.05) /
            (minOf(firstLuminance, secondLuminance) + 0.05)
    }

    private fun relativeLuminance(color: Int): Double {
        fun channel(value: Int): Double {
            val normalized = value / 255.0
            return if (normalized <= 0.04045) normalized / 12.92 else
                Math.pow((normalized + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(Color.red(color)) +
            0.7152 * channel(Color.green(color)) +
            0.0722 * channel(Color.blue(color))
    }

    private fun assertRectOnScreen(rect: Rect) {
        assertTrue("Bounds were empty: $rect", !rect.isEmpty)
        assertTrue("Bounds left/top were off screen: $rect", rect.left >= 0 && rect.top >= 0)
        assertTrue(
            "Bounds right/bottom were off screen: $rect display=${device.displayWidth}x${device.displayHeight}",
            rect.right <= device.displayWidth && rect.bottom <= device.displayHeight,
        )
    }

    private fun assertRowPattern(
        expectedDescendingCounts: List<Int>,
        rootLabels: List<String> = ROOTS,
    ) {
        val centers = rootLabels.map { selectableNode(it).visibleBounds.centerY() }.sorted()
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

    private fun injectSeparatingHinge(bounds: Rect, orientation: FoldingFeature.Orientation) {
        val layouts = MutableStateFlow(
            WindowLayoutInfo(listOf(TestSeparatingFoldingFeature(Rect(bounds), orientation))),
        )
        WindowInfoTracker.overrideDecorator(
            object : WindowInfoTrackerDecorator {
                override fun decorate(tracker: WindowInfoTracker): WindowInfoTracker =
                    object : WindowInfoTracker {
                        override fun windowLayoutInfo(activity: Activity): Flow<WindowLayoutInfo> = layouts
                    }
            },
        )
    }

    private fun permissionBodyBounds(): List<Rect> {
        val title = waitForText(PERMISSION_TITLE).visibleBounds
        val message = waitForText(PERMISSION_MESSAGE).visibleBounds
        val action = reachablePermissionAction().visibleBounds
        return listOf(title, message, action)
    }

    private fun reachablePermissionAction(): UiObject2 =
        findWithScrolling(PERMISSION_ACTION)
            ?.let(::clickableAncestor)
            ?: throw AssertionError("Permission action '$PERMISSION_ACTION' was not reachable")

    private fun assertNoRootOrNavigationActionIntersects(hinge: Rect) {
        val actions = buildList {
            ROOTS.forEach { root -> addAll(selectableNodes(root)) }
            add(waitForSettingsAction())
            add(reachablePermissionAction())
        }.distinctBy { it.visibleBounds }
        actions.forEach { action ->
            val bounds = action.visibleBounds
            assertTrue("Actionable root/navigation node had empty bounds", !bounds.isEmpty)
            assertFalse(
                "Actionable bounds intersected separating hinge: action=$bounds hinge=$hinge",
                Rect.intersects(bounds, hinge),
            )
        }
    }

    private fun exerciseTalkBackTraversalAndActivation(rootLabels: List<String>) {
        val description = if (rootLabels == ARABIC_ROOTS) "الوجهات الرئيسية" else "Main destinations"
        val navigation = navigationBounds(description)
        val visited = mutableListOf<String>()
        rootLabels.forEach { expected ->
            val node = waitForAccessibilityActionNode(expected, navigation)
            if (!node.isAccessibilityFocused) {
                assertTrue(
                    "Could not place real TalkBack focus on '$expected'",
                    node.performAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS),
                )
            }
            visited += waitForAccessibilityFocusedRoot(rootLabels, expected, navigation)
        }
        assertEquals("TalkBack did not traverse the real root semantics in order", rootLabels, visited)

        val target = rootLabels.last()
        assertFalse("TalkBack activation target was already selected", selectedRoot(rootLabels) == target)
        val targetNode = waitForAccessibilityActionNode(target, navigation)
        assertTrue(
            "Focused TalkBack root did not expose the platform click action",
            targetNode.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK },
        )
        assertTrue(
            "Platform accessibility activation failed for the TalkBack-focused root",
            targetNode.performAction(AccessibilityNodeInfo.ACTION_CLICK),
        )
        waitUntilSelected(target)
    }

    private fun waitForAccessibilityActionNode(
        text: String,
        navigation: Rect,
    ): AccessibilityNodeInfo {
        repeat(40) {
            accessibilityNodesWithExactText(text)
                .asSequence()
                .mapNotNull { node -> accessibilityActionAncestor(node, navigation) }
                .firstOrNull()
                ?.let { return it }
            SystemClock.sleep(250)
        }
        val activePackage = uiAutomation.rootInActiveWindow?.packageName
        val windowPackages = uiAutomation.windows.map { it.root?.packageName }
        throw AssertionError(
            "Could not resolve the TalkBack traversal start node '$text' in $navigation; " +
                "active=$activePackage windows=$windowPackages",
        )
    }

    private fun waitForAccessibilityFocusedRoot(
        rootLabels: List<String>,
        expected: String,
        navigation: Rect,
    ): String {
        var lastFocused: String? = null
        var lastBounds = emptyList<Rect>()
        repeat(40) {
            val focused = rootLabels.firstOrNull { root ->
                accessibilityNodesWithExactText(root)
                    .mapNotNull { node -> accessibilityActionAncestor(node, navigation) }
                    .any(AccessibilityNodeInfo::isAccessibilityFocused)
            }
            if (focused == expected) return focused
            if (focused != null) {
                lastFocused = focused
                lastBounds = accessibilityNodesWithExactText(focused)
                    .mapNotNull { node -> accessibilityActionAncestor(node, navigation) }
                    .filter(AccessibilityNodeInfo::isAccessibilityFocused)
                    .map { node -> Rect().also(node::getBoundsInScreen) }
            }
            SystemClock.sleep(250)
        }
        throw AssertionError(
            "TalkBack never placed accessibility focus on '$expected'; " +
                "last focus was '$lastFocused' at $lastBounds",
        )
    }

    private fun accessibilityActionAncestor(
        node: AccessibilityNodeInfo,
        navigation: Rect,
    ): AccessibilityNodeInfo? {
        var candidate: AccessibilityNodeInfo? = node
        repeat(6) {
            val current = candidate ?: return null
            val bounds = Rect()
            current.getBoundsInScreen(bounds)
            if (
                Rect.intersects(bounds, navigation) &&
                (
                    current.isClickable ||
                        current.isFocusable ||
                        current.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK }
                )
            ) {
                return current
            }
            candidate = current.parent
        }
        return null
    }

    private fun accessibilityAppRoot(): AccessibilityNodeInfo? {
        val activeRoot = uiAutomation.rootInActiveWindow
        return activeRoot
            ?.takeIf { it.packageName?.toString() == DEBUG_PACKAGE }
            ?: uiAutomation.windows
                .asSequence()
                .mapNotNull { it.root }
                .firstOrNull { it.packageName?.toString() == DEBUG_PACKAGE }
    }

    private fun accessibilityNodesWithExactText(text: String): List<AccessibilityNodeInfo> {
        val root = accessibilityAppRoot() ?: return emptyList()
        val matches = mutableListOf<AccessibilityNodeInfo>()
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        while (pending.isNotEmpty()) {
            val node = pending.removeFirst()
            if (node.text?.toString() == text) matches += node
            repeat(node.childCount) { index ->
                node.getChild(index)?.let(pending::addLast)
            }
        }
        return matches
    }
    private fun exerciseSwitchAccessCompatibleNavigationAndActivation(
        manager: AccessibilityManager,
        expectedComponentName: ComponentName,
        rootLabels: List<String>,
    ) {
        val serviceInfo = manager
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .singleOrNull { info ->
                ComponentName(
                    info.resolveInfo.serviceInfo.packageName,
                    info.resolveInfo.serviceInfo.name,
                ) == expectedComponentName
            }
            ?: throw AssertionError("Switch Access service metadata was unavailable")
        assertTrue(
            "Switch Access cannot retrieve the app accessibility tree",
            serviceInfo.capabilities and
                AccessibilityServiceInfo.CAPABILITY_CAN_RETRIEVE_WINDOW_CONTENT != 0,
        )
        assertTrue(
            "Switch Access cannot receive physical switch key events",
            serviceInfo.capabilities and
                AccessibilityServiceInfo.CAPABILITY_CAN_REQUEST_FILTER_KEY_EVENTS != 0,
        )

        clickSelectableText(rootLabels.first())
        val description = if (rootLabels == ARABIC_ROOTS) "الوجهات الرئيسية" else "Main destinations"
        val navigation = navigationBounds(description)
        val actionableRoots = rootLabels.associateWith { label ->
            waitForAccessibilityActionNode(label, navigation)
        }
        val rootBounds = actionableRoots.mapValues { (_, node) ->
            Rect().also(node::getBoundsInScreen)
        }
        assertEquals(
            "Switch Access roots did not expose independent actionable regions",
            rootLabels.size,
            rootBounds.values.toSet().size,
        )
        actionableRoots.forEach { (label, node) ->
            assertTrue("Switch Access root '$label' was disabled", node.isEnabled)
            if (label != rootLabels.first()) {
                assertTrue(
                    "Switch Access root '$label' did not expose the platform click action",
                    node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_CLICK },
                )
            }
            assertTrue(
                "Switch Access root '$label' escaped the navigation region",
                Rect.intersects(navigation, rootBounds.getValue(label)),
            )
        }

        val target = rootLabels[1]
        assertTrue(
            "Platform activation failed for the Switch Access-compatible '$target' root",
            actionableRoots.getValue(target).performAction(AccessibilityNodeInfo.ACTION_CLICK),
        )
        waitUntilSelected(target)
        assertEquals(
            "Switch Access-compatible activation selected the wrong root",
            target,
            selectedRoot(rootLabels),
        )
    }

    private fun selectedRoot(rootLabels: List<String>): String? = rootLabels.firstOrNull { root ->
        selectableNodes(root).any { it.isSelected || it.isChecked }
    }



    private fun assertSpatialTraversal(rootLabels: List<String>, keyCode: Int) {
        clickSelectableText(rootLabels.first())
        focusFirstRoot(rootLabels)
        val visited = mutableListOf<String>()
        repeat(rootLabels.size) {
            visited += waitForFocusedRoot(rootLabels)
            if (it < rootLabels.lastIndex) {
                device.pressKeyCode(keyCode)
                device.waitForIdle()
            }
        }
        assertEquals("D-pad traversal did not follow installed spatial order", rootLabels, visited)
    }

    private fun focusFirstRoot(rootLabels: List<String>) {
        if (focusedRoot(rootLabels) == rootLabels.first()) return
        repeat(rootLabels.size + 16) {
            device.pressKeyCode(KeyEvent.KEYCODE_TAB)
            device.waitForIdle()
            if (focusedRoot(rootLabels) == rootLabels.first()) return
        }
        throw AssertionError("Keyboard Tab never reached the first root in the traversal group")
    }

    private fun waitForFocusedRoot(rootLabels: List<String>): String {
        repeat(40) {
            focusedRoot(rootLabels)?.let { return it }
            SystemClock.sleep(250)
        }
        throw AssertionError("No root destination exposed deterministic keyboard focus")
    }

    private fun focusedRoot(rootLabels: List<String>): String? = rootLabels.firstOrNull { root ->
        selectableNodes(root).any { node ->
            runCatching { node.isFocused }.getOrDefault(false)
        }
    }

    private fun selectLanguage(control: LanguageControl) {
        openAppearanceSettings()
        selectLanguageOption(listOf(control.optionLabel))
        device.pressBack()
        waitForText(if (control.layoutDirection == View.LAYOUT_DIRECTION_RTL) "الإعدادات" else "Settings")
        device.pressBack()
        waitForRootNavigation(control.navigationDescription)
        control.roots.forEach(::waitForText)
    }

    private fun assertPermissionState(expected: MediaPermissionState) {
        val external = hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
        val images = hasPermission(Manifest.permission.READ_MEDIA_IMAGES)
        val videos = hasPermission(Manifest.permission.READ_MEDIA_VIDEO)
        val selected = Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
            hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        when (expected) {
            MediaPermissionState.REVOKED -> {
                assertFalse("Legacy media permission unexpectedly remained granted", external)
                assertFalse("Image permission unexpectedly remained granted", images)
                assertFalse("Video permission unexpectedly remained granted", videos)
                assertFalse("Selected-media permission unexpectedly remained granted", selected)
            }
            MediaPermissionState.FULL -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                assertTrue("Full image permission was not granted externally", images)
                assertTrue("Full video permission was not granted externally", videos)
            } else {
                assertTrue("Legacy full media permission was not granted externally", external)
            }
            MediaPermissionState.SELECTED -> {
                assertFalse("Selected-only control unexpectedly had full image permission", images)
                assertFalse("Selected-only control unexpectedly had full video permission", videos)
                assertTrue("Selected-only media permission was not granted externally", selected)
            }
        }
    }

    private fun assertRevokedRootSurfaces() {
        ROOTS.forEach { root ->
            clickSelectableText(root)
            waitUntilSelected(root)
            waitForNonSelectableTitle(root)
            waitForText(PERMISSION_TITLE)
            val action = waitForAnyActionableText(PERMISSION_ACTION)
            assertTrue("Permission CTA for $root had no visible geometry", !action.visibleBounds.isEmpty)
            waitForText(PERMISSION_MESSAGE)
            FAKE_EMPTY_BODIES.forEach { body ->
                assertFalse("Revoked $root invented empty body '$body'", device.hasText(body))
            }
        }
    }

    private fun assertGrantedRootChromeHasNoInventedBody() {
        ROOTS.forEach { root ->
            clickSelectableText(root)
            waitUntilSelected(root)
            waitForNonSelectableTitle(root)
            SystemClock.sleep(250)
            assertFalse("Granted $root still showed the permission title", device.hasText(PERMISSION_TITLE))
            assertFalse("Granted $root still showed the permission CTA", device.hasText(PERMISSION_ACTION))
            assertFalse("Granted $root still showed the permission explanation", device.hasText(PERMISSION_MESSAGE))
            FAKE_EMPTY_BODIES.forEach { body ->
                assertFalse("Granted $root invented empty body '$body' without Stage 1 authority", device.hasText(body))
            }
        }
    }

    private fun hasPermission(permission: String): Boolean =
        instrumentation.targetContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    private fun waitForNonSelectableTitle(text: String): UiObject2 {
        repeat(40) {
            device.findObjects(By.text(text))
                .firstOrNull { selectableAncestor(it) == null && !it.visibleBounds.isEmpty }
                ?.let { return it }
            SystemClock.sleep(250)
        }
        throw AssertionError("Non-selectable title '$text' did not become visible")
    }

    private fun waitForResumedActivity() {
        repeat(40) {
            device.waitForIdle()
            if (scenario.state == Lifecycle.State.RESUMED && device.currentPackageName == DEBUG_PACKAGE) return
        }
        throw AssertionError("Installed Activity did not settle in RESUMED after recreation")
    }

    private fun waitForAnyRootNavigation() {
        repeat(40) {
            if (device.hasObject(By.desc("Main destinations")) ||
                device.hasObject(By.desc("الوجهات الرئيسية"))
            ) return
            SystemClock.sleep(250)
        }
        throw AssertionError("Installed root navigation did not become visible in either locale")
    }

    private fun waitForRootNavigation(description: String = "Main destinations") {
        device.wait(Until.findObject(By.desc(description)), TIMEOUT_MILLIS)
            ?: throw AssertionError("Root navigation '$description' did not become actionable")
    }

    private fun returnToRoot() {
        repeat(8) {
            val hasSettingsAction = device.hasObject(By.desc("Settings")) ||
                device.hasObject(By.desc("الإعدادات"))
            val hasNavigation = device.hasObject(By.desc("Main destinations")) ||
                device.hasObject(By.desc("الوجهات الرئيسية"))
            if (hasSettingsAction && hasNavigation) return
            device.pressBack()
            device.wait(
                Until.hasObject(By.desc(Pattern.compile("^(?:Main destinations|الوجهات الرئيسية)$"))),
                2_000,
            )
            device.waitForIdle()
        }
        throw AssertionError("Could not pop the installed secondary stack back to its retained root")
    }

    private fun waitForAnyText(vararg labels: String): UiObject2 {
        repeat(40) {
            labels.forEach { label -> device.findObject(By.text(label))?.let { return it } }
            SystemClock.sleep(250)
        }
        throw AssertionError("None of ${labels.toList()} became visible")
    }

    private fun waitForAnyActionableText(vararg labels: String): UiObject2 =
        findAnyActionableText(TIMEOUT_MILLIS, *labels)
            ?: throw AssertionError("None of ${labels.toList()} exposed an actionable parent")

    private fun waitForAnySelectableText(vararg labels: String): UiObject2 {
        repeat(40) {
            labels.forEach { label ->
                device.findObjects(By.text(label)).forEach { node ->
                    selectableAncestor(node)?.let { return it }
                }
            }
            SystemClock.sleep(250)
        }
        throw AssertionError("None of ${labels.toList()} exposed selectable semantics")
    }

    private fun findAnyActionableText(timeout: Long, vararg labels: String): UiObject2? {
        val deadline = SystemClock.uptimeMillis() + timeout
        do {
            labels.forEach { label ->
                device.findObjects(By.text(label)).forEach { node ->
                    clickableAncestor(node)?.let { return it }
                }
            }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        return null
    }

    private fun clickableAncestor(node: UiObject2): UiObject2? {
        var candidate: UiObject2? = node
        repeat(6) {
            val current = candidate ?: return null
            if (runCatching { current.isClickable }.getOrDefault(false)) return current
            candidate = runCatching { current.parent }.getOrNull()
        }
        return null
    }

    private fun selectedSemanticOption(
        options: Map<String, List<String>>,
        fallbackSemantic: String? = null,
    ): String {
        options.forEach { (semantic, labels) ->
            labels.forEach { label ->
                findWithScrolling(label)
                if (selectableNodes(label).any { it.isSelected || it.isChecked }) return semantic
            }
        }
        return fallbackSemantic
            ?: throw AssertionError("None of ${options.keys} exposed selected/checked setting semantics")
    }

    private fun selectSetting(semantic: String) {
        if (semantic == "Locale: System") {
            selectLanguageOption(listOf("System", "النظام"))
            return
        }
        if (semantic == "Theme: System") {
            clickSettingOptionInSection(listOf("Theme", "السمة"), listOf("System", "النظام"))
            return
        }
        val allOptions = LOCALE_LABELS + THEME_LABELS + PALETTE_LABELS
        val labels = allOptions[semantic]
            ?: allOptions.values.firstOrNull { semantic in it }
            ?: error("Unknown setting semantic '$semantic'")
        fun selectedAndEnabled(): Boolean = labels.any { label ->
            selectableNodes(label).any { node ->
                (node.isSelected || node.isChecked) && node.isEnabled
            }
        }
        repeat(40) {
            if (selectedAndEnabled()) return
            val target = labels.firstNotNullOfOrNull { label ->
                findWithScrolling(label)
                selectableNodes(label).firstOrNull { it.isClickable && it.isEnabled }
            }
            if (target != null) {
                runCatching { target.click() }
                .onSuccess {
                    device.waitForIdle()
                    waitForResumedActivity()
                }
            }
            SystemClock.sleep(250)
        }
        throw AssertionError("Setting '$semantic' never exposed enabled selected/checked semantics")
    }

    private fun clickSettingOptionInSection(sectionLabels: List<String>, optionLabels: List<String>) {
        sectionLabels.forEach { sectionLabel ->
            findWithScrolling(sectionLabel)?.let { heading ->
                val option = optionLabels
                    .flatMap { device.findObjects(By.text(it)) }
                    .mapNotNull(::selectableAncestor)
                    .filter { it.visibleCenter.y > heading.visibleCenter.y }
                    .minByOrNull { it.visibleCenter.y }
                if (option != null) {
                    if (!option.isSelected && !option.isChecked) option.click()
                    waitForResumedActivity()
                    if (optionLabels.any { label ->
                            selectableNodes(label).any { it.isSelected || it.isChecked }
                        }
                    ) return
                }
            }
        }
        throw AssertionError("Could not select ${optionLabels.first()} in the ${sectionLabels.first()} section")
    }

    private fun setZeroAnimations() {
        ANIMATION_KEYS.forEach { putSetting("global", it, "0") }
    }

    private fun waitUntilSelected(text: String) {
        repeat(40) {
            if (selectableNodes(text).any { it.isSelected || it.isChecked }) return
            SystemClock.sleep(250)
        }
        throw AssertionError("Node '$text' never exposed selected/checked semantics")
    }

    private fun clickAnyText(vararg labels: String) {
        labels.forEach { label ->
            findVisible(label, 500)?.let { clickTarget(it).click(); device.waitForIdle(); return }
        }
        labels.forEach { label ->
            findWithScrolling(label)?.let { clickTarget(it).click(); device.waitForIdle(); return }
        }
        throw AssertionError("None of ${labels.toList()} was visible or reachable")
    }

    private fun clickText(text: String) {
        val node = findVisible(text, 1_000) ?: findWithScrolling(text)
        assertNotNull("Text '$text' was not visible or reachable", node)
        clickTarget(node!!).click()
        device.waitForIdle()
    }

    private fun clickSelectableText(text: String) {
        repeat(40) {
            val nodes = selectableNodes(text)
            nodes.firstOrNull { node ->
                runCatching { node.isSelected || node.isChecked }.getOrDefault(false)
            }?.let { return }

            nodes.firstOrNull { node ->
                runCatching { node.isClickable }.getOrDefault(false)
            }?.let { node ->
                node.click()
                device.waitForIdle()
                waitUntilSelected(text)
                return
            }
            SystemClock.sleep(250)
        }
        throw AssertionError("Selectable node '$text' did not become visible")
    }

    private fun selectableNode(text: String): UiObject2 =
        selectableNodes(text).firstOrNull()
            ?: throw AssertionError("Selectable parent for '$text' did not become visible")

    private fun selectableNodes(text: String): List<UiObject2> = device.findObjects(By.text(text))
        .mapNotNull(::selectableAncestor)
        .distinctBy { it.visibleBounds }

    private fun selectableAncestor(node: UiObject2): UiObject2? {
        var candidate: UiObject2? = node
        repeat(5) {
            val current = candidate ?: return null
            val selectable = runCatching {
                current.isFocusable &&
                    (current.isClickable || current.isSelected || current.isChecked)
            }.getOrElse { return null }
            if (selectable) return current
            candidate = runCatching { current.parent }.getOrElse { return null }
        }
        return null
    }


    private fun clickTarget(node: UiObject2): UiObject2 {
        var candidate: UiObject2? = node
        repeat(5) {
            val current = candidate ?: return node
            if (current.isClickable) return current
            candidate = current.parent
        }
        return node
    }

    private fun navigationBounds(description: String = "Main destinations"): Rect =
        device.wait(Until.findObject(By.desc(description)), TIMEOUT_MILLIS)
            ?.visibleBounds
            ?: throw AssertionError("Installed navigation region '$description' did not expose bounds")

    private fun waitForText(text: String, timeout: Long = TIMEOUT_MILLIS): UiObject2 =
        device.wait(Until.findObject(By.text(text)), timeout)
            ?: throw AssertionError("Text '$text' did not become visible")

    private fun waitForOptionalTextToDisappear(text: String): Boolean {
        val appeared = device.wait(Until.hasObject(By.text(text)), 1_000)
        if (!appeared) return false
        assertTrue("Text '$text' did not disappear", device.wait(Until.gone(By.text(text)), EXPORT_TIMEOUT_MILLIS))
        return device.hasObject(By.text(text))
    }

    private fun UiDevice.hasText(text: String): Boolean = hasObject(By.text(text))

    private fun findVisible(text: String, timeout: Long): UiObject2? =
        device.wait(Until.findObject(By.text(text)), timeout)

    private fun findWithScrolling(text: String): UiObject2? {
        device.findObject(By.text(text))?.let { return it }
        runCatching {
            UiScrollable(UiSelector().scrollable(true))
                .apply { setAsVerticalList() }
                .scrollIntoView(UiSelector().text(text))
        }
        device.findObject(By.text(text))?.let { return it }
        repeat(16) {
            val scrollable = largestScrollable() ?: return null
            val bounds = scrollable.visibleBounds
            if (!bounds.isEmpty) {
                device.swipe(
                    bounds.centerX(),
                    bounds.bottom - 2,
                    bounds.centerX(),
                    bounds.top + 2,
                    20,
                )
                device.waitForIdle()
                device.findObject(By.text(text))?.let { return it }
            }
        }
        repeat(16) {
            val scrollable = largestScrollable() ?: return null
            val bounds = scrollable.visibleBounds
            if (!bounds.isEmpty) {
                device.swipe(
                    bounds.centerX(),
                    bounds.top + 2,
                    bounds.centerX(),
                    bounds.bottom - 2,
                    20,
                )
                device.waitForIdle()
                device.findObject(By.text(text))?.let { return it }
            }
        }
        return null
    }

    private fun largestScrollable(): UiObject2? =
        device.findObjects(By.scrollable(true)).maxByOrNull { node ->
            runCatching { node.visibleBounds.let { it.width() * it.height() } }.getOrDefault(-1)
        }

    private fun assertTextsReachableInCurrentScroll(labels: List<String>) {
        val remaining = labels.toMutableSet()
        repeat(24) {
            remaining.removeAll { label -> device.hasObject(By.text(label)) }
            if (remaining.isEmpty()) return
            val scrollable = device.findObjects(By.scrollable(true))
                .maxByOrNull { node ->
                    runCatching { node.visibleBounds.let { it.width() * it.height() } }.getOrDefault(-1)
                }
                ?: throw AssertionError("Scrollable content disappeared while seeking $remaining")
            val bounds = runCatching { scrollable.visibleBounds }.getOrElse {
                throw AssertionError("Scrollable content became stale while seeking $remaining")
            }
            if (bounds.isEmpty) {
                throw AssertionError("Scrollable content had invalid bounds $bounds while seeking $remaining")
            }
            runCatching { scrollable.scroll(Direction.DOWN, 0.25f) }
            device.waitForIdle()
        }
        val visibleText = device.findObjects(By.clazz("android.widget.TextView"))
            .mapNotNull { node -> runCatching { node.text }.getOrNull() }
        throw AssertionError("Diagnostic export contract rows were not reachable: $remaining; visible=$visibleText")
    }

    private fun externalAppLocales(): String {
        assertTrue(
            "Platform App Languages are unavailable below API 33",
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
        )
        val output = shell("cmd locale get-app-locales $DEBUG_PACKAGE --user 0")
        val tags = Regex("""\[([^\]]*)]""")
            .findAll(output)
            .lastOrNull()
            ?.groupValues
            ?.get(1)
            ?.trim()
            ?: throw AssertionError("Could not parse platform App Languages from: $output")
        normalizedLocaleTags(tags)
        return tags
    }

    private fun setExternalAppLocales(tags: String) {
        assertTrue(
            "Platform App Languages are unavailable below API 33",
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
        )
        val normalized = normalizedLocaleTags(tags)
        val localeArgument = normalized.takeIf(String::isNotEmpty)
            ?.let { " --locales $it" }
            .orEmpty()
        shell("cmd locale set-app-locales $DEBUG_PACKAGE --user 0$localeArgument")
    }

    private fun normalizedLocaleTags(tags: String): String {
        val compact = tags.split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)
            .joinToString(",")
        assertTrue(
            "Unsafe or malformed platform locale list '$tags'",
            compact.matches(Regex("""[A-Za-z0-9-]*(,[A-Za-z0-9-]+)*""")),
        )
        return compact.lowercase(Locale.ROOT)
    }

    private fun preferenceStore(): PreferenceStore {
        val store = AtomicReference<PreferenceStore>()
        onScenarioActivity { store.set(it.preferenceStore) }
        return requireNotNull(store.get())
    }

    private fun currentAppPreferences(): AppPreferences = runBlocking {
        when (val state = preferenceStore().state.first { it !is PreferenceLoadState.Loading }) {
            is PreferenceLoadState.Ready -> state.preferences
            is PreferenceLoadState.Failed -> {
                throw AssertionError("Preference authority failed: ${state.failure}")
            }
            PreferenceLoadState.Loading -> error("Filtered loading state")
        }
    }

    private fun waitForSettingsSearchInput(): UiObject2 =
        device.wait(
            Until.findObject(By.clazz("android.widget.EditText")),
            TIMEOUT_MILLIS,
        ) ?: throw AssertionError("Settings search field did not become editable")
    private fun clickSettingsBackButton(description: String) {
        device.wait(Until.findObject(By.desc(description)), TIMEOUT_MILLIS)
            ?.click()
            ?: throw AssertionError("Settings Back '$description' did not become actionable")
    }

    private fun waitForFocusedText(text: String) {
        repeat(40) {
            if (accessibilityNodesWithExactText(text).any(::isSelfOrAncestorFocused)) return
            SystemClock.sleep(250)
        }
        throw AssertionError("Settings target '$text' did not receive input focus")
    }

    private fun isSelfOrAncestorFocused(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isFocused) return true
            current = current.parent
        }
        return false
    }


    private fun waitForGridPreferences(
        compact: TimelineGridColumnChoice,
        expanded: TimelineGridColumnChoice,
    ): AppPreferences = awaitPreferences(
        description = "grid preferences $compact/$expanded",
    ) { preferences ->
        preferences.compactTimelineGridColumns == compact &&
            preferences.expandedTimelineGridColumns == expanded
    }

    private fun assertPersistedLocale(expected: AppLocale) {
        awaitPreferences(description = "platform App Languages authority $expected") { preferences ->
            preferences.locale == expected
        }
    }

    private fun awaitPreferences(
        description: String,
        predicate: (AppPreferences) -> Boolean,
    ): AppPreferences = runBlocking {
        val store = preferenceStore()
        try {
            val loaded = withTimeout(TIMEOUT_MILLIS) {
                store.state.first { state ->
                    when (state) {
                        PreferenceLoadState.Loading -> false
                        is PreferenceLoadState.Ready -> predicate(state.preferences)
                        is PreferenceLoadState.Failed -> {
                            throw AssertionError(
                                "Preference authority failed while awaiting $description: " +
                                    state.failure,
                            )
                        }
                    }
                }
            }
            (loaded as PreferenceLoadState.Ready).preferences
        } catch (_: TimeoutCancellationException) {
            throw AssertionError("Timed out awaiting $description")
        }
    }


    private fun setting(namespace: String, key: String): String =
        shell("settings get $namespace $key").trim()
    private fun expectedAccessibilityComponents(argument: String): Set<ComponentName> {
        val raw = InstrumentationRegistry.getArguments().getString(argument)
            ?: throw AssertionError("Host omitted required instrumentation argument $argument")
        return if (raw == NO_ACCESSIBILITY_COMPONENTS_ARGUMENT) {
            emptySet()
        } else {
            accessibilityComponents(raw, "instrumentation argument $argument")
        }
    }

    private fun accessibilityComponents(raw: String, source: String): Set<ComponentName> {
        val compact = raw.trim()
        if (compact.isEmpty() || compact == "null") return emptySet()
        val flattened = compact.split(':')
        val components = flattened.map { value ->
            value.takeIf(String::isNotBlank)
                ?.let(ComponentName::unflattenFromString)
                ?: throw AssertionError("Unparseable accessibility component '$value' in $source")
        }
        val unique = components.toSet()
        assertEquals("Duplicate accessibility components in $source", components.size, unique.size)
        return unique
    }

    private fun boundAccessibilityComponents(manager: AccessibilityManager): Set<ComponentName> {
        val components = manager
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .map { info ->
                ComponentName(
                    info.resolveInfo.serviceInfo.packageName,
                    info.resolveInfo.serviceInfo.name,
                )
            }
        val unique = components.toSet()
        assertEquals("Platform returned duplicate bound accessibility components", components.size, unique.size)
        return unique
    }

    private fun flattenedComponents(components: Set<ComponentName>): String =
        components.map(ComponentName::flattenToShortString).sorted().joinToString(prefix = "[", postfix = "]")


    private fun putSetting(namespace: String, key: String, value: String) {
        if (value == "null" || value.isEmpty()) {
            shell("settings delete $namespace $key")
        } else {
            shell("settings put $namespace $key $value")
        }
    }

    private fun findContainingWithScrolling(text: String): UiObject2? {
        device.findObject(By.textContains(text))?.let { return it }
        val initialScrollables = device.findObjects(By.scrollable(true))
        if (initialScrollables.isEmpty()) return null
        repeat(8) {
            initialScrollables.forEach { runCatching { it.scroll(Direction.UP, 0.9f) } }
            device.waitForIdle()
        }
        repeat(12) {
            device.findObject(By.textContains(text))?.let { return it }
            val scrollables = device.findObjects(By.scrollable(true))
            if (scrollables.isEmpty()) return null
            scrollables.forEach { runCatching { it.scroll(Direction.DOWN, 0.75f) } }
            device.waitForIdle()
        }
        return device.findObject(By.textContains(text))
    }


    private fun shell(command: String): String {
        val output = device.executeShellCommand(command)
        check(!output.contains("error", ignoreCase = true) && !output.contains("denied", ignoreCase = true)) {
            "Device rejected '$command': $output"
        }
        return output
    }

    private data class DisplayMatrixCell(
        val label: String,
        val orientation: Int,
        val densityDpi: Int,
        val expectedWidthDp: Int,
        val expectedHeightDp: Int,
    )

    private data class DisplayConfigurationSnapshot(
        val orientation: Int,
        val densityDpi: Int,
        val widthDp: Int,
        val heightDp: Int,
        val expectedWidthDp: Int,
        val expectedHeightDp: Int,
    )

    private data class LanguageControl(
        val optionLabel: String,
        val roots: List<String>,
        val navigationDescription: String,
        val layoutDirection: Int,
    )

    private data class PlatformLocaleControl(
        val tags: String,
        val locale: AppLocale,
        val roots: List<String>?,
        val navigationDescription: String?,
    )

    private data class AppearancePixels(
        val navigation: Int,
        val statusBar: Int,
        val appBar: Int,
        val selectedIndicator: Int,
        val geometry: AppearanceGeometry,
    )

    private data class AppearanceGeometry(
        val navigation: Rect,
        val rootItems: Map<String, Rect>,
    )

    private data class AppearanceRoleColors(
        val surfaceContainer: Int,
        val secondaryContainer: Int,
    )

    private class RenderedColorBucket {
        var count: Int = 0
            private set
        private var red: Int = 0
        private var green: Int = 0
        private var blue: Int = 0

        fun add(color: Int) {
            count += 1
            red += Color.red(color)
            green += Color.green(color)
            blue += Color.blue(color)
        }

        fun averageColor(): Int = Color.rgb(red / count, green / count, blue / count)
    }

    private enum class MediaPermissionState { REVOKED, FULL, SELECTED }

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

    private companion object {
        const val DEBUG_PACKAGE = "com.mudlej.mjgallery.debug"
        const val TIMEOUT_MILLIS = 10_000L
        const val EXPORT_TIMEOUT_MILLIS = 30_000L
        const val BASE_DENSITY_DPI = 160
        const val CONFIGURATION_DIMENSION_TOLERANCE_DP = 2
        const val CONFIGURATION_HEIGHT_TOLERANCE_DP = 26
        const val CONFIGURATION_POLL_INTERVAL_MILLIS = 100L
        const val ROW_TOLERANCE_PX = 12
        const val PREFERRED_TOUCH_TARGET_DP = 48f
        const val TOUCH_TARGET_TOLERANCE_PX = 2f
        const val MIN_RENDERED_CONTRAST = 4.5
        const val MIN_RENDERED_FOREGROUND_PIXELS = 8
        const val ANIMATED_PIXEL_DELTA = 4
        const val MIN_ANIMATED_CHANGED_PIXELS = 20
        const val MAX_ATOMIC_ROUTE_CHANGED_PIXELS = 2_000
        const val APPEARANCE_PROBE_INSET_PX = 5
        const val APPEARANCE_PROBE_RADIUS_PX = 2
        const val APPEARANCE_CAPTURE_ATTEMPTS = 40
        const val APPEARANCE_CAPTURE_INTERVAL_MILLIS = 100L
        const val ROLE_COLOR_TOLERANCE = 10
        const val APP_BAR_COLOR_TOLERANCE = 32
        const val CHROME_MATCH_TOLERANCE = 2
        val VIOLET_LIGHT_SURFACE_CONTAINER = 0xfff2ecf4.toInt()
        val VIOLET_LIGHT_SECONDARY_CONTAINER = 0xffe8def8.toInt()
        val NAMED_APPEARANCE_ROLES = mapOf(
            "Violet/Light" to AppearanceRoleColors(0xfff2ecf4.toInt(), 0xffe8def8.toInt()),
            "Violet/Dark" to AppearanceRoleColors(0xff211f24.toInt(), 0xff4a4458.toInt()),
            "Indigo/Light" to AppearanceRoleColors(0xffefedf4.toInt(), 0xffe0e1f9.toInt()),
            "Indigo/Dark" to AppearanceRoleColors(0xff1f1f25.toInt(), 0xff434659.toInt()),
            "Blue/Light" to AppearanceRoleColors(0xffededf4.toInt(), 0xffdbe2f9.toInt()),
            "Blue/Dark" to AppearanceRoleColors(0xff1e1f25.toInt(), 0xff3f4759.toInt()),
            "Ocean/Light" to AppearanceRoleColors(0xffe9eff0.toInt(), 0xffcde7ec.toInt()),
            "Ocean/Dark" to AppearanceRoleColors(0xff1b2122.toInt(), 0xff334b4f.toInt()),
            "Teal/Light" to AppearanceRoleColors(0xffe9efec.toInt(), 0xffcde8e1.toInt()),
            "Teal/Dark" to AppearanceRoleColors(0xff1a211f.toInt(), 0xff334b47.toInt()),
            "Forest/Light" to AppearanceRoleColors(0xffedefe5.toInt(), 0xffd8e7cb.toInt()),
            "Forest/Dark" to AppearanceRoleColors(0xff1d211a.toInt(), 0xff3e4a35.toInt()),
            "Lime/Light" to AppearanceRoleColors(0xfff0eee2.toInt(), 0xffe2e5c2.toInt()),
            "Lime/Dark" to AppearanceRoleColors(0xff1f2018.toInt(), 0xff45492f.toInt()),
            "Amber/Light" to AppearanceRoleColors(0xfff8ecdf.toInt(), 0xfff8dfbb.toInt()),
            "Amber/Dark" to AppearanceRoleColors(0xff241f17.toInt(), 0xff54442a.toInt()),
            "Orange/Light" to AppearanceRoleColors(0xfffbebe1.toInt(), 0xffffdcc3.toInt()),
            "Orange/Dark" to AppearanceRoleColors(0xff261e18.toInt(), 0xff5a422e.toInt()),
            "Red/Light" to AppearanceRoleColors(0xfffceae7.toInt(), 0xffffdad5.toInt()),
            "Red/Dark" to AppearanceRoleColors(0xff271d1c.toInt(), 0xff5d3f3b.toInt()),
            "Rose/Light" to AppearanceRoleColors(0xfffaeaed.toInt(), 0xffffd9e2.toInt()),
            "Rose/Dark" to AppearanceRoleColors(0xff261d20.toInt(), 0xff5a3f47.toInt()),
        )
        const val TALKBACK_SERVICE = "com.google.android.marvin.talkback/.TalkBackService"
        const val SWITCH_ACCESS_SERVICE =
            "com.google.android.accessibility.switchaccess/com.android.switchaccess.SwitchAccessService"
        const val EXPECTED_ACCESSIBILITY_SERVICE_ARGUMENT = "mjExpectedAccessibilityService"
        const val EXPECTED_ENABLED_ACCESSIBILITY_SERVICES_ARGUMENT =
            "mjExpectedEnabledAccessibilityServices"
        const val EXPECTED_BOUND_ACCESSIBILITY_SERVICES_ARGUMENT =
            "mjExpectedBoundAccessibilityServices"
        const val NO_ACCESSIBILITY_COMPONENTS_ARGUMENT = "@none"
        const val FINISH_AND_REMOVE_TASK_METHOD = "finishAndRemoveTargetTaskPreservingData"
        val ACCESSIBILITY_SERVICE_PROOF_METHODS = setOf(
            "verifyExactAccessibilityServiceState",
            "verifyRealAccessibilityServiceIsActive",
        )
        val ANIMATION_KEYS = listOf("window_animation_scale", "transition_animation_scale", "animator_duration_scale")
        val ROOTS = listOf("Timeline", "Albums", "Folders", "Memories", "Trash")
        val ARABIC_ROOTS = listOf("زمنيا", "الألبومات", "المجلدات", "الذكريات", "المهملات")
        val ROOT_LABELS = mapOf(
            "Timeline" to listOf("Timeline", "زمنيا"),
            "Albums" to listOf("Albums", "الألبومات"),
            "Folders" to listOf("Folders", "المجلدات"),
            "Memories" to listOf("Memories", "الذكريات"),
            "Trash" to listOf("Trash", "المهملات"),
        )
        val LOCALE_LABELS = mapOf(
            "English" to listOf("English"),
            "Arabic" to listOf("العربية"),
        )
        val THEME_LABELS = mapOf(
            "Light" to listOf("Light", "فاتح"),
            "Dark" to listOf("Dark", "داكن"),
        )
        val NAMED_PALETTE_LABELS =
            listOf("Violet", "Indigo", "Blue", "Ocean", "Teal", "Forest", "Lime", "Amber", "Orange", "Red", "Rose")
        val ALL_PALETTE_LABELS = listOf("Dynamic") + NAMED_PALETTE_LABELS
        val ALL_PALETTE_LABELS_ARABIC =
            listOf(
                "ديناميكية",
                "بنفسجي",
                "نيلي",
                "أزرق",
                "محيطي",
                "فيروزي",
                "غابي",
                "ليموني",
                "كهرماني",
                "برتقالي",
                "أحمر",
                "وردي",
            )
        val PALETTE_LABELS = mapOf(
            "Dynamic" to listOf("Dynamic", "ديناميكية"),
            "Violet" to listOf("Violet", "بنفسجي"),
            "Indigo" to listOf("Indigo", "نيلي"),
            "Blue" to listOf("Blue", "أزرق"),
            "Ocean" to listOf("Ocean", "محيطي"),
            "Teal" to listOf("Teal", "فيروزي"),
            "Forest" to listOf("Forest", "غابي"),
            "Lime" to listOf("Lime", "ليموني"),
            "Amber" to listOf("Amber", "كهرماني"),
            "Orange" to listOf("Orange", "برتقالي"),
            "Red" to listOf("Red", "أحمر"),
            "Rose" to listOf("Rose", "وردي"),
        )
        val REMOVED_APPEARANCE_LABELS_ENGLISH = listOf(
            "MJ pinned",
            "Pinned color",
            "Choose a stable color that is used in both bright and dim themes.",
            "Navigation surface",
            "Live",
            "Frosted",
            "Live effects automatically use the geometrically identical frosted surface when contrast or performance requires it.",
        )
        val REMOVED_APPEARANCE_LABELS_ARABIC = listOf(
            "مثبتة لمعرض إم جي",
            "اللون المثبت",
            "اختر لونا ثابتا يستخدم في السمتين الفاتحة والداكنة.",
            "سطح التنقل",
            "حي",
            "مصنفر",
            "تستخدم التأثيرات الحية تلقائيا السطح المصنفر المطابق هندسيا عندما يتطلب التباين أو الأداء ذلك.",
        )
        const val PERMISSION_TITLE = "Photo and video access needed"
        const val PERMISSION_MESSAGE = "Choose which photos and videos MJ Gallery may show."
        const val PERMISSION_ACTION = "Change photo and video access"
        val FAKE_EMPTY_BODIES = listOf(
            "No accessible media",
            "Your selected set is empty",
            "No milestones today",
            "Trash is empty",
        )
        val ROOT_FINAL_STATES = mapOf(
            "Timeline" to listOf("Photo and video access needed", "No accessible media"),
            "Albums" to listOf("Photo and video access needed", "No accessible media", "Your selected set is empty"),
            "Folders" to listOf("Photo and video access needed", "No accessible media", "Your selected set is empty"),
            "Memories" to listOf("Photo and video access needed", "No milestones today"),
            "Trash" to listOf("Photo and video access needed", "Trash is empty"),
        )
        val INCLUDED_EXPORT_ROWS = listOf(
            "Human-readable export manifest",
            "Structured, redacted diagnostic events",
            "Sanitized process-exit evidence",
            "Unresolved operation phases",
            "Allowlisted device, app, and build facts",
            "Included and excluded category declaration",
        )
        val EXCLUDED_EXPORT_ROWS = listOf(
            "Media bytes",
            "Thumbnails and previews",
            "Filenames",
            "File paths",
            "Content URIs",
            "Captions",
            "Search text",
            "User-entered text",
            "Media metadata values",
            "Exception messages",
            "Clipboard content",
            "Share targets",
            "Raw system traces",
            "Raw MediaKey material",
            "Raw HMAC key material",
        )
    }
}
