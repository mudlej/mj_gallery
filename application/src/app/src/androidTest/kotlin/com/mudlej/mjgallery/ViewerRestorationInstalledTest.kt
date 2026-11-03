package com.mudlej.mjgallery

import android.Manifest
import android.content.ComponentCallbacks2
import android.content.ContentValues
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import android.view.ViewTreeObserver
import androidx.lifecycle.ViewModelProvider
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.feature.viewer.ViewerViewModel
import com.mudlej.mjgallery.media.ViewerFrame
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ViewerRestorationInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun clearedCacheAndConsumedTokenRecreationExposesTheRetainedConfirmedFitOnFirstDraw() = exercise(false)

    @Test fun imageUnfoldReachesFirstDrawWithConfirmedPixels() = exercise(true)

    @Test fun zoomedImageUnfoldPreservesZoomAndConfirmedPixels() = exercise(true, zoom = true)

    @Suppress("DEPRECATION")
    private fun exercise(unfold: Boolean, zoom: Boolean = false) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val previousSize = device.executeShellCommand("wm size").lineSequence()
            .firstOrNull { it.startsWith("Override size:") }?.substringAfter(':')?.trim()
        val name = "viewer-restore-${System.nanoTime()}.png"
        fun imageNode(): android.view.accessibility.AccessibilityNodeInfo? {
            instrumentation.uiAutomation.clearCache()
            fun find(node: android.view.accessibility.AccessibilityNodeInfo?): android.view.accessibility.AccessibilityNodeInfo? {
                if (node == null) return null
                if (node.contentDescription?.contains(name) == true && node.stateDescription != null) return node
                return (0 until node.childCount).firstNotNullOfOrNull { find(node.getChild(it)) }
            }
            return instrumentation.uiAutomation.windows.firstNotNullOfOrNull { find(it.root) }
                ?: find(instrumentation.uiAutomation.rootInActiveWindow)
        }
        fun awaitImageNode(): android.view.accessibility.AccessibilityNodeInfo {
            val deadline = android.os.SystemClock.uptimeMillis() + 3000
            while (android.os.SystemClock.uptimeMillis() < deadline) {
                imageNode()?.let { return it }
                android.os.SystemClock.sleep(16)
            }
            throw AssertionError("The recreated viewer must expose the current image's zoom semantics")
        }
        fun sourceScale(node: android.view.accessibility.AccessibilityNodeInfo): Float {
            val bounds = android.graphics.Rect().also(node::getBoundsInScreen)
            val number = java.text.NumberFormat.getNumberInstance(context.resources.configuration.locales[0])
            val zoomLevel = checkNotNull(number.parse(node.stateDescription.toString().substringAfterLast(' '))).toFloat()
            return zoomLevel * minOf(bounds.width() / 1440f, bounds.height() / 2160f)
        }
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/png")
            put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJViewerTest/")
            put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis() + 60_000)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }))
        try {
            val bitmap = Bitmap.createBitmap(1440, 2160, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(0xff2979cc.toInt())
            resolver.openOutputStream(uri, "w").use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, checkNotNull(it))) }
            bitmap.recycle()
            assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
            ActivityScenario.launch(MainActivity::class.java).use {
                val tile = device.wait(Until.findObject(By.descContains(name)), 10_000)
                assertNotNull(tile)
                tile!!.click()
                assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                val restoredZoom = if (zoom) {
                    val node = awaitImageNode()
                    val initialZoom = node.stateDescription.toString()
                    val label = context.getString(com.mudlej.mjgallery.media.R.string.media_zoom_in)
                    assertTrue(node.performAction(node.actionList.single { it.label?.toString() == label }.id))
                    instrumentation.uiAutomation.waitForIdle(300, 3000)
                    val zoomed = awaitImageNode()
                    assertNotEquals("Zoom must change before unfolding", initialZoom, zoomed.stateDescription.toString())
                    sourceScale(zoomed)
                } else null
                lateinit var original: ViewerActivity
                lateinit var retained: ViewerFrame
                lateinit var model: ViewerViewModel
                instrumentation.runOnMainSync {
                    original = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ViewerActivity>().single()
                    model = ViewModelProvider(original)[ViewerViewModel::class.java]
                    retained = checkNotNull(model.stillState.value.frame)
                    assertTrue(model.canExpose())
                    (context.applicationContext as MjGalleryApplication)
                        .onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
                    val bounds = original.windowManager.currentWindowMetrics.bounds
                    assertNull("The recreation must not depend on a Coil cache hit", original.images.cached(retained.source, bounds.width(), bounds.height()))
                }
                val firstDraw = CountDownLatch(1)
                val outcome = AtomicReference<Boolean>()
                val created = java.util.concurrent.atomic.AtomicLong()
                val gated = java.util.concurrent.atomic.AtomicLong()
                val listener = ActivityLifecycleCallback { activity, stage ->
                    if (activity is ViewerActivity && activity !== original && stage == Stage.CREATED) {
                        created.set(android.os.SystemClock.uptimeMillis())
                        activity.window.decorView.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
                            override fun onDraw() {
                                if (outcome.get() != null) return
                                gated.set(android.os.SystemClock.uptimeMillis() - created.get())
                                val current = ViewModelProvider(activity)[ViewerViewModel::class.java]
                                outcome.set(current === model && current.canExpose() && current.state.value.confirmed &&
                                    (unfold || current.stillState.value.frame === retained))
                                firstDraw.countDown()
                                activity.window.decorView.post { activity.window.decorView.viewTreeObserver.removeOnDrawListener(this) }
                            }
                        })
                    }
                }
                instrumentation.runOnMainSync {
                    ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(listener)
                    if (!unfold) original.recreate()
                }
                try {
                    if (unfold) device.executeShellCommand("wm size ${device.displayWidth * 2}x${device.displayHeight}")
                    val drew = firstDraw.await(4, TimeUnit.SECONDS)
                    if (!drew) instrumentation.runOnMainSync {
                        val viewers = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                            .filterIsInstance<ViewerActivity>()
                        viewers.forEach(ViewerActivity::finish)
                    }
                    assertTrue("Recreation must reach a first exposure before Android's input timeout", drew)
                    assertEquals("First exposure must already be the retained, reader-confirmed fit", true, outcome.get())
                    assertTrue("The fit must open the draw gate, not its ${com.mudlej.mjgallery.integration.DRAW_GATE_LIMIT_MS} ms limit (${gated.get()} ms)",
                        gated.get() < com.mudlej.mjgallery.integration.DRAW_GATE_LIMIT_MS)
                    assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 3000))
                    assertFalse(device.hasObject(By.text(context.getString(com.mudlej.mjgallery.feature.viewer.R.string.viewer_loading))))
                    val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try { assertEquals(0xff2979cc.toInt(), screen.getPixel(screen.width / 2, screen.height / 2)) }
                    finally { screen.recycle() }
                    if (zoom) {
                        instrumentation.uiAutomation.waitForIdle(300, 3000)
                        assertEquals("Source-pixel magnification must survive unfolding",
                            checkNotNull(restoredZoom), sourceScale(awaitImageNode()), 0.15f)
                    }
                } finally {
                    instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(listener) }
                }
                device.pressBack()
                assertTrue(device.wait(Until.gone(By.res("media-viewer")), 3000))
            }
        } finally {
            device.pressBack()
            resolver.delete(uri, null, null)
            if (unfold) device.executeShellCommand(previousSize?.let { "wm size $it" } ?: "wm size reset")
        }
    }
}
