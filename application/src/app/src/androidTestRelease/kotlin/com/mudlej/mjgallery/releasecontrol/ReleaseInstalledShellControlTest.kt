package com.mudlej.mjgallery.releasecontrol

import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.res.Configuration
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.WindowInsets
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.MainActivity
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.preferences.AppLocale
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReleaseInstalledShellControlTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device by lazy(LazyThreadSafetyMode.NONE) { UiDevice.getInstance(instrumentation) }
    private lateinit var scenario: ActivityScenario<MainActivity>
    private lateinit var originalPreferences: AppPreferences
    private lateinit var originalAppLocales: String
    private lateinit var originalFontScale: String
    private lateinit var originalAccelerometerRotation: String
    private lateinit var originalUserRotation: String
    private var originalSizeOverride: String? = null
    private var originalDensityOverride: String? = null
    private var mediaAccess: ReleaseMediaAccess? = null
    private lateinit var expectedSizeOverride: String

    @Test
    fun minifiedProductionShellRetainsRoutesResourcesAdaptiveSemanticsAndPreferences() {
        val target = instrumentation.targetContext
        assertEquals(PRODUCTION_PACKAGE, target.packageName)
        assertTrue(
            "release shell target must be non-debuggable",
            target.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE == 0,
        )
        assertTrue(
            "release shell control requires API 34 or newer",
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
        )

        captureExternalState()
        mediaAccess = ReleaseMediaAccess()
        launchProductionActivity()
        originalPreferences = currentPreferences()

        try {
            applyPortraitConfiguration(fontScale = "1.0")
            setExternalAppLocales("en")
            scenario.recreate()
            waitForResumedActivity()
            assertExactConfiguration(
                expectedFontScale = 1.0f,
                expectedLanguage = "en",
                expectedLayoutDirection = View.LAYOUT_DIRECTION_LTR,
            )
            assertShellSemantics(ENGLISH)
            assertSingleNavigationRow(ENGLISH.roots)
            assertHorizontalResourceOrder(ENGLISH.roots, leftToRight = true)

            ENGLISH.roots.forEach(::routeToAndAssertFeature)
            routeToAndAssertFeature("Memories")
            waitForPreferences { it.selectedRoot == RootDestination.MEMORIES }
            scenario.recreate()
            waitForResumedActivity()
            waitUntilSelected("Memories")
            waitForFeatureTitle("Memories")

            openSettings(ENGLISH)
            listOf("General", "App language", "العربية").forEach(::clickSettingOption)
            waitForResumedActivity()
            waitForText("العربية")
            waitForPreferences { it.locale == AppLocale.ARABIC }
            repeat(2) { device.pressBack() }
            waitForNavigation(ARABIC.navigationDescription)
            assertExactConfiguration(
                expectedFontScale = 1.0f,
                expectedLanguage = "ar",
                expectedLayoutDirection = View.LAYOUT_DIRECTION_RTL,
            )
            assertShellSemantics(ARABIC)
            assertSingleNavigationRow(ARABIC.roots)
            assertHorizontalResourceOrder(ARABIC.roots, leftToRight = false)
            routeToAndAssertFeature("المهملات")
            waitForPreferences { it.selectedRoot == RootDestination.TRASH }

            putSetting("system", "font_scale", "2.0")
            scenario.recreate()
            waitForResumedActivity()
            assertExactConfiguration(
                expectedFontScale = 2.0f,
                expectedLanguage = "ar",
                expectedLayoutDirection = View.LAYOUT_DIRECTION_RTL,
            )
            assertReflowedNavigationRows(ARABIC.roots)
            assertShellSemantics(ARABIC, settingsInToolbar = false)
            waitUntilSelected("المهملات")
            waitForFeatureTitle("المهملات")
        } finally {
            restoreState()
        }
    }

    private fun captureExternalState() {
        originalAppLocales = externalAppLocales()
        originalFontScale = setting("system", "font_scale")
        originalAccelerometerRotation = setting("system", "accelerometer_rotation")
        originalUserRotation = setting("system", "user_rotation")
        originalSizeOverride = Regex("""Override size: (\d+x\d+)""")
            .find(shell("wm size"))
            ?.groupValues
            ?.get(1)
        originalDensityOverride = Regex("""Override density: (\d+)""")
            .find(shell("wm density"))
            ?.groupValues
            ?.get(1)
    }

    private fun launchProductionActivity() {
        val launcherIntent = Intent(Intent.ACTION_MAIN)
            .setClassName(PRODUCTION_PACKAGE, MAIN_ACTIVITY)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        scenario = ActivityScenario.launch(launcherIntent)
        assertEquals(Lifecycle.State.RESUMED, scenario.state)
        waitForResumedActivity()
        scenario.onActivity { activity ->
            assertEquals(MAIN_ACTIVITY, activity.javaClass.name)
            assertEquals(PRODUCTION_PACKAGE, activity.packageName)
        }
    }

    private fun applyPortraitConfiguration(fontScale: String) {
        device.setOrientationPortrait()
        device.waitForIdle()
        expectedSizeOverride = if (device.isNaturalOrientation) "1080x1920" else "1920x1080"
        shell("wm density 420")
        shell("wm size $expectedSizeOverride")
        putSetting("system", "font_scale", fontScale)
        repeat(40) {
            val exactSize = shell("wm size").contains("Override size: $expectedSizeOverride")
            val exactDensity = effectiveDensityDpi() == 420
            if (exactSize && exactDensity) return
            SystemClock.sleep(250)
        }
        throw AssertionError("Device did not apply the exact release-shell display overrides")
    }

    private fun assertExactConfiguration(
        expectedFontScale: Float,
        expectedLanguage: String,
        expectedLayoutDirection: Int,
    ) {
        val observed = AtomicReference<Configuration>()
        val decorDirection = AtomicReference<Int>()
        val expectedWidthDp = AtomicReference<Int>()
        val expectedHeightDp = AtomicReference<Int>()
        scenario.onActivity { activity ->
            val configuration = activity.resources.configuration
            val density = activity.resources.displayMetrics.density
            val insets = requireNotNull(activity.window.decorView.rootWindowInsets) {
                "Stable release-shell insets were not observable"
            }.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
            )
            observed.set(Configuration(configuration))
            decorDirection.set(activity.window.decorView.layoutDirection)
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
            expectedWidthDp.set(EFFECTIVE_WIDTH_DP - excludedWidthDp)
            expectedHeightDp.set(EFFECTIVE_HEIGHT_DP - excludedHeightDp)
        }
        val configuration = observed.get()
        assertEquals(Configuration.ORIENTATION_PORTRAIT, configuration.orientation)
        assertEquals(420, configuration.densityDpi)
        assertEquals(expectedFontScale, configuration.fontScale, 0.01f)
        assertEquals(expectedLanguage, configuration.locales[0].language)
        assertEquals(expectedLayoutDirection, configuration.layoutDirection)
        assertEquals(expectedLayoutDirection, decorDirection.get())
        assertTrue(shell("wm size").contains("Override size: $expectedSizeOverride"))
        assertTrue(
            "Exact release-shell width did not reach the production Configuration",
            abs(configuration.screenWidthDp - expectedWidthDp.get()) <= CONFIGURATION_TOLERANCE_DP,
        )
        assertTrue(
            "Exact release-shell height did not reach the production Configuration",
            abs(configuration.screenHeightDp - expectedHeightDp.get()) <= CONFIGURATION_TOLERANCE_DP,
        )
        assertEquals(420, effectiveDensityDpi())
    }

    private fun assertShellSemantics(locale: LocaleShell, settingsInToolbar: Boolean = true) {
        val navigation = waitForNavigation(locale.navigationDescription)
        assertFalse("Navigation semantic region was empty", navigation.visibleBounds.isEmpty)
        locale.roots.forEach { label ->
            val nodes = selectableNodes(label)
            assertEquals("Root '$label' did not expose one independent selectable semantic node", 1, nodes.size)
            val node = nodes.single()
            assertTrue(
                "Root '$label' exposed neither click nor selected semantics",
                node.isClickable || node.isSelected || node.isChecked,
            )
            assertTrue("Root '$label' was not focusable", node.isFocusable)
            assertFalse("Root '$label' had empty semantic bounds", node.visibleBounds.isEmpty)
            assertTrue(
                "Root '$label' semantic bounds escaped the adaptive navigation region",
                navigation.visibleBounds.contains(node.visibleBounds),
            )
        }
        assertEquals(
            "Exactly one root destination must expose selected semantics",
            1,
            locale.roots.sumOf { label -> selectableNodes(label).count { it.isSelected || it.isChecked } },
        )
        if (settingsInToolbar) assertTrue("Localized Settings resource was missing", actionableDescription(locale.settingsLabel).isClickable)
    }

    private fun routeToAndAssertFeature(label: String) {
        clickSelectable(label)
        waitUntilSelected(label)
        waitForFeatureTitle(label)
    }

    private fun waitForFeatureTitle(label: String): UiObject2 {
        repeat(40) {
            device.findObjects(By.text(label))
                .firstOrNull { selectableAncestor(it) == null && !it.visibleBounds.isEmpty }
                ?.let { return it }
            SystemClock.sleep(250)
        }
        throw AssertionError("Release route '$label' did not render its independent feature title")
    }

    private fun openSettings(locale: LocaleShell) {
        actionableDescription(locale.settingsLabel).click()
        device.waitForIdle()
        waitForText(locale.settingsLabel)
    }

    private fun clickSettingOption(label: String) {
        val option = findWithScrolling(label)
            ?: throw AssertionError("Release Settings resource '$label' was absent")
        clickTarget(option).click()
        device.waitForIdle()
    }

    private fun assertSingleNavigationRow(labels: List<String>) {
        val rows = navigationRowCounts(labels)
        assertEquals("Normal-font adaptive navigation did not use its five-item row", listOf(5), rows)
    }

    private fun assertReflowedNavigationRows(labels: List<String>) {
        val rows = navigationRowCounts(labels)
        assertEquals("Large-font adaptive navigation did not reflow into 3 + 2 items", listOf(3, 2), rows)
    }

    private fun navigationRowCounts(labels: List<String>): List<Int> {
        val centers = labels.map { selectableNodes(it).single().visibleBounds.centerY() }.sorted()
        val rows = mutableListOf<MutableList<Int>>()
        centers.forEach { center ->
            val row = rows.firstOrNull { abs(it.first() - center) <= ROW_TOLERANCE_PX }
            if (row == null) rows += mutableListOf(center) else row += center
        }
        return rows.map(List<Int>::size).sortedDescending()
    }

    private fun assertHorizontalResourceOrder(labels: List<String>, leftToRight: Boolean) {
        val centers = labels.map { selectableNodes(it).single().visibleBounds.centerX() }
        val ordered = centers.zipWithNext().all { (first, second) ->
            if (leftToRight) first < second else first > second
        }
        assertTrue("Localized navigation resources did not follow the expected LTR/RTL order: $centers", ordered)
    }

    private fun currentPreferences(): AppPreferences {
        val store = preferenceStore()
        return runBlocking {
            when (val state = store.state.first { it !is PreferenceLoadState.Loading }) {
                is PreferenceLoadState.Ready -> state.preferences
                is PreferenceLoadState.Failed -> throw AssertionError("Release preferences could not be read: ${state.failure}")
                PreferenceLoadState.Loading -> error("Filtered loading preference state")
            }
        }
    }

    private fun waitForPreferences(predicate: (AppPreferences) -> Boolean): AppPreferences {
        repeat(40) {
            val preferences = currentPreferences()
            if (predicate(preferences)) return preferences
            SystemClock.sleep(250)
        }
        throw AssertionError("Release UI preference change was not durably observed in DataStore")
    }

    private fun preferenceStore(): PreferenceStore {
        val store = AtomicReference<PreferenceStore>()
        scenario.onActivity { store.set(it.preferenceStore) }
        return requireNotNull(store.get()) { "Production MainActivity did not expose its injected PreferenceStore" }
    }

    private fun restoreState() {
        val failures = mutableListOf<Throwable>()
        fun restore(label: String, action: () -> Unit) {
            try {
                action()
            } catch (failure: Throwable) {
                failures += AssertionError("Failed to restore $label").apply { initCause(failure) }
            }
        }

        if (::scenario.isInitialized && ::originalPreferences.isInitialized) {
            restore("release app preferences") {
                val store = preferenceStore()
                runBlocking {
                    store.updateNavigation(
                        originalPreferences.selectedRoot,
                        originalPreferences.secondaryRoutes,
                    ).fold(
                        { throw AssertionError("navigation restoration was rejected: $it") },
                        {},
                    )
                    store.updateLocale(originalPreferences.locale).fold(
                        { throw AssertionError("locale restoration was rejected: $it") },
                        {},
                    )
                    store.updateTheme(originalPreferences.theme).fold(
                        { throw AssertionError("theme restoration was rejected: $it") },
                        {},
                    )
                    store.updatePalette(originalPreferences.palette).fold(
                        { throw AssertionError("palette restoration was rejected: $it") },
                        {},
                    )
                    store.updateTimelineGridColumns(
                        TimelineGridProfile.COMPACT,
                        originalPreferences.compactTimelineGridColumns,
                    ).fold(
                        { throw AssertionError("compact grid restoration was rejected: $it") },
                        {},
                    )
                    store.updateTimelineGridColumns(
                        TimelineGridProfile.EXPANDED,
                        originalPreferences.expandedTimelineGridColumns,
                    ).fold(
                        { throw AssertionError("expanded grid restoration was rejected: $it") },
                        {},
                    )
                }
            }
        }
        if (::scenario.isInitialized) restore("production ActivityScenario") { scenario.close() }
        mediaAccess?.let { restore("media management") { it.close() } }
        if (::originalAppLocales.isInitialized) restore("platform App Languages") {
            setExternalAppLocales(originalAppLocales)
            assertEquals(normalizedLocaleTags(originalAppLocales), normalizedLocaleTags(externalAppLocales()))
        }
        restore("display size") { shell(originalSizeOverride?.let { "wm size $it" } ?: "wm size reset") }
        restore("display density") { shell(originalDensityOverride?.let { "wm density $it" } ?: "wm density reset") }
        if (::originalFontScale.isInitialized) restore("font scale") {
            putSetting("system", "font_scale", originalFontScale)
        }
        restore("rotation thaw") { device.unfreezeRotation() }
        if (::originalAccelerometerRotation.isInitialized) restore("accelerometer rotation") {
            putSetting("system", "accelerometer_rotation", originalAccelerometerRotation)
        }
        if (::originalUserRotation.isInitialized) restore("user rotation") {
            putSetting("system", "user_rotation", originalUserRotation)
            shell(if (originalAccelerometerRotation == "1") "wm user-rotation free" else "wm user-rotation lock $originalUserRotation")
        }

        if (failures.isNotEmpty()) {
            throw AssertionError(
                failures.joinToString(prefix = "Release shell restoration failed: ", separator = "; ") {
                    it.message.orEmpty()
                },
            ).also { combined -> failures.forEach(combined::addSuppressed) }
        }
    }

    private fun waitForResumedActivity() {
        repeat(40) {
            device.waitForIdle()
            if (scenario.state == Lifecycle.State.RESUMED && device.currentPackageName == PRODUCTION_PACKAGE) return
            SystemClock.sleep(250)
        }
        throw AssertionError("Minified production MainActivity did not settle in RESUMED")
    }

    private fun waitForNavigation(description: String): UiObject2 =
        device.wait(Until.findObject(By.desc(description)), TIMEOUT_MILLIS)
            ?: throw AssertionError("Localized release navigation '$description' did not become visible")

    private fun waitForText(text: String): UiObject2 =
        device.wait(Until.findObject(By.text(text)), TIMEOUT_MILLIS)
            ?: throw AssertionError("Localized release resource '$text' did not become visible")

    private fun actionableDescription(text: String): UiObject2 {
        repeat(40) {
            device.findObjects(By.desc(text)).forEach { node ->
                clickableAncestor(node)?.let { return it }
            }
            SystemClock.sleep(250)
        }
        throw AssertionError("Localized release action '$text' did not expose click semantics")
    }

    private fun clickSelectable(text: String) {
        repeat(40) {
            val nodes = selectableNodes(text)
            if (nodes.any { it.isSelected || it.isChecked }) return
            nodes.firstOrNull()?.let {
                it.click()
                device.waitForIdle()
                return
            }
            SystemClock.sleep(250)
        }
        throw AssertionError("Release root '$text' did not expose selectable semantics")
    }

    private fun waitUntilSelected(text: String) {
        repeat(40) {
            if (selectableNodes(text).any { it.isSelected || it.isChecked }) return
            SystemClock.sleep(250)
        }
        throw AssertionError("Release node '$text' never exposed selected semantics")
    }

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

    private fun clickableAncestor(node: UiObject2): UiObject2? {
        var candidate: UiObject2? = node
        repeat(6) {
            if (candidate?.isClickable == true) return candidate
            candidate = candidate?.parent
        }
        return null
    }

    private fun clickTarget(node: UiObject2): UiObject2 = clickableAncestor(node) ?: node

    private fun findWithScrolling(text: String): UiObject2? {
        device.findObject(By.text(text))?.let { return it }
        val initialScrollables = device.findObjects(By.scrollable(true))
        repeat(8) {
            initialScrollables.forEach { runCatching { it.scroll(Direction.UP, 0.9f) } }
            device.waitForIdle()
        }
        repeat(12) {
            device.findObject(By.text(text))?.let { return it }
            val scrollables = device.findObjects(By.scrollable(true))
            if (scrollables.isEmpty()) return null
            scrollables.forEach { runCatching { it.scroll(Direction.DOWN, 0.75f) } }
            device.waitForIdle()
        }
        return device.findObject(By.text(text))
    }

    private fun externalAppLocales(): String {
        val output = shell("cmd locale get-app-locales $PRODUCTION_PACKAGE --user 0")
        return Regex("""\[([^]]*)]""")
            .findAll(output)
            .lastOrNull()
            ?.groupValues
            ?.get(1)
            ?.trim()
            ?: throw AssertionError("Could not parse production App Languages from: $output")
    }

    private fun setExternalAppLocales(tags: String) {
        val normalized = normalizedLocaleTags(tags)
        val argument = normalized.takeIf(String::isNotEmpty)?.let { " --locales $it" }.orEmpty()
        shell("cmd locale set-app-locales $PRODUCTION_PACKAGE --user 0$argument")
        repeat(40) {
            if (normalizedLocaleTags(externalAppLocales()) == normalized) return
            SystemClock.sleep(250)
        }
        throw AssertionError("Platform did not apply production App Languages '$normalized'")
    }

    private fun normalizedLocaleTags(tags: String): String {
        val compact = tags.split(',').map(String::trim).filter(String::isNotEmpty).joinToString(",")
        assertTrue(
            "Unsafe or malformed platform locale list '$tags'",
            compact.matches(Regex("""[A-Za-z0-9-]*(,[A-Za-z0-9-]+)*""")),
        )
        return compact.lowercase(Locale.ROOT)
    }

    private fun setting(namespace: String, key: String): String = shell("settings get $namespace $key").trim()

    private fun putSetting(namespace: String, key: String, value: String) {
        if (value.isEmpty() || value == "null") {
            shell("settings delete $namespace $key")
        } else {
            shell("settings put $namespace $key $value")
        }
    }

    private fun effectiveDensityDpi(): Int {
        val output = shell("wm density")
        return Regex("""(?:Physical|Override) density: (\d+)""")
            .findAll(output)
            .lastOrNull()
            ?.groupValues
            ?.get(1)
            ?.toInt()
            ?: throw AssertionError("Could not parse effective display density from: $output")
    }

    private fun shell(command: String): String {
        val output = device.executeShellCommand(command)
        check(!output.contains("error", ignoreCase = true) && !output.contains("denied", ignoreCase = true)) {
            "Device rejected '$command': $output"
        }
        return output
    }

    private data class LocaleShell(
        val roots: List<String>,
        val navigationDescription: String,
        val settingsLabel: String,
    )

    private companion object {
        const val PRODUCTION_PACKAGE = "com.mudlej.mjgallery"
        const val MAIN_ACTIVITY = "com.mudlej.mjgallery.MainActivity"
        const val TIMEOUT_MILLIS = 10_000L
        const val ROW_TOLERANCE_PX = 12
        const val EFFECTIVE_WIDTH_DP = 411
        const val EFFECTIVE_HEIGHT_DP = 731
        const val CONFIGURATION_TOLERANCE_DP = 2
        val ENGLISH = LocaleShell(
            roots = listOf("Timeline", "Albums", "Folders", "Memories", "Trash"),
            navigationDescription = "Main destinations",
            settingsLabel = "Settings",
        )
        val ARABIC = LocaleShell(
            roots = listOf("زمنيا", "الألبومات", "المجلدات", "الذكريات", "المهملات"),
            navigationDescription = "الوجهات الرئيسية",
            settingsLabel = "الإعدادات",
        )
    }
}
