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
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun timelineReturnsToSettledAndUnchangedKeys() = returnJourney("Timeline")
    @Test fun albumReturnsToSettledAndUnchangedKeys() = returnJourney("Album")
    @Test fun folderReturnsToSettledAndUnchangedKeys() = returnJourney("Folder")

    @Test fun scrolledTimelineReturnsToTheSameViewport() = returnJourney("Timeline", scrollFirst = true)

    @Test fun scrolledAlbumReturnsToTheSameViewport() = returnJourney("Album", scrollFirst = true)

    private fun returnJourney(surface: String, scrollFirst: Boolean = false) {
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
        fun clickRoot(text: String) {
            repeat(3) { if (!device.wait(Until.hasObject(By.text(text)), if (it == 0) 10_000 else 3_000)) device.pressBack() }
            clickText(text)
        }
        try {
            val count = if (scrollFirst) 240 else 32
            repeat(count) { index ->
                val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "$token-$index.jpg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$token/")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.DATE_TAKEN, if (scrollFirst)
                        System.currentTimeMillis() - (index / 6) * 86_400_000L - index * 1000L
                        else System.currentTimeMillis() + (count - index) * 60_000)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
                uris += uri
                val bitmap = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(0xff2979cc.toInt())
                try { resolver.openOutputStream(uri, "w").use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, checkNotNull(it))) } }
                finally { bitmap.recycle() }
                if (scrollFirst) resolver.openFileDescriptor(uri, "rw")!!.use { descriptor ->
                    android.media.ExifInterface(descriptor.fileDescriptor).apply {
                        setAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL,
                            java.text.SimpleDateFormat("yyyy:MM:dd HH:mm:ss", java.util.Locale.US).format(
                                java.util.Date(System.currentTimeMillis() - (index / 6) * 86_400_000L - index * 1000L)))
                        saveAttributes()
                    }
                }
                assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))

            }
            val order = uris.mapIndexed { index, uri ->
                checkNotNull(resolver.query(uri, arrayOf(MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED),
                    null, null, null)).use { cursor ->
                    check(cursor.moveToFirst())
                    Triple(index, resolver.productTimelineInstant(uri), cursor.getLong(1))
                }
            }.sortedWith(compareByDescending<Triple<Int, Long, Long>> { it.second }.thenByDescending { it.third }
                .thenByDescending { android.content.ContentUris.parseId(uris[it.first]) }).map { it.first }
            val exitedName = "$token-${order[16]}.jpg"
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                try {
                    System.out.println("Viewer return journey: $surface start")
                    when (surface) {
                        "Timeline" -> clickRoot(context.getString(DesignR.string.design_nav_timeline))
                        "Album" -> {
                            clickRoot(context.getString(DesignR.string.design_nav_albums))
                            clickText(token)
                        }
                        "Folder" -> {
                            clickRoot(context.getString(DesignR.string.design_nav_folders))
                            openFolder("Pictures")
                            openFolder(token)
                        }
                    }
                    if (scrollFirst) {
                        assertTrue(device.wait(Until.hasObject(By.descContains("$token-")), 10_000))
                        assertTrue("$surface grid must finish loading before it is scrolled", awaitResumedComposeSettled())
                        repeat(10) {
                            device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4,
                                device.displayWidth / 2, device.displayHeight / 4, 120)
                        }
                        repeat(2) {
                            device.swipe(device.displayWidth / 2, device.displayHeight / 4,
                                device.displayWidth / 2, device.displayHeight * 3 / 4, 120)
                        }
                        repeat(6) { attempt ->
                            device.swipe(device.displayWidth / 2, device.displayHeight / 3,
                                device.displayWidth / 2, device.displayHeight * 2 / 3, 120)
                            assertTrue("Scrolled $surface grid must come to rest before attempt $attempt",
                                awaitResumedComposeSettled())
                            var selected: Pair<String, android.graphics.Rect>? = null
                            val deadline = android.os.SystemClock.uptimeMillis() + 5000
                            while (selected == null && android.os.SystemClock.uptimeMillis() < deadline) {
                                try {
                                    instrumentation.uiAutomation.dropCachedTree()
                                    selected = device.findObjects(By.descContains("$token-")).map {
                                        it.contentDescription to it.visibleBounds
                                    }.firstOrNull { (_, bounds) ->
                                        bounds.centerY() in device.displayHeight / 3..device.displayHeight * 2 / 3
                                    }
                                } catch (_: androidx.test.uiautomator.StaleObjectException) { }
                                if (selected == null) android.os.SystemClock.sleep(16)
                            }
                            val (description, bounds) = checkNotNull(selected)
                            val name = Regex("${token}-[0-9]+\\.jpg").find(description)!!.value
                            System.out.println("Scrolled return $attempt opening $name at $bounds, ordinal=${order.indexOf(name.removePrefix("$token-").removeSuffix(".jpg").toInt())}")
                            device.click(bounds.centerX(), bounds.centerY())
                            assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                            assertEquals(1, resolver.update(uris.last(), ContentValues().apply {
                                put(MediaStore.Images.Media.IS_FAVORITE, (attempt + 1) % 2)
                            }, null, null))
                            device.pressBack()
                            assertTrue(device.wait(Until.gone(By.res("media-viewer")), 5000))
                            val returned = device.wait(Until.findObject(By.descContains(name)), 5000)
                            assertNotNull("Scrolled $surface return $attempt lost $name at $bounds", returned)
                            assertEquals("Scrolled $surface return $attempt moved $name", bounds.top,
                                returned!!.visibleBounds.top)
                            device.waitForIdle(1000)
                            assertEquals("Scrolled $surface return $attempt jumped after reveal", bounds.top,
                                device.findObject(By.descContains(name))?.visibleBounds?.top)
                        }
                        return@use
                    }
                    checkNotNull(device.wait(Until.findObject(By.descContains("$token-${order.first()}.jpg")), 10_000)) {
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
                    fun viewerSettledOn(name: String): Boolean {
                        val deadline = android.os.SystemClock.uptimeMillis() + 10_000
                        while (android.os.SystemClock.uptimeMillis() < deadline) {
                            val state = viewer.state.value
                            if (state.request?.item?.displayName == name && state.confirmed && viewer.canExpose()) {
                                return awaitResumedComposeSettled()
                            }
                            android.os.SystemClock.sleep(16)
                        }
                        return false
                    }
                    assertTrue("$surface viewer must settle on its first page", viewerSettledOn("$token-${order.first()}.jpg"))
                    repeat(16) { index ->
                        device.swipe(device.displayWidth * 17 / 20, device.displayHeight / 2,
                            device.displayWidth * 3 / 20, device.displayHeight / 2, 12)
                        assertTrue(device.wait(Until.gone(By.text("$token-${order[index]}.jpg")), 3000))
                        runBlocking { withTimeout(5000) {
                            viewer.state.first { it.request?.item?.displayName == "$token-${order[index + 1]}.jpg" }
                        } }
                        assertTrue("$surface viewer must settle on page ${index + 1}",
                            viewerSettledOn("$token-${order[index + 1]}.jpg"))
                        device.click(device.displayWidth / 2, device.displayHeight / 2)
                        assertTrue("$surface page ${index + 1} must expose settled identity",
                            device.wait(Until.hasObject(By.text("$token-${order[index + 1]}.jpg")), 3000))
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
                    assertTrue("$surface must settle after recreation", awaitResumedComposeSettled())
                    when (surface) {
                        "Album" -> {
                            checkNotNull(device.wait(Until.findObject(By.desc(context.getString(BrowseR.string.browse_back_to_albums))), 3000)).click()
                            assertTrue("Album must return to Albums", device.wait(
                                Until.hasObject(By.text(context.getString(DesignR.string.design_nav_albums))), 5000))
                        }
                        "Folder" -> listOf(Until.gone(By.descContains("$token-")),
                            Until.hasObject(By.text(context.getString(DesignR.string.design_nav_folders)))).forEach { left ->
                            for (attempt in 0..2) {
                                try {
                                    checkNotNull(device.wait(Until.findObject(By.desc(context.getString(BrowseR.string.browse_folder_back))), 3000)).click()
                                    break
                                } catch (stale: androidx.test.uiautomator.StaleObjectException) {
                                    if (attempt == 2) throw stale
                                }
                            }
                            assertTrue("Folder must return to its parent", device.wait(left, 5000))
                            assertTrue("Folder parent must settle", awaitResumedComposeSettled())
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
