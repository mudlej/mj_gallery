package com.mudlej.mjgallery

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.domain.navigation.AboutRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.DiagnosticsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import com.mudlej.mjgallery.preferences.AppLocale
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import java.io.File
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue

internal class InstalledShellFixture(
    val ui: InstalledUiFixture,
    val activity: InstalledActivityFixture,
) {
    fun normalizeEnglish() {
        openGeneralSettings()
        selectLanguageOption(listOf("English"))
        ui.device.pressBack()
        ui.waitForText("Settings")
        ui.device.pressBack()
        ui.waitForRootNavigation()
    }

    fun openSettings() {
        returnToRoot()
        ui.waitForSettingsAction().click()
        ui.device.waitForIdle()
        ui.waitForAnyText("Settings", "الإعدادات")
    }

    fun openGeneralSettings() {
        openSettings()
        openGeneralFromSettingsHub()
    }

    fun openGeneralFromSettingsHub() {
        ui.waitForAnyActionableText("General", "عام").click()
        ui.device.waitForIdle()
        ui.waitForAnyText("App language", "لغة التطبيق")
    }

    fun openAppearanceSettings() {
        openSettings()
        openAppearanceFromSettingsHub()
    }

    fun openAppearanceFromSettingsHub() {
        ui.waitForAnyActionableText("Appearance", "المظهر").click()
        ui.device.waitForIdle()
        ui.waitForAnyText("Theme", "السمة")
    }

    fun openBrowsingFromSettingsHub() {
        ui.waitForAnyActionableText("Browsing", "التصفح").click()
        ui.device.waitForIdle()
        ui.waitForAnyText("Compact grid size", "حجم الشبكة المدمجة")
    }

    fun openTroubleshooting() {
        openSettings()
        openTroubleshootingFromSettingsHub()
    }

    fun openTroubleshootingFromSettingsHub() {
        ui.clickText("About")
        ui.waitForNonSelectableTitle("About")
        ui.waitForText("MJ Gallery (Debug)")
        ui.device.waitForIdle()
        ui.clickTextAfterScrollSettles("Troubleshooting")
        ui.waitForText("Clear log")
        waitForPersistedSecondaryRoutes(listOf(SettingsRouteDescriptor, AboutRouteDescriptor, DiagnosticsRouteDescriptor))
    }

    fun selectLanguageOption(optionLabels: List<String>) {
        openLanguagePicker()
        val option = ui.waitForAnySelectableText(*optionLabels.toTypedArray())
        if (option.isSelected || option.isChecked) {
            ui.device.pressBack()
        } else {
            assertTrue("${optionLabels.first()} language option was not clickable", option.isClickable)
            option.click()
            activity.awaitResumed()
        }
        waitForLanguagePickerToDisappear()
        ui.waitForAnyText("App language", "لغة التطبيق")
        ui.waitForAnyText(*optionLabels.toTypedArray())
    }

    fun selectLanguage(control: LanguageControl) {
        openGeneralSettings()
        selectLanguageOption(listOf(control.optionLabel))
        ui.device.pressBack()
        ui.waitForText(if (control.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL) "الإعدادات" else "Settings")
        ui.device.pressBack()
        ui.waitForRootNavigation(control.navigationDescription)
        control.roots.forEach(ui::waitForText)
    }

    fun assertRootSurface(root: String) {
        ui.waitUntilSelected(root)
        repeat(40) {
            val title = ui.device.findObjects(By.text(root)).firstOrNull { ui.selectableAncestor(it) == null }
            val body = ROOT_FINAL_STATES.getValue(root).firstOrNull { ui.device.hasObject(By.text(it)) }
            if (title != null && body != null) {
                assertTrue("Feature title '$root' was clipped", !title.visibleBounds.isEmpty)
                assertTrue("Final-state body '$body' was clipped", !ui.waitForText(body).visibleBounds.isEmpty)
                return
            }
            SystemClock.sleep(250)
        }
        throw AssertionError(
            "Root '$root' did not render its feature title plus a permission/empty final state; " +
                "accepted bodies=${ROOT_FINAL_STATES.getValue(root)}",
        )
    }

    fun returnToRoot() {
        repeat(8) {
            val hasSettings = ui.device.hasObject(By.desc("Settings")) || ui.device.hasObject(By.desc("الإعدادات"))
            val hasNavigation = ui.device.hasObject(By.desc("Main destinations")) ||
                ui.device.hasObject(By.desc("الوجهات الرئيسية"))
            if (hasSettings && hasNavigation) return
            ui.device.pressBack()
            ui.device.wait(
                Until.hasObject(By.desc(java.util.regex.Pattern.compile("^(?:Main destinations|الوجهات الرئيسية)$"))),
                2_000,
            )
            ui.device.waitForIdle()
        }
        val seen = ui.device.findObjects(By.pkg(java.util.regex.Pattern.compile(".*"))).mapNotNull { node ->
            (node.text ?: node.contentDescription)?.let { "${node.applicationPackage}:$it" }
        }.take(40)
        throw AssertionError("Could not pop the installed secondary stack back to its retained root; on screen: $seen")
    }

    fun createReadyDiagnosticExport() {
        ui.waitForText("Review the report")
        ui.clickText("Create report")
        ui.waitForText("The report is ready to share.", EXPORT_TIMEOUT_MILLIS)
    }

    fun requireSingleDiagnosticExport(directory: File): File {
        val exports = directory.listFiles().orEmpty().filter { it.name.endsWith(".zip") }
        assertEquals("Expected exactly one diagnostic export", 1, exports.size)
        return exports.single()
    }

    fun injectCancelledBackGesture() {
        val downTime = SystemClock.uptimeMillis()
        val y = ui.device.displayHeight / 2f
        fun inject(action: Int, x: Float) {
            val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0).apply {
                source = InputDevice.SOURCE_TOUCHSCREEN
            }
            try {
                assertTrue("Android rejected cancelled Back gesture event", ui.automation.injectInputEvent(event, true))
            } finally {
                event.recycle()
            }
        }
        inject(MotionEvent.ACTION_DOWN, 1f)
        inject(MotionEvent.ACTION_MOVE, ui.device.displayWidth * 0.2f)
        inject(MotionEvent.ACTION_CANCEL, 1f)
    }

    fun selectSetting(semantic: String) {
        if (semantic == "Locale: System") {
            selectLanguageOption(listOf("System", "النظام"))
            return
        }
        if (semantic == "Theme: System") {
            clickSettingOptionInSection(listOf("Theme", "السمة"), listOf("System", "النظام"))
            return
        }
        val allOptions = LOCALE_LABELS + THEME_LABELS + PALETTE_LABELS
        val labels = allOptions[semantic] ?: allOptions.values.firstOrNull { semantic in it }
            ?: error("Unknown setting semantic '$semantic'")
        fun selectedAndEnabled(): Boolean = labels.any { label ->
            ui.selectableNodes(label).any { node -> (node.isSelected || node.isChecked) && node.isEnabled }
        }
        repeat(40) {
            if (selectedAndEnabled()) return
            val target = labels.firstNotNullOfOrNull { label ->
                ui.findWithScrolling(label)
                ui.selectableNodes(label).firstOrNull { it.isClickable && it.isEnabled }
            }
            if (target != null) {
                runCatching { target.click() }.onSuccess {
                    ui.device.waitForIdle()
                    activity.awaitResumed()
                }
            }
            SystemClock.sleep(250)
        }
        throw AssertionError("Setting '$semantic' never exposed enabled selected/checked semantics")
    }

    fun selectedSemanticOption(options: Map<String, List<String>>, fallbackSemantic: String? = null): String {
        options.forEach { (semantic, labels) ->
            labels.forEach { label ->
                ui.findWithScrolling(label)
                if (ui.selectableNodes(label).any { it.isSelected || it.isChecked }) return semantic
            }
        }
        return fallbackSemantic ?: throw AssertionError("None of ${options.keys} exposed selected/checked setting semantics")
    }

    fun assertFinalAppearanceSettings(
        themeLabels: List<String>,
        paletteLabels: List<String>,
        removedLabels: List<String>,
    ) {
        openAppearanceSettings()
        themeLabels.forEach { label ->
            if (ui.findWithScrolling(label) == null) throw AssertionError("Theme '$label' was unreachable")
        }
        paletteLabels.forEach { label ->
            if (ui.findWithScrolling(label) == null) throw AssertionError("Palette '$label' was unreachable")
        }
        assertEquals(1, themeLabels.flatMap(ui::selectableNodes).count { it.isSelected || it.isChecked })
        assertEquals(1, paletteLabels.flatMap(ui::selectableNodes).count { it.isSelected || it.isChecked })
        removedLabels.forEach { label ->
            assertEquals("Removed appearance control '$label' remained reachable", null, ui.findWithScrolling(label))
        }
        ui.device.pressBack()
        ui.waitForAnyText("Settings", "الإعدادات")
        ui.device.pressBack()
        ui.waitForAnyRootNavigation()
    }

    fun waitForSettingsSearchInput(): UiObject2 = ui.device.wait(
        Until.findObject(By.clazz("android.widget.EditText")),
        CONTROL_TIMEOUT_MILLIS,
    ) ?: throw AssertionError(
        "Settings search field did not become editable; visible text=" +
            ui.device.findObjects(By.clazz("android.widget.TextView"))
                .mapNotNull { runCatching { it.text }.getOrNull() },
    )

    fun setSettingsSearchQuery(query: String, expectedResult: String, excludedLanding: String) {
        val input = waitForSettingsSearchInput()
        input.setText(query)
        val deadline = SystemClock.uptimeMillis() + CONTROL_TIMEOUT_MILLIS
        do {
            val current = ui.device.findObject(By.clazz("android.widget.EditText"))?.text
            if (current == query && ui.device.hasObject(By.text(expectedResult)) &&
                !ui.device.hasObject(By.text(excludedLanding))
            ) {
                return
            }
            SystemClock.sleep(100)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError(
            "Settings search did not settle query='$query', result='$expectedResult', excluded='$excludedLanding'",
        )
    }

    fun openGridDialog(title: String) {
        if (ui.findWithScrolling(title) == null) {
            throw AssertionError("Grid setting '$title' was not reachable")
        }
        stableEnabledNode(title, ui::clickableAncestor).click()
        ui.waitForText("Cancel")
    }

    fun selectGridDialogOption(label: String) {
        assertTrue("Grid dialog was not open before selecting '$label'", ui.device.hasObject(By.text("Cancel")))
        stableEnabledNode(label, ui::selectableAncestor).click()
        assertTrue(
            "Grid dialog did not settle after selecting '$label'",
            ui.device.wait(Until.gone(By.text("Cancel")), CONTROL_TIMEOUT_MILLIS),
        )
    }

    fun clickSettingsBackButton(description: String) {
        ui.device.wait(Until.findObject(By.desc(description)), CONTROL_TIMEOUT_MILLIS)?.click()
            ?: throw AssertionError("Settings Back '$description' did not become actionable")
    }

    fun waitForFocusedText(text: String) {
        repeat(40) {
            if (ui.accessibilityNodesWithExactText(text).any(::isAccessibilityNodeSelfOrAncestorFocused)) return
            if (ui.device.findObjects(By.text(text)).any(::isUiObjectSelfOrAncestorFocused)) return
            SystemClock.sleep(250)
        }
        throw AssertionError("Settings target '$text' did not receive input focus")
    }

    fun waitForGridPreferences(
        compact: TimelineGridColumnChoice,
        expanded: TimelineGridColumnChoice,
    ): AppPreferences = awaitPreferences("grid preferences $compact/$expanded") { preferences ->
        preferences.compactTimelineGridColumns == compact && preferences.expandedTimelineGridColumns == expanded
    }

    fun waitForPersistedSecondaryRoute(expected: SecondaryRouteDescriptor) {
        repeat(40) {
            if (activity.currentPreferences().secondaryRoutes.lastOrNull() == expected) return
            SystemClock.sleep(250)
        }
        throw AssertionError(
            "Secondary route $expected was not persisted; actual=${activity.currentPreferences().secondaryRoutes}",
        )
    }

    fun waitForPersistedSecondaryRoutes(expected: List<SecondaryRouteDescriptor>) {
        repeat(40) {
            if (activity.currentPreferences().secondaryRoutes == expected) return
            SystemClock.sleep(250)
        }
        throw AssertionError(
            "Secondary routes $expected were not persisted; actual=${activity.currentPreferences().secondaryRoutes}",
        )
    }

    fun assertPersistedLocale(expected: AppLocale) {
        awaitPreferences("platform App Languages authority $expected") { it.locale == expected }
    }

    fun assertPermissionState(expected: MediaPermissionState) {
        val external = hasPermission(Manifest.permission.READ_EXTERNAL_STORAGE)
        val images = hasPermission(Manifest.permission.READ_MEDIA_IMAGES)
        val videos = hasPermission(Manifest.permission.READ_MEDIA_VIDEO)
        val selected = Build.VERSION.SDK_INT >= 34 && hasPermission(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED)
        when (expected) {
            MediaPermissionState.REVOKED -> {
                assertFalse("Legacy media permission unexpectedly remained granted", external)
                assertFalse("Image permission unexpectedly remained granted", images)
                assertFalse("Video permission unexpectedly remained granted", videos)
                assertFalse("Selected-media permission unexpectedly remained granted", selected)
            }
            MediaPermissionState.FULL -> if (Build.VERSION.SDK_INT >= 33) {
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

    fun assertRevokedRootSurfaces() {
        ROOTS.forEach { root ->
            ui.clickSelectableText(root)
            ui.waitUntilSelected(root)
            ui.waitForNonSelectableTitle(root)
            ui.waitForText(PERMISSION_TITLE)
            val action = ui.waitForAnyActionableText(PERMISSION_ACTION)
            assertTrue("Permission CTA for $root had no visible geometry", !action.visibleBounds.isEmpty)
            ui.waitForText(PERMISSION_MESSAGE)
            FAKE_EMPTY_BODIES.forEach { body ->
                assertFalse("Revoked $root invented empty body '$body'", ui.device.hasObject(By.text(body)))
            }
        }
    }

    fun assertGrantedRootChromeHasNoInventedBody() {
        ROOTS.forEach { root ->
            ui.clickSelectableText(root)
            ui.waitUntilSelected(root)
            ui.waitForNonSelectableTitle(root)
            SystemClock.sleep(250)
            assertFalse("Granted $root still showed the permission title", ui.device.hasObject(By.text(PERMISSION_TITLE)))
            assertFalse("Granted $root still showed the permission CTA", ui.device.hasObject(By.text(PERMISSION_ACTION)))
            assertFalse("Granted $root still showed the permission explanation", ui.device.hasObject(By.text(PERMISSION_MESSAGE)))
            FAKE_EMPTY_BODIES.forEach { body ->
                assertFalse("Granted $root invented empty body '$body' without Stage 1 authority", ui.device.hasObject(By.text(body)))
            }
        }
    }

    private fun openLanguagePicker() {
        val labels = arrayOf("App language", "لغة التطبيق")
        val current = labels.firstNotNullOfOrNull { label ->
            ui.findWithScrolling(label)?.let(ui::clickableAncestor)
        }
        val action = current ?: run {
            ui.waitForAnyActionableText("General", "عام").click()
            ui.device.waitForIdle()
            ui.waitForAnyActionableText(*labels)
        }
        action.click()
        ui.device.waitForIdle()
        ui.waitForAnyText("English")
    }

    private fun waitForLanguagePickerToDisappear() {
        repeat(40) {
            if (!ui.device.hasObject(By.text("English")) || !ui.device.hasObject(By.text("العربية"))) return
            SystemClock.sleep(250)
        }
        throw AssertionError("Language picker did not close")
    }

    private fun clickSettingOptionInSection(sectionLabels: List<String>, optionLabels: List<String>) {
        sectionLabels.forEach { sectionLabel ->
            ui.findWithScrolling(sectionLabel)?.let { heading ->
                val option = optionLabels.flatMap { ui.device.findObjects(By.text(it)) }
                    .mapNotNull(ui::selectableAncestor)
                    .filter { it.visibleCenter.y > heading.visibleCenter.y }
                    .minByOrNull { it.visibleCenter.y }
                if (option != null) {
                    if (!option.isSelected && !option.isChecked) option.click()
                    activity.awaitResumed()
                    if (optionLabels.any { label -> ui.selectableNodes(label).any { it.isSelected || it.isChecked } }) return
                }
            }
        }
        throw AssertionError("Could not select ${optionLabels.first()} in the ${sectionLabels.first()} section")
    }

    private fun isAccessibilityNodeSelfOrAncestorFocused(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isFocused) return true
            current = current.parent
        }
        return false
    }

    private fun isUiObjectSelfOrAncestorFocused(node: UiObject2): Boolean {
        var current: UiObject2? = node
        while (current != null) {
            val candidate = current
            if (runCatching { candidate.isFocused }.getOrDefault(false)) return true
            current = runCatching { candidate.parent }.getOrNull()
        }
        return false
    }

    private fun stableEnabledNode(
        text: String,
        owner: (UiObject2) -> UiObject2?,
    ): UiObject2 {
        val deadline = SystemClock.uptimeMillis() + CONTROL_TIMEOUT_MILLIS
        var priorBounds: Rect? = null
        do {
            val candidate = ui.device.findObjects(By.text(text)).firstNotNullOfOrNull { textNode ->
                runCatching { owner(textNode) }.getOrNull()?.takeIf { node ->
                    runCatching { node.isEnabled && node.isClickable && !node.visibleBounds.isEmpty }
                        .getOrDefault(false)
                }
            }
            val bounds = candidate?.let { node -> runCatching { Rect(node.visibleBounds) }.getOrNull() }
            if (candidate != null && bounds != null && bounds == priorBounds) return candidate
            priorBounds = bounds
            SystemClock.sleep(CONFIGURATION_POLL_INTERVAL_MILLIS)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("'$text' did not expose one stable enabled action")
    }

    private fun awaitPreferences(
        description: String,
        predicate: (AppPreferences) -> Boolean,
    ): AppPreferences = runBlocking {
        val store = activity.preferenceStore()
        try {
            val loaded = withTimeout(CONTROL_TIMEOUT_MILLIS) {
                store.state.first { state ->
                    when (state) {
                        PreferenceLoadState.Loading -> false
                        is PreferenceLoadState.Ready -> predicate(state.preferences)
                        is PreferenceLoadState.Failed -> throw AssertionError(
                            "Preference authority failed while awaiting $description: ${state.failure}",
                        )
                    }
                }
            }
            (loaded as PreferenceLoadState.Ready).preferences
        } catch (_: TimeoutCancellationException) {
            throw AssertionError("Timed out awaiting $description")
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ui.instrumentation.targetContext.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
}
