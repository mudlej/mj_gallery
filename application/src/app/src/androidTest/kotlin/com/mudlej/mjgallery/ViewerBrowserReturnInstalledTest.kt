package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import androidx.lifecycle.ViewModelProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.mudlej.mjgallery.feature.viewer.ViewerViewModel
import com.mudlej.mjgallery.integration.ViewerReturnViewModel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import com.mudlej.mjgallery.design.R as DesignR
import com.mudlej.mjgallery.feature.browse.R as BrowseR

@RunWith(AndroidJUnit4::class)
class ViewerBrowserReturnInstalledTest {
    @Test fun timelineReturnsToSettledAndUnchangedKeys() = returnJourney("Timeline")
    @Test fun albumReturnsToSettledAndUnchangedKeys() = returnJourney("Album")
    @Test fun folderReturnsToSettledAndUnchangedKeys() = returnJourney("Folder")

    private fun returnJourney(surface: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val idle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        val token = "Return${System.nanoTime()}"
        val uris = mutableListOf<Uri>()
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        fun clickText(text: String) = checkNotNull(device.wait(Until.findObject(By.text(text)), 10_000)).click()
        fun openFolder(name: String) = checkNotNull(device.wait(Until.findObject(By.descStartsWith("Folder $name,")), 10_000)).click()
        try {
            repeat(32) { index ->
                val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "$token-$index.png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$token/")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis() + (32 - index) * 60_000)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
                uris += uri
                val bitmap = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(0xff2979cc.toInt())
                try { resolver.openOutputStream(uri, "w").use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, checkNotNull(it))) } }
                finally { bitmap.recycle() }
                assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
            }
            val order = uris.mapIndexed { index, uri ->
                checkNotNull(resolver.query(uri, arrayOf(MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED),
                    null, null, null)).use { cursor ->
                    check(cursor.moveToFirst())
                    Triple(index, cursor.getLong(0).takeIf { it > 0 } ?: cursor.getLong(1) * 1000, cursor.getLong(1))
                }
            }.sortedWith(compareByDescending<Triple<Int, Long, Long>> { it.second }.thenByDescending { it.third }
                .thenByDescending { android.content.ContentUris.parseId(uris[it.first]) }).map { it.first }
            val exitedName = "$token-${order[16]}.png"
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                try {
                    System.out.println("Viewer return journey: $surface start")
                    when (surface) {
                        "Timeline" -> {
                            repeat(3) {
                                if (!device.hasObject(By.text(context.getString(DesignR.string.design_nav_timeline)))) device.pressBack()
                            }
                            clickText(context.getString(DesignR.string.design_nav_timeline))
                        }
                        "Album" -> {
                            clickText(context.getString(DesignR.string.design_nav_albums))
                            clickText(token)
                        }
                        "Folder" -> {
                            clickText(context.getString(DesignR.string.design_nav_folders))
                            openFolder("Pictures")
                            openFolder(token)
                        }
                    }
                    checkNotNull(device.wait(Until.findObject(By.descContains("$token-${order.first()}.png")), 10_000)) {
                        device.dumpWindowHierarchy(System.out)
                        "$surface must show its first media item"
                    }.click()
                    assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                    lateinit var viewer: ViewerViewModel
                    instrumentation.runOnMainSync {
                        val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                            .filterIsInstance<ViewerActivity>().single()
                        viewer = ViewModelProvider(activity)[ViewerViewModel::class.java]
                    }
                    repeat(16) { index ->
                        device.swipe(device.displayWidth * 3 / 4, device.displayHeight / 2,
                            device.displayWidth / 4, device.displayHeight / 2, 12)
                        assertTrue(device.wait(Until.gone(By.text("$token-${order[index]}.png")), 3000))
                        runBlocking { withTimeout(5000) {
                            viewer.state.first { it.request?.item?.displayName == "$token-${order[index + 1]}.png" }
                        } }
                        device.click(device.displayWidth / 2, device.displayHeight / 2)
                        assertTrue("$surface page ${index + 1} must expose settled identity",
                            device.wait(Until.hasObject(By.text("$token-${order[index + 1]}.png")), 3000))
                    }
                    System.out.println("Viewer return journey: $surface exited $exitedName")
                    device.pressBack()
                    assertTrue("$surface must reveal browser after placement", device.wait(Until.gone(By.res("media-viewer")), 5000))
                    val glowPrefix = context.getString(BrowseR.string.browse_returned_item_description, "X").substringBefore("X")
                    val glowing = device.wait(Until.findObject(By.descStartsWith(glowPrefix)), 1000)
                    assertTrue("$surface should briefly mark the exact returned image",
                        glowing?.contentDescription?.contains(exitedName) == true)
                    val exit = checkNotNull(device.wait(Until.findObject(By.descContains(exitedName)), 5000)) {
                        device.dumpWindowHierarchy(System.out)
                        var outcome = "unknown"
                        instrumentation.runOnMainSync {
                            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                                .filterIsInstance<MainActivity>().forEach {
                                    outcome = ViewModelProvider(it)[ViewerReturnViewModel::class.java].state.value.toString()
                                }
                        }
                        "$surface did not place $exitedName; outcome=$outcome"
                    }
                    val bounds = exit.visibleBounds
                    assertTrue("$surface must physically place exited item", bounds.width() > 0 && bounds.height() > 0)
                    assertTrue("$surface should show the offscreen returned row near the middle, bounds=$bounds",
                        kotlin.math.abs(bounds.centerY() - device.displayHeight / 2) < device.displayHeight / 4)
                    exit.click()
                    assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                    device.pressBack()
                    assertTrue("$surface unchanged-key return must terminate", device.wait(Until.gone(By.res("media-viewer")), 5000))
                    val unchanged = checkNotNull(device.wait(Until.findObject(By.descContains(exitedName)), 5000))
                    assertEquals("$surface already-visible return must not shift the viewport", bounds.top,
                        unchanged.visibleBounds.top)
                    System.out.println("Viewer return journey: $surface unchanged-key placed")
                    scenario.recreate()
                    assertNotNull("$surface confirmed anchor survives recreation", device.wait(Until.findObject(By.descContains(exitedName)), 5000))
                    when (surface) {
                        "Album" -> checkNotNull(device.wait(Until.findObject(By.desc(context.getString(BrowseR.string.browse_back_to_albums))), 3000)).click()
                        "Folder" -> repeat(2) {
                            for (attempt in 0..2) {
                                try {
                                    checkNotNull(device.wait(Until.findObject(By.desc(context.getString(BrowseR.string.browse_folder_back))), 3000)).click()
                                    break
                                } catch (stale: androidx.test.uiautomator.StaleObjectException) {
                                    if (attempt == 2) throw stale
                                }
                            }
                        }
                    }
                    System.out.println("Viewer return journey: $surface complete")
                } finally {
                    instrumentation.runOnMainSync {
                        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                            .filterIsInstance<MainActivity>().forEach {
                                ViewModelProvider(it)[ViewerReturnViewModel::class.java].cancel()
                            }
                    }
                }
            }
        } finally {
            device.pressBack()
            uris.forEach { resolver.delete(it, null, null) }
            Configurator.getInstance().waitForIdleTimeout = idle
        }
    }
}
