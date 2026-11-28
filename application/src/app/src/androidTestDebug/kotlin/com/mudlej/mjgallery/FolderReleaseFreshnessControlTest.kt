package com.mudlej.mjgallery

import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.StaleObjectException
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@TimelineGridInstalledControl
@RunWith(AndroidJUnit4::class)
class FolderReleaseFreshnessControlTest {
    @Test fun nestedPathSurvivesBackgroundProcessDeath() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val token = System.nanoTime()
        val name = "process-folder-$token.png"
        val folder = "MJProcess$token"
        val uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$folder/A/B/C/D/")
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        fun waitFor(selector: BySelector): UiObject2 {
            val end = SystemClock.uptimeMillis() + 5_000
            do {
                instrumentation.uiAutomation.clearCache()
                device.findObject(selector)?.let { return it }
                SystemClock.sleep(16)
            } while (SystemClock.uptimeMillis() < end)
            error("Restored release UI did not reach $selector")
        }
        try {
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try { context.contentResolver.openOutputStream(uri, "w").use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(it)))
            } } finally { bitmap.recycle() }
            assertEquals(1, context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
            device.executeShellCommand("am start -n $RELEASE/.MainActivity")
            waitFor(By.text("Folders"))
            requireNotNull(device.findObjects(By.text("Folders")).maxByOrNull { it.visibleBounds.bottom }).click()
            for (child in listOf("Pictures", folder, "A", "B", "C", "D")) waitFor(By.descStartsWith("Folder $child,")).click()
            waitFor(By.descContains(name))
            val originalPid = device.executeShellCommand("pidof $RELEASE").trim()
            device.pressHome()
            device.waitForIdle()
            device.executeShellCommand("am kill $RELEASE")
            val deadline = SystemClock.uptimeMillis() + 5_000
            while (device.executeShellCommand("pidof $RELEASE").trim() == originalPid && SystemClock.uptimeMillis() < deadline) {
                SystemClock.sleep(16)
            }
            assertTrue("Release process was not killed", device.executeShellCommand("pidof $RELEASE").trim() != originalPid)
            device.executeShellCommand("am start -n $RELEASE/.MainActivity")
            waitFor(By.descContains(name))
            repeat(6) { device.pressBack(); device.waitForIdle() }
            waitFor(By.text("Timeline")).click()
        } finally { context.contentResolver.delete(uri, null, null) }
    }

    @Test fun coldProcessAndFoldersReturnPreserveImageFreshness() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        check(context.packageName != RELEASE)
        val device = UiDevice.getInstance(instrumentation)
        val idle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        val uris = mutableListOf<Uri>()
        val timings = mutableListOf<String>()
        val rootCenters = mutableMapOf<String, Pair<Int, Int>>()
        fun waitFor(selector: BySelector): UiObject2 {
            val end = SystemClock.uptimeMillis() + 5_000
            do {
                instrumentation.uiAutomation.clearCache()
                device.findObject(selector)?.let { return it }
                SystemClock.sleep(16)
            } while (SystemClock.uptimeMillis() < end)
            error("Release UI did not reach $selector")
        }
        fun root(label: String) {
            waitFor(By.text(label))
            val end = SystemClock.uptimeMillis() + 5_000
            while (label !in rootCenters) {
                try {
                    instrumentation.uiAutomation.clearCache()
                    val bounds = requireNotNull(device.findObjects(By.text(label)).maxByOrNull { it.visibleBounds.bottom }).visibleBounds
                    rootCenters[label] = bounds.centerX() to bounds.centerY()
                } catch (stale: StaleObjectException) {
                    if (SystemClock.uptimeMillis() >= end) throw stale
                }
            }
            val point = rootCenters.getValue(label)
            device.click(point.first, point.second)
            do {
                try {
                    instrumentation.uiAutomation.clearCache()
                    if (device.findObjects(By.text(label)).any { it.parent?.isSelected == true }) return
                } catch (_: StaleObjectException) {
                }
                SystemClock.sleep(16)
            } while (SystemClock.uptimeMillis() < end)
            error("Root did not become selected: $label")
        }
        fun start() { device.executeShellCommand("am start -n $RELEASE/.MainActivity") }
        try {
            start()
            root("Timeline")
            root("Folders")
            root("Timeline")
            for (mode in listOf("cold-process", "foreground", "folders-return")) {
                repeat(5) { iteration ->
                    val name = "release-fresh-${System.nanoTime()}.png"
                    val uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJReleaseFreshness/")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    }))
                    uris += uri
                    val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                    try {
                        bitmap.eraseColor(0xff336699.toInt())
                        context.contentResolver.openOutputStream(uri, "w").use {
                            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(it)))
                        }
                    } finally { bitmap.recycle() }
                    if (mode == "folders-return") root("Folders")
                    if (mode == "cold-process") device.executeShellCommand("am force-stop $RELEASE")
                    val started = SystemClock.elapsedRealtimeNanos()
                    assertEquals(1, context.contentResolver.update(uri, ContentValues().apply {
                        put(MediaStore.Images.Media.IS_PENDING, 0)
                    }, null, null))
                    if (mode == "cold-process") start()
                    if (mode == "folders-return") {
                        val point = rootCenters.getValue("Timeline")
                        device.click(point.first, point.second)
                    }
                    waitFor(By.descContains(name))
                    timings += "mode=$mode iteration=$iteration visibleMs=${(SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0}"
                }
            }
        } finally {
            uris.forEach { context.contentResolver.delete(it, null, null) }
            Configurator.getInstance().waitForIdleTimeout = idle
            File(context.filesDir, "folder-release-freshness.txt").writeText(timings.joinToString("\n"))
        }
    }

    private companion object { const val RELEASE = "com.mudlej.mjgallery" }
}
