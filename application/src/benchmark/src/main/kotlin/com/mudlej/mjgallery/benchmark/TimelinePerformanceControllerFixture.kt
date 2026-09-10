package com.mudlej.mjgallery.benchmark

import android.Manifest
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import java.io.File
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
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
        check(activeRunMarker().isFile) {
            "Timeline performance cleanup requires this installation's active-run marker"
        }
        grantImagePermission(instrumentation.context.packageName)
        TimelineMediaStoreCorpus(context).deleteAll()
        check(activeRunMarker().delete()) {
            "Timeline performance cleanup could not remove its active-run marker"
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
        grantImagePermission(instrumentation.context.packageName)
        shell("cmd locale set-app-locales ${contract.TARGET_PACKAGE} --user 0 --locales en")
        shell("am force-stop ${contract.TARGET_PACKAGE}")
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
}
