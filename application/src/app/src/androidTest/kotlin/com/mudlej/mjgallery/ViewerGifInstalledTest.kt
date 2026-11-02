package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.feature.viewer.ViewerViewModel
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerGifInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun gifAutoplaysUsesVideoControlsHonorsLoopsAndPauses() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val prefix = "mj-gif-${System.nanoTime()}"
        val rows = mutableListOf<Uri>()
        val originalLocales = AppCompatDelegate.getApplicationLocales()
        val animatorScale = device.executeShellCommand("settings get global animator_duration_scale").trim()
        device.executeShellCommand("settings put global animator_duration_scale 0")
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        fun insert(name: String, infinite: Boolean): Uri {
            val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/gif")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJGifTest/")
                put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis() + if (infinite) 2_000 else 1_000)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
            rows += uri
            resolver.openOutputStream(uri, "w").use { requireNotNull(it).write(createViewerTestGif(infinite)) }
            assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
            return uri
        }
        fun model(): ViewerViewModel {
            lateinit var value: ViewerViewModel
            instrumentation.runOnMainSync {
                val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<ViewerActivity>().single()
                value = ViewModelProvider(activity)[ViewerViewModel::class.java]
            }
            return value
        }
        fun await(message: String, condition: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 5000
            while (SystemClock.uptimeMillis() < deadline) {
                instrumentation.uiAutomation.clearCache()
                if (condition()) return
                SystemClock.sleep(16)
            }
            fail(message)
        }
        fun doubleTap() {
            instrumentation.runOnMainSync {
                val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<ViewerActivity>().single()
                val view = activity.window.decorView
                val start = SystemClock.uptimeMillis()
                repeat(2) { tap ->
                    val down = start + tap * 100
                    for (action in listOf(android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP)) {
                        val event = android.view.MotionEvent.obtain(down, down + if (action == android.view.MotionEvent.ACTION_UP) 20 else 0,
                            action, view.width / 2f, view.height / 2f, 0)
                        event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
                        try { assertTrue(view.dispatchTouchEvent(event)) } finally { event.recycle() }
                    }
                }
            }
        }
        fun zoomDescription(): String? {
            instrumentation.uiAutomation.clearCache()
            fun find(node: android.view.accessibility.AccessibilityNodeInfo?): String? {
                if (node == null) return null
                if (node.contentDescription?.contains(prefix) == true && node.stateDescription != null) {
                    return node.stateDescription.toString()
                }
                return (0 until node.childCount).firstNotNullOfOrNull { find(node.getChild(it)) }
            }
            return instrumentation.uiAutomation.windows.firstNotNullOfOrNull { find(it.root) }
                ?: find(instrumentation.uiAutomation.rootInActiveWindow)
        }
        try {
            insert("$prefix-infinite.gif", infinite = true)
            insert("$prefix-finite.gif", infinite = false)
            ActivityScenario.launch(MainActivity::class.java).use {
                val tile = device.wait(Until.findObject(By.descContains("$prefix-infinite.gif")), 10_000)
                assertNotNull(tile)
                tile!!.click()
                assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                await("GIF media must autoplay even when UI animator scale is zero") { model().gif?.state?.value?.playing == true }
                assertTrue(device.hasObject(By.text("GIF")))
                assertTrue(device.hasObject(By.desc("Pause")))
                assertFalse(device.hasObject(By.desc("Mute")))
                assertTrue(device.hasObject(By.desc("Playback position")))
                val opened = checkNotNull(model().gif).state.value.frameVersion
                await("GIF pixels must advance") { checkNotNull(model().gif).state.value.frameVersion > opened }
                val beforePause = checkNotNull(model().gif).state.value.frameVersion
                device.findObject(By.desc("Pause")).click()
                await("Pause must stop playback") { !checkNotNull(model().gif).state.value.playing }
                val paused = checkNotNull(model().gif).state.value.frameVersion
                SystemClock.sleep(500)
                assertEquals("Paused GIF must retain its frame", paused, checkNotNull(model().gif).state.value.frameVersion)
                assertTrue(paused >= beforePause)
                device.findObject(By.desc("Forward 5 seconds")).click()
                await("Seek must display its target frame") { checkNotNull(model().gif).state.value.frameVersion > paused }
                instrumentation.uiAutomation.waitForIdle(100, 1000)
                val sought = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let {
                        File(it).mkdirs()
                        File(it, "gif-sought-frame.png").outputStream().use { output ->
                            sought.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
                        }
                    }
                    val pixel = sought.getPixel(sought.width / 2, sought.height / 2)
                    assertTrue("Seek must render the second GIF frame: ${Integer.toHexString(pixel)}",
                        android.graphics.Color.red(pixel) > 200)
                } finally {
                    sought.recycle()
                }
                val fitZoom = zoomDescription()
                assertNotNull("GIF must expose its zoom state", fitZoom)
                doubleTap()
                val zoomDeadline = SystemClock.uptimeMillis() + 3000
                while (zoomDescription() == fitZoom && SystemClock.uptimeMillis() < zoomDeadline) SystemClock.sleep(16)
                assertNotEquals("Double-tap must zoom a live GIF", fitZoom, zoomDescription())
                instrumentation.uiAutomation.waitForIdle(300, 3000)
                val zoomed = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                try {
                    InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let {
                        File(it).mkdirs()
                        File(it, "gif-zoomed.png").outputStream().use { output ->
                            zoomed.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, output)
                        }
                    }
                } finally {
                    zoomed.recycle()
                }
                device.findObject(By.desc("Play")).click()
                await("Play must resume an infinite GIF") { checkNotNull(model().gif).state.value.playing }
                device.setOrientationLandscape()
                await("GIF must keep playing through rotation") {
                    device.displayWidth > device.displayHeight && device.hasObject(By.text("GIF")) &&
                        runCatching { checkNotNull(model().gif).state.value.playing }.getOrDefault(false)
                }
                instrumentation.runOnMainSync { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ar")) }
                await("Arabic recreation must retain GIF playback") {
                    device.hasObject(By.desc("إيقاف مؤقت")) &&
                        runCatching { checkNotNull(model().gif).state.value.playing }.getOrDefault(false)
                }
                instrumentation.runOnMainSync { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("en")) }
                device.setOrientationPortrait()
                await("Portrait must restore before paging") {
                    device.displayHeight > device.displayWidth &&
                        runCatching { checkNotNull(model().gif).state.value.playing }.getOrDefault(false)
                }
                device.pressBack()
                assertTrue(device.wait(Until.gone(By.res("media-viewer")), 3000))
                val finiteTile = device.wait(Until.findObject(By.descContains("$prefix-finite.gif")), 5000)
                assertNotNull("Finite GIF must remain reachable after returning", finiteTile)
                finiteTile!!.click()
                assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                await("Finite GIF must autoplay") { model().gif?.state?.value?.playing == true }
                await("Finite GIF must become selected") {
                    model().state.value.request?.item?.displayName == "$prefix-finite.gif"
                }
                await("Finite GIF must honor its single source play") { checkNotNull(model().gif).state.value.ended }
                assertTrue(device.hasObject(By.desc("Replay")))
                assertTrue(device.hasObject(By.text("GIF")))
                device.findObject(By.desc("Replay")).click()
                await("Replay must start a fresh finite run") { checkNotNull(model().gif).state.value.playing }
                InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let {
                    File(it).mkdirs()
                    assertTrue(device.takeScreenshot(File(it, "gif-controls.png")))
                }
                device.pressBack()
                assertTrue(device.wait(Until.gone(By.res("media-viewer")), 3000))
            }
        } finally {
            device.pressBack()
            device.unfreezeRotation()
            instrumentation.runOnMainSync { AppCompatDelegate.setApplicationLocales(originalLocales) }
            rows.forEach { resolver.delete(it, null, null) }
            device.executeShellCommand("settings put global animator_duration_scale $animatorScale")
        }
    }
}
