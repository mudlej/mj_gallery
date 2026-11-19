package com.mudlej.mjgallery

import android.view.KeyEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.diagnostics.DIAGNOSTIC_EXPORT_DIRECTORY
import com.mudlej.mjgallery.domain.navigation.AboutRouteDescriptor
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledNavigationAndSettingsControlTest {
    private lateinit var fixture: InstalledShellScenarioFixture
    private val ui get() = fixture.ui
    private val shell get() = fixture.shell
    private val activity get() = fixture.activity

    @Before
    fun launchInstalledShell() {
        fixture = InstalledShellScenarioFixture.launch()
    }

    @After
    fun restoreInstalledShell() {
        if (::fixture.isInitialized) fixture.close()
    }

    @Test
    fun rootsRenderTheirInstalledFeatureTitleAndFinalStateAndSecondaryRoutesPop() {
        fixture.assumeNoInheritedMediaAccess()
        ROOTS.forEach { root ->
            ui.clickSelectableText(root)
            ui.waitUntilSelected(root)
            shell.assertRootSurface(root)
        }
        shell.openSettings()
        ui.shell("input swipe ${ui.device.displayWidth / 2} ${ui.device.displayHeight * 3 / 4} " +
            "${ui.device.displayWidth / 2} ${ui.device.displayHeight / 2} 200")
        ui.device.waitForIdle()
        val aboutText = ui.findVisible("About", CONTROL_TIMEOUT_MILLIS)
            ?: throw AssertionError("About did not become visible after scrolling Settings")
        ui.clickableAncestor(aboutText) ?: throw AssertionError("About had no actionable Settings card")
        ui.clickAccessibilityText("About")
        shell.waitForPersistedSecondaryRoute(AboutRouteDescriptor)
        ui.waitForNonSelectableTitle("About")
        assertNotNull("About app identity was not reachable", ui.findWithScrolling("MJ Gallery (Debug)"))
        ui.clickText("Open-source licenses")
        ui.waitForText("Open-source licenses")
        assertFalse("The reviewed inventory remained in a loading state",
            ui.waitForOptionalTextToDisappear("Loading packaged license inventory"))
        ui.device.pressBack()
        ui.waitForText("Diagnostics")
        ui.clickText("Diagnostics")
        ui.waitForText("Recorder health")
        ui.clickText("Review export")
        ui.waitForText("Review diagnostic export")
        ui.device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        waitForExportReviewToClose()
        ui.waitForText("Recorder health")
        ui.clickText("Review export")
        ui.waitForText("Review diagnostic export")
        ui.assertTextsReachableInCurrentScroll(INCLUDED_EXPORT_ROWS + EXCLUDED_EXPORT_ROWS + "Create export")
        ui.clickText("Create export")
        ui.waitForText("Export is ready for the Android Sharesheet.", EXPORT_TIMEOUT_MILLIS)
        ui.assertTextsReachableInCurrentScroll(listOf("Share", "Cancel"))
        ui.clickText("Cancel")
        waitForExportReviewToClose()
        ui.waitForText("Recorder health")
        ui.device.pressBack()
        ui.waitForText("MJ Gallery (Debug)")
        ui.device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        ui.waitForText("Settings")
        ui.device.pressBack()
        ui.waitUntilSelected("Trash")
        assertEquals(DEBUG_PACKAGE, ui.device.currentPackageName)
        ui.device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        ui.waitUntilSelected("Trash")
        shell.assertRootSurface("Trash")
        ui.clickSelectableText("Memories")
        shell.assertRootSurface("Memories")
        activity.recreate()
        ui.waitUntilSelected("Memories")
        shell.assertRootSurface("Memories")
        ROOTS.forEachIndexed { index, root ->
            if (index > 0) {
                activity.launch()
                ui.waitForRootNavigation()
            }
            ui.clickSelectableText(root)
            ui.waitUntilSelected(root)
            shell.assertRootSurface(root)
            ui.device.pressBack()
            assertTrue("System Back at the $root root did not finish the installed activity",
                ui.device.wait(Until.gone(By.pkg(DEBUG_PACKAGE)), CONTROL_TIMEOUT_MILLIS))
        }
    }

    @Test
    fun diagnosticExportRetainsAcrossRecreationAndCommittedBackPathsCleanWhileCancelledGestureDoesNothing() {
        val directory = File(ui.instrumentation.targetContext.cacheDir, DIAGNOSTIC_EXPORT_DIRECTORY)
        directory.listFiles().orEmpty().forEach { file ->
            assertTrue("Could not clear prior diagnostic export ${file.name}", file.delete())
        }
        shell.openSettings()
        ui.clickText("Diagnostics")
        ui.waitForText("Recorder health")
        ui.clickText("Review export")
        shell.createReadyDiagnosticExport()
        val retainedFile = shell.requireSingleDiagnosticExport(directory)
        activity.recreate()
        ui.waitForText("Export is ready for the Android Sharesheet.", EXPORT_TIMEOUT_MILLIS)
        assertTrue("Ready export was lost during Activity recreation", retainedFile.isFile)
        shell.injectCancelledBackGesture()
        ui.device.waitForIdle()
        ui.waitForText("Export is ready for the Android Sharesheet.")
        assertTrue("Cancelled Back gesture deleted the export", retainedFile.isFile)
        listOf(
            { ui.device.pressBack() },
            { ui.device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE) },
            { ui.clickText("Cancel") },
            { ui.device.pressBack() },
        ).forEachIndexed { index, exit ->
            exit()
            ui.waitForText("Recorder health")
            assertTrue("Committed export exit $index did not clean the export", directory.listFiles().isNullOrEmpty())
            if (index < 3) {
                ui.clickText("Review export")
                shell.createReadyDiagnosticExport()
            }
        }
    }

    @Test
    fun packagedLicenseRuntimeOpensExactGeneratedDetailsAndRetainsThemAcrossRecreation() {
        shell.openSettings()
        val about = ui.findWithScrolling("About") ?: throw AssertionError("About was not reachable")
        ui.clickableAncestor(about)?.click() ?: throw AssertionError("About had no actionable Settings card")
        ui.waitForText("About")
        ui.clickText("Open-source licenses")
        ui.waitForText("androidx.activity:activity-compose", EXPORT_TIMEOUT_MILLIS)
        ui.clickText("androidx.activity:activity-compose")
        ui.waitForText("Version or revision")
        assertNotNull("Exact generated version was absent", ui.findWithScrolling("1.13.0"))
        assertNotNull("Generated license name was absent", ui.findWithScrolling("Apache-2.0"))
        assertNotNull("Generated source URL was absent",
            ui.findWithScrolling("https://android.googlesource.com/platform/frameworks/support/"))
        activity.recreate()
        ui.waitForText("androidx.activity:activity-compose")
        assertNotNull("License details reloaded incorrectly after recreation", ui.findWithScrolling("1.13.0"))
    }

    @Test
    fun settingsHubSearchSubpagesAndGridProfilesPersistAcrossRecreation() {
        val store = activity.preferenceStore()
        runBlocking {
            store.updateTimelineGridColumns(TimelineGridProfile.COMPACT, TimelineGridColumnChoice.AUTOMATIC)
                .onLeft { throw AssertionError("Could not reset compact grid: $it") }
            store.updateTimelineGridColumns(TimelineGridProfile.EXPANDED, TimelineGridColumnChoice.AUTOMATIC)
                .onLeft { throw AssertionError("Could not reset expanded grid: $it") }
        }
        shell.waitForGridPreferences(TimelineGridColumnChoice.AUTOMATIC, TimelineGridColumnChoice.AUTOMATIC)
        shell.openSettings()
        ui.waitForText("Appearance")
        assertFalse(ui.device.hasObject(By.text("App language")))
        assertFalse(ui.device.hasObject(By.text("Timeline grid")))
        shell.setSettingsSearchQuery("Compact grid size", "Compact grid size", "Diagnostics")
        shell.setSettingsSearchQuery("folded", "Compact grid size", "Diagnostics")
        assertFalse("Search results were mixed with landing categories", ui.device.hasObject(By.text("Diagnostics")))
        ui.waitForAnyActionableText("Compact grid size").click()
        shell.waitForFocusedText("Compact grid size")
        ui.device.pressBack()
        ui.waitForText("Compact grid size")
        assertFalse(ui.device.hasObject(By.text("Diagnostics")))
        activity.recreate()
        ui.waitForText("Compact grid size")
        assertFalse(ui.device.hasObject(By.text("Diagnostics")))
        ui.device.pressBack()
        ui.waitForText("Appearance")
        ui.device.pressBack()
        ui.waitForRootNavigation()
        shell.openSettings()
        shell.setSettingsSearchQuery("folded", "Compact grid size", "Diagnostics")
        shell.clickSettingsBackButton("Back")
        ui.waitForText("Appearance")
        shell.clickSettingsBackButton("Back")
        ui.waitForRootNavigation()
        shell.openSettings()
        ui.waitForText("Appearance")
        ui.waitForAnyActionableText("Appearance").click()
        shell.openGridDialog("Compact grid size")
        ui.waitForText("Automatic")
        listOf(2, 3, 4, 5).forEach { ui.waitForText("$it columns") }
        assertFalse("Compact grid exposed six columns", ui.device.hasObject(By.text("6 columns")))
        shell.selectGridDialogOption("2 columns")
        shell.waitForGridPreferences(TimelineGridColumnChoice.TWO, TimelineGridColumnChoice.AUTOMATIC)
        shell.openGridDialog("Expanded grid size")
        assertNotNull("Expanded grid size did not expose ten columns", ui.findWithScrolling("10 columns"))
        shell.selectGridDialogOption("8 columns")
        shell.waitForGridPreferences(TimelineGridColumnChoice.TWO, TimelineGridColumnChoice.EIGHT)
        activity.recreate()
        ui.waitForText("Expanded grid size")
        ui.waitForText("8 columns")
        activity.closeActivity()
        activity.launch()
        assertNotNull("Expanded grid size was not reachable after relaunch", ui.findWithScrolling("Expanded grid size"))
        shell.openGridDialog("Compact grid size")
        shell.selectGridDialogOption("3 columns")
        shell.waitForGridPreferences(TimelineGridColumnChoice.THREE, TimelineGridColumnChoice.EIGHT)
        ui.device.pressBack()
        ui.waitForText("Settings")
        ui.waitForAnyActionableText("Appearance").click()
        ui.waitForAnyActionableText("App language").click()
        ui.waitForAnySelectableText("العربية").click()
        activity.awaitResumed()
        ui.waitForText("لغة التطبيق")
        ui.device.pressBack()
        ui.waitForText("الإعدادات")
        shell.setSettingsSearchQuery("حجم الشبكة المدمجة", "حجم الشبكة المدمجة", "التشخيصات")
        shell.setSettingsSearchQuery("مطوي", "حجم الشبكة المدمجة", "التشخيصات")
        assertFalse("نتائج البحث اختلطت بفئات الإعدادات", ui.device.hasObject(By.text("التشخيصات")))
        ui.waitForAnyActionableText("حجم الشبكة المدمجة").click()
        shell.waitForFocusedText("حجم الشبكة المدمجة")
        ui.device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        ui.waitForText("حجم الشبكة المدمجة")
        ui.device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        ui.waitForText("المظهر")
        ui.device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        ui.waitForRootNavigation("الوجهات الرئيسية")
    }

    private fun waitForExportReviewToClose() = assertTrue("Diagnostic export review did not close",
        ui.automation.awaitFreshTree(CONTROL_TIMEOUT_MILLIS) { !ui.device.hasObject(By.text("Review diagnostic export")) })
}
