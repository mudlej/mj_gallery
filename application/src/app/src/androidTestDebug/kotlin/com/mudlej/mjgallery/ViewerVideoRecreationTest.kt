package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Color
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.feature.viewer.ViewerViewModel
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerVideoRecreationTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun playingVideoSurvivesActivityRecreationWithMovingPicture() = exercise(resize = false)

    @Test fun playingVideoSurvivesWindowResizeWithMovingPicture() = exercise(resize = true)

    @Test fun playingVideoSurvivesRepeatedNarrowWideWindowsWithMovingPicture() = exercise(resize = false, resizeWidth = true)

    @Test fun playingVideoSurvivesRecreationWithStoppedResourceTrimAndMovingPicture() = exercise(resize = false, trim = true)

    private fun exercise(resize: Boolean, resizeWidth: Boolean = false, trim: Boolean = false) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val idleTimeout = Configurator.getInstance().waitForIdleTimeout
        val previousSizeOverride = device.executeShellCommand("wm size").lineSequence()
            .firstOrNull { it.startsWith("Override size:") }?.substringAfter(':')?.trim()
        val file = File(context.cacheDir, "video-recreation-${System.nanoTime()}.mp4")
        val trimOnStop = ActivityLifecycleCallback { activity, stage ->
            if (trim && activity is ViewerActivity && stage == Stage.STOPPED) {
                activity.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            }
        }
        lateinit var model: ViewerViewModel
        fun await(message: String, condition: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 5000
            while (SystemClock.uptimeMillis() < deadline) {
                if (condition()) return
                SystemClock.sleep(32)
            }
            var windows = ""
            instrumentation.runOnMainSync {
                windows = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<ViewerActivity>().joinToString { "${it.window.decorView.width}x${it.window.decorView.height}" }
            }
            fail("$message; resumedViewer=$windows; screen=${device.displayWidth}x${device.displayHeight}; ${device.executeShellCommand("wm size")}")
        }
        fun pictureLuma(): Int {
            val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            return try {
                val x = bitmap.width / 2 + minOf(bitmap.width, bitmap.height) / 6
                val pixel = bitmap.getPixel(x, bitmap.height / 2)
                if (kotlin.math.abs(Color.red(pixel) - Color.green(pixel)) < 12 &&
                    kotlin.math.abs(Color.red(pixel) - Color.blue(pixel)) < 12) Color.red(pixel) else -1
            } finally { bitmap.recycle() }
        }
        fun assertMovingPicture(phase: String) {
            var first = -1
            await("$phase must display decoded video pixels") {
                pictureLuma().also { first = it } in 25..230
            }
            await("$phase must display changing frames, not a black surface or frozen poster") {
                val current = pictureLuma()
                current in 25..230 && kotlin.math.abs(current - first) >= 16
            }
        }
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE)
        createViewerTestVideo(file)
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/MJViewerRecreation/")
            put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis() + 60_000)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }))
        try {
            Configurator.getInstance().waitForIdleTimeout = 0
            instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(trimOnStop) }
            device.setOrientationPortrait()
            await("Initial window is portrait") { device.displayHeight > device.displayWidth }
            resolver.openOutputStream(uri, "w").use { output -> file.inputStream().use { it.copyTo(checkNotNull(output)) } }
            assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null))
            ActivityScenario.launch(MainActivity::class.java).use {
                val tile = device.wait(Until.findObject(By.descContains(file.name)), 10_000)
                assertNotNull("Fixture must reach the real browser", tile)
                tile!!.click()
                assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                lateinit var original: ViewerActivity
                instrumentation.runOnMainSync {
                    original = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ViewerActivity>().single()
                    model = ViewModelProvider(original)[ViewerViewModel::class.java]
                }
                val play = context.getString(com.mudlej.mjgallery.feature.viewer.R.string.viewer_play)
                assertNotNull(device.wait(Until.findObject(By.desc(play)), 3000))
                device.findObject(By.desc(play)).click()
                await("Fixture must be playing before the trigger") { model.video?.state?.value?.playing == true }
                assertMovingPicture("Before window replacement")
                val narrowWidth = device.displayWidth
                val portraitHeight = device.displayHeight
                val wideWidth = (portraitHeight * 0.85f).toInt()
                repeat(if (resizeWidth) 4 else 1) { iteration ->
                    val targetWidth = if (iteration % 2 == 0) wideWidth else narrowWidth
                    var oldBounds = 0 to 0
                    instrumentation.runOnMainSync {
                        val current = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                            .filterIsInstance<ViewerActivity>().single()
                        oldBounds = current.window.decorView.width to current.window.decorView.height
                    }
                    if (resizeWidth) {
                        instrumentation.runOnMainSync { model.video?.seek(1000) }
                        device.executeShellCommand("wm size ${targetWidth}x$portraitHeight")
                    } else if (resize) device.setOrientationLandscape()
                    else instrumentation.runOnMainSync { original.recreate() }
                    await("Viewer window must be recreated or resized") {
                        var ready = false
                        instrumentation.runOnMainSync {
                            val current = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                                .filterIsInstance<ViewerActivity>().singleOrNull()
                            ready = current != null && if (resizeWidth)
                                (current.window.decorView.width to current.window.decorView.height) != oldBounds
                                else if (resize) current.window.decorView.width > current.window.decorView.height
                                else current !== original
                        }
                        ready
                    }
                    assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 3000))
                    val continued = model.video?.state?.value?.playing == true
                    if (!continued) {
                        assertNotNull("Paused recreation must still offer Play", device.wait(Until.findObject(By.desc(play)), 3000))
                        device.findObject(By.desc(play)).click()
                    }
                    await("Playback must advance after replacement") { model.video?.state?.value?.playing == true }
                    assertMovingPicture("After window replacement $iteration")
                    assertTrue("Configuration/window replacement must retain active playback", continued)
                }
            }
        } finally {
            device.pressBack()
            resolver.delete(uri, null, null)
            file.delete()
            instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(trimOnStop) }
            if (resizeWidth) device.executeShellCommand(previousSizeOverride?.let { "wm size $it" } ?: "wm size reset")
            device.unfreezeRotation()
            Configurator.getInstance().waitForIdleTimeout = idleTimeout
        }
    }
}
