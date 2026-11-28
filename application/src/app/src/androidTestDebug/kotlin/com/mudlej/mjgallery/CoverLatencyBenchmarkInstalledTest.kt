package com.mudlej.mjgallery

import android.Manifest
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.library.LibraryState
import org.junit.Assume.assumeTrue
import org.junit.Test

class CoverLatencyBenchmarkInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun albumCoversAfterColdStart() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        listOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
            .forEach { instrumentation.uiAutomation.grantRuntimePermission(context.packageName, it) }
        val fixture = context.contentResolver.query(MediaStore.Files.getContentUri("external"), arrayOf(MediaStore.MediaColumns._ID),
            "${MediaStore.MediaColumns.DISPLAY_NAME} LIKE 'MJBench-%.%'", null, null)?.use { it.count } ?: 0
        assumeTrue("Push the MJBench fixture to run this benchmark", fixture > 0)
        val device = UiDevice.getInstance(instrumentation)
        fun library() = (context.applicationContext as MjGalleryApplication).libraryCoordinator.state.value
        val ready = SystemClock.uptimeMillis() + 60_000
        while (SystemClock.uptimeMillis() < ready && library() !is LibraryState.Ready) SystemClock.sleep(50)
        SystemClock.sleep(2_000)

        val launched = SystemClock.uptimeMillis()
        ActivityScenario.launch(MainActivity::class.java).use {
            val albums = requireNotNull(device.wait(Until.findObject(By.text("Albums")), 10_000))
            SystemClock.sleep((launched + TAP_AFTER_LAUNCH_MS - SystemClock.uptimeMillis()).coerceAtLeast(0))
            requireNotNull(device.findObjects(By.text("Albums")).maxByOrNull { it.visibleBounds.bottom } ?: albums).click()
            val phases = mutableListOf(measure(device, "open", SystemClock.uptimeMillis()))
            repeat(3) { index ->
                device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 4, 20)
                phases += measure(device, "scroll${index + 1}", SystemClock.uptimeMillis())
            }
            android.util.Log.i("MJCoverBench", "fixture=$fixture tapAfterLaunchMs=$TAP_AFTER_LAUNCH_MS\n" + phases.joinToString("\n"))
        }
    }

    private fun measure(device: UiDevice, phase: String, start: Long): String {
        val drawnAt = linkedMapOf<String, Long>()
        var seen = emptySet<String>()
        var screenshots = 0
        while (SystemClock.uptimeMillis() - start < PHASE_TIMEOUT_MS) {
            val covers = device.findObjects(By.descContains("MJBench-")).mapNotNull { node ->
                try {
                    val name = Regex("MJBench-\\d+[pv]").find(node.contentDescription ?: "")?.value ?: return@mapNotNull null
                    val bounds = node.visibleBounds
                    if (bounds.height() < bounds.width() + 40) null
                    else name to Rect(bounds.left, bounds.top, bounds.right, bounds.top + bounds.width())
                } catch (_: StaleObjectException) { null }
            }
            val shot = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot() ?: continue
            screenshots++
            val now = SystemClock.uptimeMillis() - start
            try {
                covers.forEach { (name, rect) -> if (name !in drawnAt && drawn(shot, rect)) drawnAt[name] = now }
            } finally { shot.recycle() }
            seen = covers.map { it.first }.toSet()
            if (seen.isNotEmpty() && seen.all { it in drawnAt }) break
        }
        drawnAt.keys.retainAll(seen)
        val videos = drawnAt.filterKeys { it.endsWith("v") }.values
        val photos = drawnAt.filterKeys { it.endsWith("p") }.values
        return "$phase visible=${seen.size} drawn=${drawnAt.size} firstMs=${drawnAt.values.minOrNull()} allMs=${
            if (seen.all { it in drawnAt }) drawnAt.values.maxOrNull() else "timeout"} videoAllMs=${videos.maxOrNull()} photoAllMs=${
            photos.maxOrNull()} screenshots=$screenshots missing=${seen - drawnAt.keys} at=$drawnAt"
    }

    private fun drawn(shot: Bitmap, rect: Rect): Boolean {
        val colors = mutableMapOf<Int, Int>()
        var luma = 0.0
        var samples = 0
        for (row in 0 until 8) for (column in 0 until 8) {
            val x = rect.left + rect.width() * (10 + column * 11) / 100
            val y = rect.top + rect.height() * (10 + row * 11) / 100
            if (x !in 0 until shot.width || y !in 0 until shot.height) continue
            val color = shot.getPixel(x, y)
            colors.merge(color shr 3 and 0x1f1f1f, 1, Int::plus)
            luma += 0.299 * (color shr 16 and 0xff) + 0.587 * (color shr 8 and 0xff) + 0.114 * (color and 0xff)
            samples++
        }
        return samples > 0 && ((colors.values.max() < samples * 0.6) || luma / samples < 30)
    }

    private companion object {
        const val TAP_AFTER_LAUNCH_MS = 1_500L
        const val PHASE_TIMEOUT_MS = 20_000L
    }
}
