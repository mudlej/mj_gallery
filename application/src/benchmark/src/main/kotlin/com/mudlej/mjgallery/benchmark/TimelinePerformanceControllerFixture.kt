package com.mudlej.mjgallery.benchmark

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue

internal class TimelinePerformanceControllerFixture : AutoCloseable {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)
    private val contract = TimelinePerformanceContract
    private val sampler = TimelineJumpSampler(context, device)

    fun runLatencyControl() {
        val controlStartNanos = SystemClock.elapsedRealtimeNanos()
        markRunActive()
        verifyDeviceProfile()
        prepareTarget()
        configureTimelineGrid()
        val publishStartNanos = SystemClock.elapsedRealtimeNanos()
        val manifest = TimelineMediaStoreCorpus(context).ensurePublished()
        val corpusPublishMillis = elapsedMillisSince(publishStartNanos)
        startTarget()
        val columns = sampler.awaitColumnCount()
        check(columns == contract.EXPECTED_COLUMNS) {
            "Timeline performance requires exactly ${contract.EXPECTED_COLUMNS} columns, observed $columns"
        }
        val scenarioStartNanos = SystemClock.elapsedRealtimeNanos()
        val samples = contract.SCENARIOS.map { sampler.measureJump(it, columns, manifest) }
        val scenarioRunMillis = elapsedMillisSince(scenarioStartNanos)
        val report = TimelinePerformanceReport(
            sourceRevision = checkNotNull(argument(contract.SOURCE_REVISION_ARGUMENT)),
            sourceDirty = argument(contract.SOURCE_DIRTY_ARGUMENT)?.toBooleanStrictOrNull()
                ?: error("Host did not provide sourceDirty"),
            sourceManifestSha256 = requiredSha256Argument(contract.SOURCE_MANIFEST_ARGUMENT),
            targetApkSha256 = requiredSha256Argument(contract.TARGET_APK_ARGUMENT),
            controllerApkSha256 = requiredSha256Argument(contract.CONTROLLER_APK_ARGUMENT),
            deviceFingerprint = Build.FINGERPRINT,
            sdkInt = Build.VERSION.SDK_INT,
            deviceIsEmulator = true,
            displayWidthPixels = device.displayWidth,
            displayHeightPixels = device.displayHeight,
            densityDpi = context.resources.configuration.densityDpi,
            fontScalePermille = (context.resources.configuration.fontScale * contract.FONT_SCALE_DENOMINATOR).roundToInt(),
            animationsDisabled = true,
            externalAccessibilityServicesEnabled = false,
            corpusRunToken = manifest.runToken,
            corpusPublishMillis = corpusPublishMillis,
            controlRunMillis = elapsedMillisSince(controlStartNanos),
            scenarioRunMillis = scenarioRunMillis,
            corpusSize = manifest.entries.size,
            columns = columns,
            samples = samples,
        )
        val reportFile = writeReport(report)
        instrumentation.sendStatus(2, Bundle().apply {
            putString(contract.REPORT_STATUS_KEY, reportFile.absolutePath)
        })
        val failures = samples.mapNotNull(TimelinePerformanceSample::failure)
        assertTrue("Timeline performance development gate failed; report=$reportFile; " +
            failures.joinToString(separator = "; "), failures.isEmpty())
    }

    fun removeOwnedCorpus() {
        grantImagePermission(instrumentation.context.packageName)
        TimelineMediaStoreCorpus(context).deleteAll()
        val marker = activeRunMarker()
        if (marker.exists()) {
            check(marker.delete()) {
                "Timeline performance cleanup could not remove its active-run marker"
            }
        }
    }

    override fun close() {
        device.unfreezeRotation()
    }

    private fun markRunActive() {
        val marker = activeRunMarker()
        check(!marker.exists()) { "Timeline performance run marker already exists" }
        marker.writeText("active\n")
    }

    private fun activeRunMarker(): File = File(context.filesDir, contract.ACTIVE_RUN_MARKER)

    private fun verifyDeviceProfile() {
        check(Build.VERSION.SDK_INT == contract.EXPECTED_SDK_INT) {
            "Timeline performance requires Android API ${contract.EXPECTED_SDK_INT}"
        }
        check(shell("getprop ro.kernel.qemu") == "1") {
            "Timeline performance development evidence requires an emulator"
        }
        check(device.displayWidth == contract.EXPECTED_DISPLAY_WIDTH_PIXELS)
        check(device.displayHeight == contract.EXPECTED_DISPLAY_HEIGHT_PIXELS)
        check(context.resources.configuration.densityDpi == contract.EXPECTED_DENSITY_DPI)
        check((context.resources.configuration.fontScale * contract.FONT_SCALE_DENOMINATOR).roundToInt() ==
            contract.EXPECTED_FONT_SCALE_PERMILLE)
        contract.ANIMATION_SCALE_SETTINGS.forEach { setting ->
            check(shell("settings get global $setting").toFloatOrNull() == 0f) {
                "Timeline performance requires disabled $setting"
            }
        }
        check(shell("settings get secure enabled_accessibility_services") == "null") {
            "Timeline performance requires no external accessibility services"
        }
    }

    private fun prepareTarget() {
        device.setOrientationNatural()
        assertEquals("Success", shell("pm clear ${contract.TARGET_PACKAGE}"))
        grantImagePermission(contract.TARGET_PACKAGE)
        MediaManagementAccess.allow(contract.TARGET_PACKAGE)
        grantImagePermission(instrumentation.context.packageName)
        shell("cmd locale set-app-locales ${contract.TARGET_PACKAGE} --user 0 --locales en")
        shell("am force-stop ${contract.TARGET_PACKAGE}")
    }

    private fun configureTimelineGrid() {
        val output = shell("am start -W -n ${contract.TARGET_PACKAGE}/com.mudlej.mjgallery.MainActivity")
        assertTrue("Timeline grid setup did not launch the benchmark target: $output", output.contains("Status: ok"))
        click(SETTINGS)
        click(BROWSING)
        click(TIMELINE_GRID)
        setNarrowGridColumns(contract.EXPECTED_COLUMNS)
        click(DONE)
        assertNotNull(
            "Timeline grid setup did not persist the two-column summary",
            device.wait(Until.findObject(By.text(TWO_COLUMN_SUMMARY)), GRID_SETUP_TIMEOUT_MILLIS),
        )
        shell("am force-stop ${contract.TARGET_PACKAGE}")
    }

    private fun click(text: LocalizedText) {
        val node = text.find(device, GRID_SETUP_TIMEOUT_MILLIS) ?: run {
            device.findObjects(By.scrollable(true)).forEach { scrollable ->
                runCatching { scrollable.scroll(Direction.DOWN, 0.9f) }
            }
            device.waitForIdle()
            text.find(device, GRID_SETUP_TIMEOUT_MILLIS / 2)
        }
        assertNotNull("Timeline grid setup did not expose ${text.english} / ${text.arabic}", node)
        val target = clickableAncestor(node!!)
        assertNotNull("${text.english} / ${text.arabic} did not expose a click action", target)
        target!!.click()
        device.waitForIdle()
    }

    private fun setNarrowGridColumns(columns: Int) {
        val expected = "$columns columns"
        val fraction = (columns - 1) / (NARROW_SLIDER_MAX_COLUMNS - 1).toFloat()
        repeat(10) {
            device.waitForIdle()
            val slider = device.wait(
                Until.findObject(By.descStartsWith(NARROW_SLIDER_LABEL)),
                GRID_SETUP_TIMEOUT_MILLIS,
            ) ?: throw AssertionError("Timeline grid dialog did not expose the Narrow screens slider")
            if (slider.contentDescription.endsWith(expected)) return
            val bounds = slider.visibleBounds
            device.click(
                (bounds.left + SLIDER_EDGE + (bounds.width() - 2 * SLIDER_EDGE) * fraction).toInt(),
                bounds.centerY(),
            )
            SystemClock.sleep(300)
        }
        throw AssertionError("Narrow screens slider did not reach $expected")
    }

    private fun clickableAncestor(node: UiObject2): UiObject2? {
        var current: UiObject2? = node
        repeat(6) {
            if (current?.isClickable == true) return current
            current = runCatching { current?.parent }.getOrNull()
        }
        return null
    }

    private fun grantImagePermission(packageName: String) {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        val output = shell("pm grant $packageName $permission")
        assertTrue("Could not grant $permission to $packageName: $output", output.isEmpty())
    }

    private fun startTarget() {
        val output = shell("am start -W -n ${contract.TARGET_PACKAGE}/com.mudlej.mjgallery.MainActivity")
        assertTrue("Benchmark target did not launch: $output", output.contains("Status: ok"))
        val scrubber = sampler.waitForScrubber(contract.INDEX_TIMEOUT_MILLIS)
        try {
            assertTrue("Timeline scrubber did not become available after corpus publication", scrubber != null)
        } finally {
            scrubber?.recycle()
        }
    }

    private fun requiredSha256Argument(name: String): String = checkNotNull(argument(name)).also { value ->
        check(value.matches(contract.SHA256_PATTERN)) { "Host provided malformed $name" }
    }

    private fun argument(name: String): String? = InstrumentationRegistry.getArguments().getString(name)

    private fun writeReport(report: TimelinePerformanceReport): File {
        val directory = checkNotNull(context.getExternalFilesDir("timeline-performance"))
        check(directory.exists() || directory.mkdirs())
        return File(directory, "latest.json").apply { writeText(report.toJson()) }
    }

    private fun shell(command: String): String = device.executeShellCommand(command).trim()

    private fun elapsedMillisSince(startNanos: Long): Int = (
        (SystemClock.elapsedRealtimeNanos() - startNanos + contract.NANOS_PER_MILLI - 1L) /
            contract.NANOS_PER_MILLI
        ).toInt()

    private companion object {
        const val GRID_SETUP_TIMEOUT_MILLIS = 10_000L
        const val SLIDER_EDGE = 8
        const val NARROW_SLIDER_MAX_COLUMNS = 5
        const val NARROW_SLIDER_LABEL = "Narrow screens"
        const val TWO_COLUMN_SUMMARY = "Narrow: 2 \u00b7 Wide: Automatic"
        val SETTINGS = LocalizedText("Settings", "الإعدادات")
        val BROWSING = LocalizedText("Browsing", "التصفح")
        val TIMELINE_GRID = LocalizedText("Timeline", "المخطط الزمني")
        val DONE = LocalizedText("Done", "تم")
    }
}
