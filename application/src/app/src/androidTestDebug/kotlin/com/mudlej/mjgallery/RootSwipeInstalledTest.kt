package com.mudlej.mjgallery

import android.Manifest
import android.os.Build
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootSwipeInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun horizontalSwipesMoveBetweenRootsOnlyAtTheTopLevel() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        fun title(text: String) = device.wait(Until.findObject(By.text(text)), 5_000)
        fun root(label: String) = requireNotNull(device.findObjects(By.text(label)).maxByOrNull { it.visibleBounds.bottom }).click()
        fun top(label: String): Boolean {
            val deadline = SystemClock.uptimeMillis() + 3_000
            while (SystemClock.uptimeMillis() < deadline) {
                if (device.findObjects(By.text(label)).any { it.visibleBounds.top < device.displayHeight / 5 }) return true
                SystemClock.sleep(50)
            }
            return false
        }
        fun swipe(toStart: Boolean) {
            val (from, to) = if (toStart) device.displayWidth * 4 / 5 to device.displayWidth / 5 else device.displayWidth / 5 to device.displayWidth * 4 / 5
            device.swipe(from, device.displayHeight / 2, to, device.displayHeight / 2 + device.displayWidth / 5, 15)
            SystemClock.sleep(600)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            assertNotNull(title("Timeline"))
            root("Timeline")
            assertTrue(top("Timeline"))
            swipe(toStart = true)
            assertTrue("Swiping toward the start edge opens the next root", top("Albums"))
            swipe(toStart = true)
            assertTrue(top("Folders"))
            swipe(toStart = false)
            assertTrue("Swiping toward the end edge returns to the previous root", top("Albums"))
            swipe(toStart = false)
            assertTrue(top("Timeline"))
            swipe(toStart = false)
            assertTrue("The first root has nothing before it", top("Timeline"))

            device.findObject(By.desc("Settings"))?.click() ?: device.findObject(By.descContains("ettings")).click()
            assertTrue(top("Settings"))
            swipe(toStart = true)
            swipe(toStart = false)
            assertTrue("Secondary routes never swipe between roots", top("Settings"))
            device.pressBack()
            assertTrue(top("Timeline"))

            requireNotNull(device.findObjects(By.scrollable(true)).maxByOrNull { it.visibleBounds.height() }).pinchClose(0.5f, 800)
            SystemClock.sleep(600)
            assertTrue("Pinch resizes the grid instead of swiping", top("Timeline"))
        }
    }
}
