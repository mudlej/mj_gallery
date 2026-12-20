package com.mudlej.mjgallery.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StageZeroMacrobenchmark {
    @get:Rule
    val benchmarkRule = MacrobenchmarkRule()

    @After
    fun restoreOrientation() {
        UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).unfreezeRotation()
    }

    @Test
    fun targetVariantIsExact() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assertEquals(INSTRUMENTATION_TARGET_PACKAGE, instrumentation.targetContext.packageName)
        val launchIntent = instrumentation.targetContext.packageManager
            .getLaunchIntentForPackage(TARGET_PACKAGE)
        assertNotNull("The benchmark app under test is not installed", launchIntent)
        assertEquals(TARGET_PACKAGE, launchIntent!!.component?.packageName)
    }

    @Test
    fun coldStartAndConfigurationChangeRemainInteractive() {
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = CompilationMode.None(),
            startupMode = StartupMode.COLD,
            iterations = 5,
            setupBlock = {
                MediaManagementAccess.allow(TARGET_PACKAGE)
                device.setOrientationNatural()
                pressHome()
            },
        ) {
            startActivityAndWait()
            assertTrue(
                "The benchmark shell did not expose Settings",
                SETTINGS.find(device, TIMEOUT_MILLIS) != null,
            )
            device.setOrientationLeft()
            device.waitForIdle()
            assertTrue(
                "The shell was not interactive after configuration recreation",
                SETTINGS.find(device, TIMEOUT_MILLIS) != null,
            )
        }
    }

    @Test
    fun diagnosticExportBecomesReadyWithoutLaunchingSharesheet() {
        benchmarkRule.measureRepeated(
            packageName = TARGET_PACKAGE,
            metrics = listOf(StartupTimingMetric()),
            compilationMode = CompilationMode.None(),
            startupMode = StartupMode.COLD,
            iterations = 1,
            setupBlock = {
                MediaManagementAccess.allow(TARGET_PACKAGE)
                device.setOrientationNatural()
                pressHome()
            },
        ) {
            startActivityAndWait()
            clickText(SETTINGS)
            clickText(ABOUT)
            clickText(TROUBLESHOOTING)
            clickText(SHARE_A_REPORT)
            assertTrue(
                "The benchmark target did not expose the diagnostic export review",
                device.wait(Until.hasObject(REVIEW_EXPORT_TITLE.selector), TIMEOUT_MILLIS),
            )
            clickText(CREATE_EXPORT)
            assertTrue(
                "The benchmark target did not create a ready-to-share diagnostic export",
                device.wait(Until.hasObject(EXPORT_READY.selector), EXPORT_TIMEOUT_MILLIS),
            )
            assertTrue(
                "The ready-to-share diagnostic export did not expose Share",
                device.hasObject(SHARE.selector),
            )
            assertEquals(
                "The benchmark control unexpectedly left the production package for the Sharesheet",
                TARGET_PACKAGE,
                device.currentPackageName,
            )
        }
    }

    private fun androidx.benchmark.macro.MacrobenchmarkScope.clickText(text: LocalizedText) {
        val objectToClick = text.find(device, TIMEOUT_MILLIS / 2) ?: run {
            device.findObject(By.scrollable(true))?.scrollUntil(Direction.DOWN, Until.findObject(text.selector))
        }
        assertTrue(
            "The benchmark target did not expose ${text.english} / ${text.arabic}",
            objectToClick != null,
        )
        objectToClick!!.click()
        device.waitForIdle()
    }

    private companion object {
        const val INSTRUMENTATION_TARGET_PACKAGE = "com.mudlej.mjgallery.benchmark.test"
        const val TARGET_PACKAGE = "com.mudlej.mjgallery.benchmark"
        const val TIMEOUT_MILLIS = 10_000L
        const val EXPORT_TIMEOUT_MILLIS = 30_000L
        val SETTINGS = LocalizedText("Settings", "الإعدادات")
        val ABOUT = LocalizedText("About", "حول التطبيق")
        val TROUBLESHOOTING = LocalizedText("Troubleshooting", "حل المشكلات")
        val SHARE_A_REPORT = LocalizedText("Share a report", "مشاركة تقرير")
        val REVIEW_EXPORT_TITLE = LocalizedText("Review the report", "مراجعة التقرير")
        val CREATE_EXPORT = LocalizedText("Create report", "إنشاء التقرير")
        val EXPORT_READY = LocalizedText("The report is ready to share.", "التقرير جاهز للمشاركة.")
        val SHARE = LocalizedText("Share", "مشاركة")
    }
}
