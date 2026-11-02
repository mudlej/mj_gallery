package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.feature.viewer.ViewerViewModel
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerVideoContinuityTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun swipingBetweenVideosKeepsBackgroundAndMediaContinuous() = exercise(capturePlay = false)

    @Test fun startingPlaybackAfterPagingKeepsBackgroundAndMediaContinuous() = exercise(capturePlay = true)

    private fun exercise(capturePlay: Boolean) = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val resolver = context.contentResolver
        val idleTimeout = Configurator.getInstance().waitForIdleTimeout
        val prefix = "continuity-${System.nanoTime()}"
        val albumName = "MJVideoContinuity${System.nanoTime()}"
        val playLabel = context.getString(com.mudlej.mjgallery.feature.viewer.R.string.viewer_play)
        val output = File(InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")
            ?: File(context.cacheDir, "video-continuity").path)
        check(output.mkdirs() || output.isDirectory) { "Cannot create capture directory: $output" }
        val uris = mutableListOf<Uri>()
        val failures = mutableListOf<String>()
        val samples = StringBuilder("phase,elapsedMs,backgroundMax,validMediaSamples\n")
        var captured = 0
        var primaryFailure: Throwable? = null
        lateinit var model: ViewerViewModel

        fun pixels(bitmap: Bitmap): Pair<Int, Int> {
            var background = 0
            for (x in listOf(0.1f, 0.3f, 0.5f, 0.7f, 0.9f)) {
                for (y in listOf(0.20f, 0.25f)) {
                    val pixel = bitmap.getPixel((bitmap.width * x).toInt(), (bitmap.height * y).toInt())
                    background = maxOf(background, Color.red(pixel), Color.green(pixel), Color.blue(pixel))
                }
            }
            val media = listOf(0.2f, 0.35f, 0.65f, 0.8f).count { x ->
                val pixel = bitmap.getPixel((bitmap.width * x).toInt(), bitmap.height / 2)
                Color.red(pixel) in 32..232 && Color.green(pixel) in 32..232 && Color.blue(pixel) in 32..232
            }
            return background to media
        }

        fun await(description: String, condition: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + 5000
            while (SystemClock.uptimeMillis() < deadline) {
                instrumentation.uiAutomation.clearCache()
                if (condition()) return
                SystemClock.sleep(16)
            }
            fail(description)
        }

        suspend fun capture(phase: String, action: () -> Unit) = coroutineScope {
            val first = CompletableDeferred<Unit>()
            val started = SystemClock.elapsedRealtime()
            var savedFailure = false
            val observer = launch(Dispatchers.Default) {
                while (isActive) {
                    val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try {
                        val (background, media) = pixels(bitmap)
                        captured++
                        samples.append("$phase,${SystemClock.elapsedRealtime() - started},$background,$media\n")
                        if (background > 12 || media < 3) {
                            failures += "$phase: background=$background, media=$media/4"
                            if (!savedFailure) {
                                File(output, "$phase-first-flash.png").outputStream().use {
                                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
                                }
                                savedFailure = true
                            }
                        }
                        first.complete(Unit)
                    } finally {
                        bitmap.recycle()
                    }
                }
            }
            try {
                first.await()
                withContext(Dispatchers.Default) { action() }
                delay(400)
            } finally {
                observer.cancelAndJoin()
            }
        }

        try {
            Configurator.getInstance().waitForIdleTimeout = 0
            device.setOrientationPortrait()
            await("Capture requires portrait orientation") { device.displayHeight > device.displayWidth }
            check(device.displayWidth * 3 < device.displayHeight * 2) {
                "Fixed letterbox probes require a portrait viewport narrower than 2:3"
            }
            val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE
            if (InstrumentationRegistry.getArguments().getString("requireExistingMediaAccess") == "true") {
                check(context.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    "Owner-preview capture requires existing video access"
                }
            } else instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
            repeat(2) { index ->
                val file = File(context.cacheDir, "$prefix-$index.mp4")
                try {
                    createViewerTestVideo(file, width = if (index == 0) 192 else 128, height = if (index == 0) 112 else 96,
                        luma = if (index == 0) 96 else 176)
                    val uri = checkNotNull(resolver.insert(MediaStore.Video.Media.getContentUri("external_primary"), ContentValues().apply {
                        put(MediaStore.Video.Media.DISPLAY_NAME, file.name)
                        put(MediaStore.Video.Media.RELATIVE_PATH, "Movies/$albumName/")
                        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                        put(MediaStore.Video.Media.IS_PENDING, 1)
                    }))
                    uris += uri
                    resolver.openOutputStream(uri, "w").use { destination -> file.inputStream().use { it.copyTo(checkNotNull(destination)) } }
                    assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null))
                } finally {
                    file.delete()
                }
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                val albumsLabel = context.getString(com.mudlej.mjgallery.design.R.string.design_nav_albums)
                var albums = device.wait(Until.findObject(By.text(albumsLabel)), 1000)
                repeat(4) {
                    if (albums == null) {
                        device.pressBack()
                        albums = device.wait(Until.findObject(By.text(albumsLabel)), 1000)
                    }
                }
                assertNotNull("Albums navigation must be available", albums)
                albums!!.click()
                val album = device.wait(Until.findObject(By.text(albumName)), 10000)
                assertNotNull("Temporary test album must be visible", album)
                album!!.click()
                val tile = device.wait(Until.findObject(By.descContains(prefix)), 10000)
                assertNotNull(tile)
                tile!!.click()
                await("Video must open with its Play target") { device.hasObject(By.desc(playLabel)) }
                instrumentation.runOnMainSync {
                    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ViewerActivity>().single()
                    model = ViewModelProvider(activity)[ViewerViewModel::class.java]
                }
                await("Both fixture videos must be in the viewer") { model.state.value.pages.size == 2 }
                await("Prepared poster must be visible before capture") {
                    val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try { pixels(bitmap).let { (background, media) -> background <= 12 && media == 4 } }
                    finally { bitmap.recycle() }
                }
                repeat(8) { iteration ->
                    val play = {
                        await("Selected video must offer Play") { device.hasObject(By.desc(playLabel)) }
                        device.findObject(By.desc(playLabel)).click()
                        await("Selected video must start playback") { model.video?.state?.value?.playing == true }
                    }
                    if (capturePlay) capture("play-$iteration", play) else play()
                    val state = model.state.value
                    val current = checkNotNull(state.request).item.key
                    val target = state.pages.single { it.media.key != current }.media.key
                    val forward = state.pages.indexOfFirst { it.media.key == target } > state.pages.indexOfFirst { it.media.key == current }
                    val swipe = {
                        val start = device.displayWidth * (if (forward) 9 else 1) / 10
                        device.swipe(start, device.displayHeight / 3, device.displayWidth - start, device.displayHeight / 3, 24)
                        await("Swipe must select the other video") { model.state.value.request?.item?.key == target }
                        await("New video must show its initial Play target") { device.hasObject(By.desc(playLabel)) }
                    }
                    if (capturePlay) swipe() else capture("swipe-$iteration", swipe)
                }
                device.pressBack()
                device.pressBack()
            }
            assertTrue("Must capture actual transition frames", captured >= 32)
            assertTrue("Visible video flash in ${failures.size}/$captured samples: ${failures.take(12)}", failures.isEmpty())
        } catch (failure: Throwable) {
            primaryFailure = failure
            throw failure
        } finally {
            val cleanupFailures = mutableListOf<Throwable>()
            fun clean(action: () -> Unit) {
                try { action() } catch (failure: Throwable) { cleanupFailures += failure }
            }
            clean { device.pressBack() }
            uris.forEach { uri ->
                clean { resolver.delete(uri, null, null) }
                clean {
                    resolver.query(MediaStore.Video.Media.getContentUri("external_primary"),
                        arrayOf(MediaStore.Video.Media._ID), "_id = ?",
                        arrayOf(android.content.ContentUris.parseId(uri).toString()), null).use { cursor ->
                        check(cursor != null && !cursor.moveToFirst()) { "Test video was not removed: $uri" }
                    }
                }
            }
            clean { device.unfreezeRotation() }
            clean { Configurator.getInstance().waitForIdleTimeout = idleTimeout }
            clean { File(output, if (capturePlay) "play-frames.csv" else "swipe-frames.csv").writeText(samples.toString()) }
            if (cleanupFailures.isNotEmpty()) {
                val failure = primaryFailure ?: AssertionError("Video capture cleanup failed")
                cleanupFailures.forEach(failure::addSuppressed)
                if (primaryFailure == null) throw failure
            }
        }
    }
}
