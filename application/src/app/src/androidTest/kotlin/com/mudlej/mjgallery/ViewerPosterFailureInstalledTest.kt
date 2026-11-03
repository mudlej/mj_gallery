package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.os.Build
import android.provider.MediaStore
import android.os.SystemClock
import android.graphics.Color
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import arrow.core.left
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.feature.viewer.ViewerScreen
import com.mudlej.mjgallery.feature.viewer.ViewerViewModel
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerMediaFailure
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerPosterFailureInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun validVideoPlaysWithFailedPosterAndNoHandoffToken() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val posterFailures = AtomicInteger()
        lateinit var model: ViewerViewModel
        fun await(description: String, condition: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 5000
            while (SystemClock.uptimeMillis() < deadline) {
                if (condition()) return
                SystemClock.sleep(16)
            }
            fail(description)
        }
        fun screenshot(name: String) {
            val directory = File(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
                ?: File(context.cacheDir, "viewer-poster-proof").path)
            check(directory.mkdirs() || directory.isDirectory)
            assertTrue(device.takeScreenshot(File(directory, name)))
        }
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE)
        val file = File(context.cacheDir, "poster-failure-${System.nanoTime()}.mp4")
        createViewerTestVideo(file)
        val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/MJViewerTest/")
            put(MediaStore.Video.Media.DATE_TAKEN, System.currentTimeMillis() + 60_000)
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }))
        try {
            resolver.openOutputStream(uri, "w").use { output -> file.inputStream().use { it.copyTo(checkNotNull(output)) } }
            assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null))
            ActivityScenario.launch(MainActivity::class.java).use {
                val tile = device.wait(Until.findObject(By.descContains(file.name)), 10_000)
                assertNotNull(tile)
                tile!!.click()
                assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5_000))
                instrumentation.runOnMainSync {
                    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ViewerActivity>().single()
                    model = ViewModelProvider(activity)[ViewerViewModel::class.java]
                    val failing = object : PreviewLoader by activity.images {
                        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
                        override suspend fun prepare(source: MediaTile, width: Int, height: Int) =
                            ViewerMediaFailure.UNAVAILABLE.left().also { posterFailures.incrementAndGet() }
                    }
                    activity.setContent {
                        MaterialTheme(colorScheme = darkColorScheme()) {
                            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
                                ViewerScreen(model, failing, activity.stills, {}, { activity.finish() })
                            }
                        }
                    }
                }
                await("The poster boundary must actually fail") { posterFailures.get() > 0 }
                val message = device.wait(Until.findObject(By.res("viewer-poster-failure")), 3000)
                if (message == null) { screenshot("poster-failure-missing.png"); device.dumpWindowHierarchy(System.out) }
                assertNotNull("Poster failure must remain accessible above the tap layer", message)
                assertEquals(context.getString(com.mudlej.mjgallery.feature.viewer.R.string.viewer_poster_unavailable), message!!.text)
                assertTrue("Poster error must be outside the top chrome", message.visibleBounds.top > device.displayHeight / 2)
                screenshot("poster-failure-visible.png")
                assertFalse(device.hasObject(By.textContains("Preparing")))
                assertFalse(device.hasObject(By.text(context.getString(com.mudlej.mjgallery.feature.viewer.R.string.viewer_load_failed))))
                val play = device.wait(Until.findObject(By.desc(context.getString(
                    com.mudlej.mjgallery.feature.viewer.R.string.viewer_play))), 3_000)
                assertNotNull("Poster failure cannot disable Play", play)
                play!!.click()
                assertTrue("The valid source must actually play through Media3", device.wait(Until.hasObject(By.desc(context.getString(
                    com.mudlej.mjgallery.feature.viewer.R.string.viewer_pause))), 5_000))
                await("Media3 must render actual video, not merely offer Play") {
                    model.video?.state?.value?.let { it.playing && it.firstFrame && !it.failed } == true
                }
                fun mediaPixel(): Int {
                    val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                    return try { bitmap.getPixel(bitmap.width / 3, bitmap.height / 2) } finally { bitmap.recycle() }
                }
                val first = mediaPixel()
                await("Decoded fixture pixels must change while the poster remains unavailable") {
                    val pixel = mediaPixel()
                    Color.red(pixel) in 20..235 && kotlin.math.abs(Color.red(pixel) - Color.green(pixel)) < 12 &&
                        kotlin.math.abs(Color.red(pixel) - Color.red(first)) >= 16
                }
                screenshot("poster-failure-video-frame.png")
                device.pressBack()
                assertTrue(device.wait(Until.gone(By.res("media-viewer")), 3_000))
            }
        } finally {
            device.pressBack()
            resolver.delete(uri, null, null)
            file.delete()
        }
    }
}
