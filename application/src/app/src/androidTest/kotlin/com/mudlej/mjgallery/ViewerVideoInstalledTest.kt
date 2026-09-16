package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Until
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerVideoInstalledTest {
    @Test fun localVideoShowsPosterPlaysPausesMutesAndReplays() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val resolver = context.contentResolver
        val idleTimeout = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        val file = File(context.cacheDir, "viewer-test-${System.nanoTime()}.mp4")
        val name = file.name
        fun hasControl(label: String, timeoutMillis: Long = 3000): Boolean {
            val deadline = android.os.SystemClock.uptimeMillis() + timeoutMillis
            do {
                instrumentation.uiAutomation.clearCache()
                if (device.hasObject(By.desc(label))) return true
                android.os.SystemClock.sleep(16)
            } while (android.os.SystemClock.uptimeMillis() < deadline)
            return false
        }
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE)
        createViewerTestVideo(file)
        val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/MJViewerTest/")
            put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis() + 60_000)
            put(MediaStore.Video.Media.DURATION, 3000)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }))
        try {
            resolver.openOutputStream(uri, "w").use { output -> file.inputStream().use { it.copyTo(requireNotNull(output)) } }
            assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null))
            ActivityScenario.launch(MainActivity::class.java).use {
                val tile = device.wait(Until.findObject(By.descContains(name)), 10_000)
                assertNotNull(tile)
                tile!!.click()
                assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5_000))
                instrumentation.runOnMainSync {
                    val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<ViewerActivity>().single()
                    val model = androidx.lifecycle.ViewModelProvider(activity)[com.mudlej.mjgallery.feature.viewer.ViewerViewModel::class.java]
                    val selected = checkNotNull(model.state.value.request).item
                    val absent = com.mudlej.mjgallery.domain.media.MediaKey.create(selected.key.volumeName,
                        selected.key.kind, Long.MAX_VALUE).getOrNull()!!
                    model.video.select(selected.copy(key = absent))
                    model.video.select(selected)
                }
                val play = device.wait(Until.findObject(By.desc("Play")), 3_000)
                assertNotNull(play)
                assertTrue("Initial Play must be a large central target", play!!.parent.visibleBounds.width() >=
                    (64 * context.resources.displayMetrics.density).toInt())
                play.click()
                assertTrue(hasControl("Pause"))
                assertFalse("An obsolete failed prepare must not mark the selected video failed",
                    device.hasObject(By.text(context.getString(com.mudlej.mjgallery.feature.viewer.R.string.viewer_load_failed))))
                device.findObject(By.desc("Pause")).click()
                val paused = hasControl("Play")
                if (!paused) {
                    instrumentation.runOnMainSync {
                        val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<ViewerActivity>().single()
                        val model = androidx.lifecycle.ViewModelProvider(activity)[com.mudlej.mjgallery.feature.viewer.ViewerViewModel::class.java]
                        System.out.println("Video state after Pause: ${model.video.state.value}")
                    }
                    val xml = java.io.ByteArrayOutputStream()
                    device.dumpWindowHierarchy(xml)
                    System.out.println(xml.toString().replace("><", ">\n<"))
                }
                assertTrue("Paused controls must expose Play", paused)
                device.findObject(By.desc("Mute")).click()
                assertTrue(hasControl("Unmute"))
                device.findObject(By.desc("Play")).click()
                assertTrue(hasControl("Replay", 6000))
                device.findObject(By.desc("Replay")).click()
                assertTrue(hasControl("Pause"))
                device.pressBack()
                assertTrue(device.wait(Until.gone(By.res("media-viewer")), 3_000))
            }
        } finally {
            device.pressBack()
            resolver.delete(uri, null, null)
            file.delete()
            Configurator.getInstance().waitForIdleTimeout = idleTimeout
        }
    }
}
