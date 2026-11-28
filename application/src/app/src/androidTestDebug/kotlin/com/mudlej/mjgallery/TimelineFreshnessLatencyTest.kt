package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.design.R as DesignR
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineFreshnessLatencyTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test
    fun publishedImagesReachTheGridDuringBrowsingOpeningAndTabReturn() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val idleTimeout = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val resolver = context.contentResolver
        resolver.delete(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            "${MediaStore.Images.Media.RELATIVE_PATH} = ? AND ${MediaStore.Images.Media.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?",
            arrayOf("Pictures/MJTimelineLatency/", "mj-latency-%", context.packageName))
        val uris = mutableListOf<Uri>()
        val timings = mutableListOf<String>()
        fun pending(name: String): Uri {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJTimelineLatency/")
                put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
            uris += uri
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(0xff336699.toInt())
                resolver.openOutputStream(uri, "w").use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(it))) }
            } finally { bitmap.recycle() }
            return uri
        }
        fun publish(uri: Uri) {
            assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
        }
        fun root(label: Int) {
            instrumentation.uiAutomation.dropCachedTree()
            val selector = By.text(context.getString(label))
            requireNotNull(device.findObjects(selector).maxByOrNull { it.visibleBounds.bottom }).click()
            val deadline = SystemClock.uptimeMillis() + 5_000
            do {
                instrumentation.uiAutomation.dropCachedTree()
                if (device.findObjects(selector).any { it.parent?.isSelected == true }) return
                SystemClock.sleep(16)
            } while (SystemClock.uptimeMillis() < deadline)
            error("Root did not become selected: ${context.getString(label)}")
        }
        fun visible(name: String, timeout: Long): UiObject2? {
            val deadline = SystemClock.uptimeMillis() + timeout
            do {
                instrumentation.uiAutomation.dropCachedTree()
                device.findObject(By.descContains(name))?.let { return it }
                SystemClock.sleep(16)
            } while (SystemClock.uptimeMillis() < deadline)
            return null
        }
        try {
            val seedName = "mj-latency-seed-${System.nanoTime()}.png"
            publish(pending(seedName))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                assertNotNull(visible(seedName, 5_000))
                for (mode in listOf("foreground", "tab-return", "folders-return", "activity-opening", "albums-foreground")) {
                    repeat(3) { iteration ->
                        val name = "mj-latency-$mode-${System.nanoTime()}.png"
                        val uri = pending(name)
                        if (mode == "tab-return") root(DesignR.string.design_nav_albums)
                        if (mode == "folders-return") root(DesignR.string.design_nav_folders)
                        if (mode == "albums-foreground") root(DesignR.string.design_nav_albums)
                        if (mode == "activity-opening") scenario.recreate()
                        val started = SystemClock.elapsedRealtimeNanos()
                        publish(uri)
                        if (mode == "tab-return" || mode == "folders-return") root(DesignR.string.design_nav_timeline)
                        val expected = if (mode == "albums-foreground") {
                            "MJTimelineLatency, ${uris.size} items"
                        } else name
                        val tile = visible(expected, 3_000)
                        if (tile == null) {
                            scenario.onActivity { activity ->
                                timings += "failure mode=$mode iteration=$iteration library=${(activity.application as MjGalleryApplication).libraryCoordinator.state.value}"
                            }
                            InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let {
                                device.dumpWindowHierarchy(File(it, "timeline-freshness-failure.xml"))
                                device.takeScreenshot(File(it, "timeline-freshness-failure.png"))
                            }
                        }
                        assertNotNull("$mode/$iteration: published image did not reach the grid", tile)
                        val elapsedMs = (SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0
                        timings += "mode=$mode iteration=$iteration visibleMs=$elapsedMs"
                        System.out.println("Timeline freshness: ${timings.last()}")
                        if (mode == "albums-foreground") root(DesignR.string.design_nav_timeline)
                    }
                }
            }
        } finally {
            Configurator.getInstance().waitForIdleTimeout = idleTimeout
            uris.forEach { resolver.delete(it, null, null) }
            InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let {
                File(it, "timeline-freshness-latency.txt").writeText(timings.joinToString("\n"))
            }
        }
    }
}
