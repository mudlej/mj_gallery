package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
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
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun localVideoShowsPosterPlaysPausesMutesAndReplays() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val resolver = context.contentResolver
        val originalLocales = AppCompatDelegate.getApplicationLocales()
        val idleTimeout = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        val file = File(context.cacheDir, "viewer-test-${System.nanoTime()}.mp4")
        val name = file.name
        fun hasControl(label: String, timeoutMillis: Long = 3000,
            matches: (androidx.test.uiautomator.UiObject2) -> Boolean = { true }): Boolean {
            val deadline = android.os.SystemClock.uptimeMillis() + timeoutMillis
            do {
                instrumentation.uiAutomation.clearCache()
                val control = device.findObject(By.desc(label))
                if (control != null && matches(control)) return true
                android.os.SystemClock.sleep(16)
            } while (android.os.SystemClock.uptimeMillis() < deadline)
            return false
        }
        fun position(): Long {
            var result = -1L
            instrumentation.runOnMainSync {
                val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<ViewerActivity>().single()
                val model = androidx.lifecycle.ViewModelProvider(activity)[com.mudlej.mjgallery.feature.viewer.ViewerViewModel::class.java]
                result = checkNotNull(model.video).state.value.positionMs
            }
            return result
        }
        fun screenshot(name: String) {
            InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let {
                File(it).mkdirs()
                assertTrue(device.takeScreenshot(File(it, name)))
            }
        }
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE)
        createViewerTestVideo(file)
        val uri = requireNotNull(resolver.insert(MediaStore.Video.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/MJViewerTest/")
            put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis() + 60_000)
            put(MediaStore.Video.Media.DURATION, 12000)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }))
        var brokenUri: android.net.Uri? = null
        try {
            resolver.openOutputStream(uri, "w").use { output -> file.inputStream().use { it.copyTo(requireNotNull(output)) } }
            assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null))
            val broken = requireNotNull(resolver.insert(MediaStore.Video.Media.getContentUri("external_primary"), ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, "unreadable-${System.nanoTime()}.mp4")
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/MJViewerTest/")
                put(MediaStore.Video.Media.DATE_TAKEN, 1)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }))
            brokenUri = broken
            resolver.openOutputStream(broken, "w").use { requireNotNull(it).write(0) }
            assertEquals(1, resolver.update(broken, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null))
            ActivityScenario.launch(MainActivity::class.java).use {
                val tile = device.wait(Until.findObject(By.descContains(name)), 10_000)
                assertNotNull(tile)
                tile!!.click()
                assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5_000))
                assertFalse("Video launch cannot wait behind Preparing", device.hasObject(By.textContains("Preparing")))
                assertTrue("Player admission is independent of poster readiness", hasControl("Play"))
                instrumentation.runOnMainSync {
                    val activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                        .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<ViewerActivity>().single()
                    val model = androidx.lifecycle.ViewModelProvider(activity)[com.mudlej.mjgallery.feature.viewer.ViewerViewModel::class.java]
                    val selected = checkNotNull(model.state.value.request).item
                    val video = checkNotNull(model.video)
                    video.seek(3000)
                    repeat(129) { offset ->
                        val absent = com.mudlej.mjgallery.domain.media.MediaKey.create(selected.key.volumeName,
                            selected.key.kind, Long.MAX_VALUE - offset).getOrNull()!!
                        video.select(selected.copy(key = absent))
                    }
                    video.select(selected)
                    assertEquals("Process-lifetime positions must not be evicted by later visits", 3000L, video.state.value.positionMs)
                    video.seek(0)
                }
                val play = device.wait(Until.findObject(By.desc("Play")), 3_000)
                assertNotNull(play)
                assertTrue("Initial Play must remain a large target", play!!.parent.visibleBounds.width() >=
                    (64 * context.resources.displayMetrics.density).toInt())
                assertTrue("Initial Play belongs in the center",
                    kotlin.math.abs(play.visibleBounds.centerY() - device.displayHeight / 2) < device.displayHeight / 8)
                screenshot("video-controls-initial.png")
                assertTrue("Video opens with its controls visible", hasControl("Close viewer"))
                device.click(device.displayWidth / 2, device.displayHeight / 3)
                assertTrue(device.wait(Until.gone(By.desc("Close viewer")), 3000))
                device.click(device.displayWidth / 2, device.displayHeight / 3)
                assertTrue(hasControl("Close viewer"))
                val initialPlay = device.findObject(By.desc("Play"))
                assertTrue("Revealing chrome before playback keeps Play centered",
                    kotlin.math.abs(initialPlay.visibleBounds.centerY() - device.displayHeight / 2) < device.displayHeight / 8)
                assertFalse(device.hasObject(By.desc("Playback position")))
                initialPlay.click()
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
                        System.out.println("Video state after Pause: ${model.video?.state?.value}")
                    }
                    val xml = java.io.ByteArrayOutputStream()
                    device.dumpWindowHierarchy(xml)
                    System.out.println(xml.toString().replace("><", ">\n<"))
                }
                assertTrue("Paused controls must expose Play", paused)
                val bottomPlay = device.findObject(By.desc("Play")).visibleBounds
                val progress = device.findObject(By.desc("Playback position")).visibleBounds
                assertTrue("Playback buttons sit below the progress bar", bottomPlay.top > progress.bottom)
                assertTrue("No metadata row may separate playback from progress",
                    bottomPlay.centerY() - progress.centerY() <= (56 * context.resources.displayMetrics.density).toInt())
                assertEquals("Mute belongs on the playback row", bottomPlay.centerY(),
                    device.findObject(By.desc("Mute")).visibleBounds.centerY())
                assertEquals("Duration belongs on the progress row", progress.centerY(),
                    device.findObject(By.text("00:12")).visibleBounds.centerY())
                assertTrue("Playback belongs at the bottom", bottomPlay.centerY() > device.displayHeight * 3 / 4)
                assertEquals(bottomPlay.centerY(), device.findObject(By.desc("Back 5 seconds")).visibleBounds.centerY())
                assertEquals(bottomPlay.centerY(), device.findObject(By.desc("Forward 5 seconds")).visibleBounds.centerY())
                assertFalse(device.hasObject(By.desc("Next item")))
                assertFalse(device.hasObject(By.desc("Previous item")))
                device.findObject(By.desc("Back 5 seconds")).click()
                assertEquals(0L, position())
                device.findObject(By.desc("Forward 5 seconds")).click()
                assertEquals("Forward skips exactly five seconds", 5000L, position())
                device.findObject(By.desc("Forward 5 seconds")).click()
                assertEquals(10000L, position())
                device.findObject(By.desc("Back 5 seconds")).click()
                assertEquals("Back skips exactly five seconds", 5000L, position())
                repeat(2) { device.findObject(By.desc("Forward 5 seconds")).click() }
                assertTrue("Forward seek clamps to the end", position() >= 11800)
                val seek = device.findObject(By.desc("Playback position")).visibleBounds
                device.swipe(seek.left + seek.width() / 4, seek.centerY(), seek.centerX(), seek.centerY(), 15)
                assertTrue("Dragging progress seeks while remaining paused", position() in 4500L..7500L)
                assertTrue(hasControl("Play"))
                screenshot("video-controls-portrait.png")
                device.setOrientationLandscape()
                assertTrue(hasControl("Playback position") { it.visibleBounds.width() > device.displayWidth / 2 })
                assertTrue(hasControl("Play") {
                    kotlin.math.abs(it.visibleBounds.centerX() - device.displayWidth / 2) < device.displayWidth / 8 &&
                        it.visibleBounds.centerY() > device.displayHeight * 2 / 3
                })
                screenshot("video-controls-landscape.png")
                instrumentation.runOnMainSync { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ar")) }
                val arabic = context.createConfigurationContext(android.content.res.Configuration(context.resources.configuration).apply {
                    setLocale(java.util.Locale.forLanguageTag("ar"))
                })
                assertTrue(hasControl(arabic.getString(com.mudlej.mjgallery.feature.viewer.R.string.viewer_play)))
                assertTrue(hasControl(arabic.getString(com.mudlej.mjgallery.feature.viewer.R.string.viewer_seek)))
                screenshot("video-controls-arabic.png")
                instrumentation.runOnMainSync { AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("en")) }
                device.setOrientationPortrait()
                assertTrue(hasControl("Play"))
                device.findObject(By.desc("Mute")).click()
                assertTrue(hasControl("Unmute"))
                val endSeek = device.findObject(By.desc("Playback position")).visibleBounds
                device.click(endSeek.right - endSeek.width() / 10, endSeek.centerY())
                device.findObject(By.desc("Play")).click()
                assertTrue(hasControl("Replay", 6000))
                device.findObject(By.desc("Replay")).click()
                assertTrue(hasControl("Pause"))
                val page = if (device.hasObject(By.text("1 of 2"))) "1 of 2" else "2 of 2"
                device.swipe(device.displayWidth / 2, device.displayHeight / 3,
                    device.displayWidth / 2 + device.displayWidth / 10, device.displayHeight / 3, 30)
                assertTrue("An abandoned swipe must keep the video playing", hasControl("Pause"))
                assertTrue(device.hasObject(By.text(page)))
                device.swipe(device.displayWidth / 2, device.displayHeight / 3,
                    device.displayWidth / 2 + device.displayWidth * 35 / 100, device.displayHeight / 3, 80)
                assertTrue("A longer abandoned swipe must resume the video", hasControl("Pause"))
                assertTrue(device.hasObject(By.text(page)))
                val next = device.hasObject(By.text("1 of 2"))
                val startX = device.displayWidth * (if (next) 3 else 1) / 4
                device.swipe(startX, device.displayHeight / 3, device.displayWidth - startX, device.displayHeight / 3, 12)
                val failedVisible = device.wait(Until.hasObject(By.text(context.getString(
                    com.mudlej.mjgallery.feature.viewer.R.string.viewer_load_failed))), 5000)
                if (!failedVisible) screenshot("video-controls-failure.png")
                assertTrue("The unreadable neighboring video must show its recovery UI", failedVisible)
                assertTrue("Even a failed poster must retain independent player recovery", hasControl("Play"))
                device.pressBack()
                assertTrue(device.wait(Until.gone(By.res("media-viewer")), 3_000))
            }
        } finally {
            device.pressBack()
            device.unfreezeRotation()
            instrumentation.runOnMainSync { AppCompatDelegate.setApplicationLocales(originalLocales) }
            brokenUri?.let { resolver.delete(it, null, null) }
            resolver.delete(uri, null, null)
            file.delete()
            Configurator.getInstance().waitForIdleTimeout = idleTimeout
        }
    }
}
