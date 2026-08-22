package com.mudlej.mjgallery.benchmark

import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.regex.Pattern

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
        assertEquals(TARGET_PACKAGE, InstrumentationRegistry.getInstrumentation().targetContext.packageName)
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
                device.setOrientationNatural()
                pressHome()
            },
        ) {
            startActivityAndWait()
            assertTrue(
                "The benchmark shell did not expose Settings",
                device.wait(Until.hasObject(By.text("Settings")), TIMEOUT_MILLIS / 2) ||
                    device.wait(Until.hasObject(By.text("الإعدادات")), TIMEOUT_MILLIS / 2),
            )
            device.setOrientationLeft()
            device.waitForIdle()
            assertTrue(
                "The shell was not interactive after configuration recreation",
                device.wait(Until.hasObject(By.text("Settings")), TIMEOUT_MILLIS / 2) ||
                    device.wait(Until.hasObject(By.text("الإعدادات")), TIMEOUT_MILLIS / 2),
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
                device.setOrientationNatural()
                pressHome()
            },
        ) {
            startActivityAndWait()
            clickText(SETTINGS)
            clickText(ABOUT)
            clickText(DIAGNOSTICS)
            clickText(REVIEW_EXPORT)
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
        val objectToClick = device.wait(Until.findObject(text.selector), TIMEOUT_MILLIS)
        assertTrue(
            "The benchmark target did not expose ${text.english} / ${text.arabic}",
            objectToClick != null,
        )
        objectToClick!!.click()
        device.waitForIdle()
    }

    private class LocalizedText(
        val english: String,
        val arabic: String,
    ) {
        val selector = By.text(
            Pattern.compile("^(?:${Pattern.quote(english)}|${Pattern.quote(arabic)})$"),
        )
    }

    private companion object {
        const val TARGET_PACKAGE = "com.mudlej.mjgallery.benchmark"
        const val TIMEOUT_MILLIS = 10_000L
        const val EXPORT_TIMEOUT_MILLIS = 30_000L
        val SETTINGS = LocalizedText("Settings", "الإعدادات")
        val ABOUT = LocalizedText("About", "حول التطبيق")
        val DIAGNOSTICS = LocalizedText("Diagnostics", "التشخيصات")
        val REVIEW_EXPORT = LocalizedText("Review export", "مراجعة التصدير")
        val REVIEW_EXPORT_TITLE = LocalizedText("Review diagnostic export", "مراجعة تصدير التشخيص")
        val CREATE_EXPORT = LocalizedText("Create export", "إنشاء التصدير")
        val EXPORT_READY = LocalizedText(
            "Export is ready for the Android Sharesheet.",
            "التصدير جاهز لواجهة المشاركة في أندرويد.",
        )
        val SHARE = LocalizedText("Share", "مشاركة")
    }
}
