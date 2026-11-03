package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import java.io.File
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.Stage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun opensFitImagesPagesAcrossWindowsAndReturnsToExitedItem() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val timeout = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        val uris = mutableListOf<Uri>()
        val prefix = "mj-viewer-${System.nanoTime()}"
        var previewCounters: com.mudlej.mjgallery.media.PreviewPerformanceCounters? = null
        fun memoryReceipt(phase: String) {
            val memory = android.os.Debug.MemoryInfo().also(android.os.Debug::getMemoryInfo)
            instrumentation.sendStatus(0, android.os.Bundle().apply {
                putString("viewer_memory", "phase=$phase sampledPssKb=${memory.totalPss} previews=${previewCounters?.snapshot()}")
            })
        }
        var originalLocales = LocaleListCompat.getEmptyLocaleList()
        instrumentation.runOnMainSync { originalLocales = AppCompatDelegate.getApplicationLocales() }
        fun assertBars(statusVisible: Boolean) {
            val deadline = SystemClock.uptimeMillis() + 3000
            var status: Boolean? = null
            var navigation: Boolean? = null
            do {
                instrumentation.runOnMainSync {
                    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ViewerActivity>().singleOrNull()
                    val insets = activity?.window?.decorView?.let(ViewCompat::getRootWindowInsets)
                    status = insets?.isVisible(WindowInsetsCompat.Type.statusBars())
                    navigation = insets?.isVisible(WindowInsetsCompat.Type.navigationBars())
                }
                if (status == statusVisible && navigation == true) return
                SystemClock.sleep(16)
            } while (SystemClock.uptimeMillis() < deadline)
            assertEquals("Android navigation must remain visible", true, navigation)
            assertEquals("Status bar follows viewer controls", statusVisible, status)
        }
        fun screenshot(name: String) {
            InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let {
                File(it).mkdirs()
                assertTrue(device.takeScreenshot(File(it, name)))
            }
        }
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        try {
            repeat(36) { index ->
                val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "$prefix-$index.png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJViewerTest/")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis() + (36 - index) * 1000)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
                uris += uri
                val bitmap = Bitmap.createBitmap(1440, if (index % 2 == 0) 2160 else 810, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(if (index % 2 == 0) 0xff2979cc.toInt() else 0xffcf6535.toInt())
                resolver.openOutputStream(uri, "w").use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(it))) }
                bitmap.recycle()
                assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity {
                    previewCounters = it.previewPerformanceCounters.also { counters -> counters.setEnabled(true); counters.reset() }
                }
                val first = device.wait(Until.findObject(By.descContains(prefix)), 10_000)
                if (first == null) device.dumpWindowHierarchy(System.out)
                assertNotNull("Seed image must reach the real browser", first)
                val entry = Regex("${Regex.escape(prefix)}-(\\d+)[.]png").find(first!!.contentDescription)?.groupValues?.get(1)?.toInt() ?: error("Missing item identity")
                val order = uris.mapIndexed { index, uri ->
                    resolver.query(uri, arrayOf(MediaStore.Images.Media.DATE_TAKEN, MediaStore.Images.Media.DATE_ADDED),
                        null, null, null)!!.use { cursor ->
                        check(cursor.moveToFirst())
                        Triple(index, cursor.getLong(0).takeIf { it > 0 } ?: cursor.getLong(1) * 1000, cursor.getLong(1))
                    }
                }.sortedWith(compareByDescending<Triple<Int, Long, Long>> { it.second }.thenByDescending { it.third }
                    .thenByDescending { android.content.ContentUris.parseId(uris[it.first]) }).map { it.first }
                val entryOrdinal = order.indexOf(entry)
                val delta = if (entryOrdinal < 18) 1 else -1
                val exit = order[entryOrdinal + delta * 18]
                memoryReceipt("before-viewer")
                val started = SystemClock.elapsedRealtime()
                first.click()
                assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5_000))
                assertFalse("Opening must never offer a blocking Preparing dialog", device.hasObject(By.textContains("Preparing")))
                assertFalse("An ordinary still opening must arrive with its full fit, not an inline loading state",
                    device.hasObject(By.text(context.getString(com.mudlej.mjgallery.feature.viewer.R.string.viewer_loading))))
                val openMs = SystemClock.elapsedRealtime() - started
                assertBars(statusVisible = true)
                assertTrue("Controls must be visible without an initial tap",
                    device.wait(Until.hasObject(By.text("$prefix-$entry.png")), 3_000))
                screenshot("viewer-bars-visible.png")
                device.click(device.displayWidth / 2, device.displayHeight / 2)
                assertTrue(device.wait(Until.gone(By.text("$prefix-$entry.png")), 3_000))
                assertBars(statusVisible = false)
                screenshot("viewer-bars-hidden.png")
                device.click(device.displayWidth / 2, device.displayHeight / 2)
                assertTrue(device.wait(Until.hasObject(By.text("$prefix-$entry.png")), 3_000))
                assertBars(statusVisible = true)
                assertFalse(device.hasObject(By.desc("Next item")))
                assertFalse(device.hasObject(By.desc("Previous item")))
                repeat(18) { index ->
                    val target = order[entryOrdinal + delta * (index + 1)]
                    val previous = order[entryOrdinal + delta * index]
                    val startX = device.displayWidth * (if (delta > 0) 3 else 1) / 4
                    val endX = device.displayWidth - startX
                    device.swipe(startX, device.displayHeight / 2, endX, device.displayHeight / 2, 12)
                    val changed = device.wait(Until.gone(By.text("$prefix-$previous.png")), 3_000)
                    if (!changed) {
                        val xml = java.io.ByteArrayOutputStream()
                        device.dumpWindowHierarchy(xml)
                        System.out.println(xml.toString().replace("><", ">\n<"))
                    }
                    assertTrue("Paging must hide the previous item's chrome", changed)
                    assertBars(statusVisible = false)
                    device.click(device.displayWidth / 2, device.displayHeight / 2)
                    assertTrue("Must commit page $target", device.wait(Until.hasObject(By.text("$prefix-$target.png")), 3_000))
                }
                memoryReceipt("after-18-pages")
                val shot = instrumentation.uiAutomation.takeScreenshot()
                assertNotNull(shot)
                val center = shot!!.getPixel(shot.width / 2, shot.height / 2)
                assertEquals("Actual decoded pixels, not only a semantics placeholder",
                    if (exit % 2 == 0) 0xff2979cc.toInt() else 0xffcf6535.toInt(), center)
                shot.recycle()
                fun zoomDescription(): String? {
                    instrumentation.uiAutomation.clearCache()
                    fun find(node: android.view.accessibility.AccessibilityNodeInfo?): String? {
                        if (node == null) return null
                        if (node.contentDescription?.contains("$prefix-$exit.png") == true && node.stateDescription != null) return node.stateDescription.toString()
                        return (0 until node.childCount).firstNotNullOfOrNull { find(node.getChild(it)) }
                    }
                    return instrumentation.uiAutomation.windows.firstNotNullOfOrNull { find(it.root) }
                        ?: find(instrumentation.uiAutomation.rootInActiveWindow)
                }
                val readyDeadline = SystemClock.uptimeMillis() + 2000
                var fitDescription = zoomDescription()
                while (fitDescription == null && SystemClock.uptimeMillis() < readyDeadline) {
                    SystemClock.sleep(16)
                    fitDescription = zoomDescription()
                }
                if (fitDescription == null) {
                    val xml = java.io.ByteArrayOutputStream()
                    device.dumpWindowHierarchy(xml)
                    System.out.println(xml.toString().replace("><", ">\n<"))
                }
                assertNotNull("Image exposes its zoom state", fitDescription)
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
                val zoomDeadline = SystemClock.uptimeMillis() + 3000
                while (zoomDescription() == fitDescription && SystemClock.uptimeMillis() < zoomDeadline) SystemClock.sleep(16)
                instrumentation.uiAutomation.waitForIdle(100, 3000)
                val doubleTapDescription = zoomDescription()
                assertNotEquals("Real double-tap must zoom the image", fitDescription, doubleTapDescription)
                val numbers = java.text.NumberFormat.getNumberInstance(java.util.Locale.ENGLISH)
                val doubleTapZoom = numbers.parse(doubleTapDescription!!.substringAfter("Zoom "))!!.toFloat()
                device.findObject(By.descContains("$prefix-$exit.png")).pinchOpen(0.5f)
                instrumentation.uiAutomation.waitForIdle(100, 3000)
                val pinchDeadline = SystemClock.uptimeMillis() + 3000
                var zoomedDescription = zoomDescription()
                while (numbers.parse(zoomedDescription!!.substringAfter("Zoom "))!!.toFloat() < doubleTapZoom * 1.9f &&
                    SystemClock.uptimeMillis() < pinchDeadline) {
                    SystemClock.sleep(16)
                    zoomedDescription = zoomDescription()
                }
                val pinchedZoom = numbers.parse(zoomedDescription!!.substringAfter("Zoom "))!!.toFloat()
                assertTrue("Pinching can zoom further than double-tap", pinchedZoom > doubleTapZoom)
                assertEquals("Double-tap uses half the available maximum", doubleTapZoom * 2f, pinchedZoom, 0.25f)
                device.click(device.displayWidth / 2, device.displayHeight / 2)
                assertTrue(device.wait(Until.gone(By.text("$prefix-$exit.png")), 3_000))
                assertBars(statusVisible = false)
                val recreated = CountDownLatch(1)
                val listener = ActivityLifecycleCallback { activity, stage ->
                    if (activity is ViewerActivity && stage == Stage.RESUMED &&
                        activity.resources.configuration.locales[0].language == "ar") recreated.countDown()
                }
                instrumentation.runOnMainSync {
                    ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(listener)
                    AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ar"))
                }
                try {
                    assertTrue("Viewer must recreate in Arabic", recreated.await(5, TimeUnit.SECONDS))
                    instrumentation.uiAutomation.clearCache()
                    assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 3000))
                    assertBars(statusVisible = false)
                    assertFalse("Hidden controls survive locale recreation", device.hasObject(By.textContains("$prefix-$exit.png")))
                    if (!device.hasObject(By.textContains("$prefix-$exit.png"))) {
                        device.click(device.displayWidth / 2, device.displayHeight / 2)
                    }
                    assertTrue("Selected image must survive locale recreation",
                        device.wait(Until.hasObject(By.textContains("$prefix-$exit.png")), 3000))
                    val restoredZoom = zoomDescription()
                    assertNotNull(restoredZoom)
                    val beforeZoom = java.text.NumberFormat.getNumberInstance(java.util.Locale.ENGLISH)
                        .parse(zoomedDescription!!.substringAfter("Zoom "))!!.toFloat()
                    val afterZoom = java.text.NumberFormat.getNumberInstance(java.util.Locale.forLanguageTag("ar"))
                        .parse(restoredZoom!!.substringAfter("التكبير "))!!.toFloat()
                    assertEquals("Zoom survives locale recreation", beforeZoom, afterZoom, 0.1f)
                    assertFalse(device.hasObject(By.desc("العنصر التالي")))
                    assertFalse(device.hasObject(By.desc("العنصر السابق")))
                    val close = device.wait(Until.findObject(By.desc("إغلاق العارض")), 3000)
                    assertNotNull(close)
                    assertTrue("RTL retains the mirrored Back action", close!!.visibleCenter.x > device.displayWidth / 2)
                    assertBars(statusVisible = true)
                } finally {
                    instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(listener) }
                }
                device.click(device.displayWidth / 2, device.displayHeight / 2)
                assertTrue(device.wait(Until.gone(By.desc("إغلاق العارض")), 3000))
                assertBars(statusVisible = false)
                val navigationMode = device.executeShellCommand("cmd overlay lookup android android:integer/config_navBarInteractionMode").trim()
                if (navigationMode == "2") {
                    device.swipe(0, device.displayHeight / 2, device.displayWidth / 3, device.displayHeight / 2, 20)
                } else {
                    device.pressBack()
                }
                assertTrue(device.wait(Until.gone(By.res("media-viewer")), 3_000))
                assertNotNull("Return must expose the exited media", device.wait(Until.findObject(By.descContains("$prefix-$exit.png")), 5_000))
                memoryReceipt("browser-return")
                device.findObject(By.descContains("$prefix-$exit.png")).click()
                assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                assertEquals(1, resolver.delete(uris[exit], null, null))
                uris.removeAt(exit)
                assertTrue(device.wait(Until.hasObject(By.textContains("تعذر تحميل")), 5000))
                device.pressBack()
                assertTrue("Deleting the exited item must not leave the browser draw gate blocked",
                    device.wait(Until.gone(By.res("media-viewer")), 3000))
                val nextSurvivor = order[entryOrdinal + delta * 18 + 1]
                assertNotNull(device.wait(Until.findObject(By.descContains("$prefix-$nextSurvivor.png")), 5000))
                InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let { path ->
                    File(path, "viewer-opening.txt").writeText("openMs=$openMs; pages=18; decodedPixels=true; returned=$exit\n")
                }
            }
        } finally {
            previewCounters?.setEnabled(false)
            device.pressBack()
            uris.forEach { resolver.delete(it, null, null) }
            instrumentation.runOnMainSync { AppCompatDelegate.setApplicationLocales(originalLocales) }
            Configurator.getInstance().waitForIdleTimeout = timeout
        }
    }
}
