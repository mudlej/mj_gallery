package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import com.mudlej.mjgallery.design.R as DesignR

@RunWith(AndroidJUnit4::class)
class ViewerLandingTapInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = MediaManagementGrantRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val device = UiDevice.getInstance(instrumentation)

    @Test fun aTapAsAPageLandsTogglesTheBarsForThatPage() = landing(25) { viewer, order ->
        val dropped = mutableListOf<String>()
        for (index in 1 until order.size) {
            val next = order[index]
            val delay = TAP_DELAYS[(index - 1) % TAP_DELAYS.size]
            swipeAndAwait(viewer, next)
            val switchedAt = SystemClock.uptimeMillis()
            if (delay > 0) SystemClock.sleep(delay)
            val confirmedAtTap = viewer.state.value.confirmed
            val tapAt = SystemClock.uptimeMillis() - switchedAt
            device.click(device.displayWidth / 2, device.displayHeight / 2)
            val shown = barsShow(next, 1500)
            val selected = viewer.state.value.request?.item?.displayName
            println("K2 landing tap: page $index delay=$delay confirmedAtTap=$confirmedAtTap tapAt=$tapAt shown=$shown selected=$selected")
            if (!shown) dropped += "page $index (delay $delay ms, confirmed at tap $confirmedAtTap)"
            assertEquals("The tap must act on the page that landed", next, selected)
            if (!shown) {
                device.click(device.displayWidth / 2, device.displayHeight / 2)
                assertTrue("A tap after settling must show the bars for $next", barsShow(next, 3000))
            }
            assertTrue(awaitResumedComposeSettled())
        }
        assertTrue("Taps on a page that had just landed did not toggle the bars: $dropped", dropped.isEmpty())
    }

    @Test fun aSwipeAsAPageLandsStillPages() = landing(13) { viewer, order ->
        var index = 1
        while (index + 1 < order.size) {
            val delay = SWIPE_DELAYS[(index / 2) % SWIPE_DELAYS.size]
            swipeAndAwait(viewer, order[index])
            if (delay > 0) SystemClock.sleep(delay)
            swipeAndAwait(viewer, order[index + 1])
            println("K2 landing swipe: page ${index + 1} delay=$delay paged=true")
            assertTrue(awaitResumedComposeSettled())
            index += 2
        }
    }

    @Test fun aDoubleTapAsAPageLandsShowsTheBarsOnceWithoutZooming() = landing(9) { viewer, order ->
        val fit = zoomDescription(order.first())
        for (index in 1 until order.size) {
            val next = order[index]
            swipeAndAwait(viewer, next)
            doubleTapCentre()
            assertTrue("The double tap must show the bars for $next", barsShow(next, 1500))
            SystemClock.sleep(800)
            assertTrue("The second tap must not hide the bars again on $next", barsShow(next, 0))
            assertEquals("A double tap begun before the image is shown must not zoom $next", fit, zoomDescription(next))
            println("K2 landing double tap: page $index bars=once zoom=${zoomDescription(next)}")
            assertTrue(awaitResumedComposeSettled())
        }
    }

    private fun barsShow(name: String, timeoutMillis: Long) =
        instrumentation.uiAutomation.awaitFreshTree(timeoutMillis) { device.hasObject(By.text(name)) }

    private fun swipeAndAwait(viewer: ViewerViewModel, next: String) {
        device.swipe(device.displayWidth * 17 / 20, device.displayHeight / 2, device.displayWidth * 3 / 20, device.displayHeight / 2, 12)
        val deadline = SystemClock.uptimeMillis() + 5000
        while (viewer.state.value.request?.item?.displayName != next && SystemClock.uptimeMillis() < deadline) SystemClock.sleep(1)
        assertEquals("The viewer must select $next", next, viewer.state.value.request?.item?.displayName)
    }

    private fun doubleTapCentre() {
        val x = device.displayWidth / 2f
        val y = device.displayHeight / 2f
        repeat(2) { tap ->
            if (tap == 1) SystemClock.sleep(80)
            val down = SystemClock.uptimeMillis()
            for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
                if (action == MotionEvent.ACTION_UP) SystemClock.sleep(20)
                val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try { assertTrue(instrumentation.uiAutomation.injectInputEvent(event, true)) } finally { event.recycle() }
            }
        }
    }

    private fun zoomDescription(name: String): String? {
        val deadline = SystemClock.uptimeMillis() + 2000
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.uiAutomation.dropCachedTree()
            fun find(node: AccessibilityNodeInfo?): String? {
                if (node == null) return null
                if (node.contentDescription?.contains(name) == true && node.stateDescription != null) return node.stateDescription.toString()
                return (0 until node.childCount).firstNotNullOfOrNull { find(node.getChild(it)) }
            }
            (instrumentation.uiAutomation.windows.firstNotNullOfOrNull { find(it.root) }
                ?: find(instrumentation.uiAutomation.rootInActiveWindow))?.let { return it }
            SystemClock.sleep(16)
        }
        return null
    }

    private fun landing(count: Int, body: (ViewerViewModel, List<String>) -> Unit) {
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val idle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        val token = "Land${System.nanoTime()}"
        val uris = mutableListOf<Uri>()
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        try {
            repeat(count) { index ->
                val uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "$token-$index.jpg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$token/")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis() + (count - index) * 60_000L)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
                uris += uri
                val bitmap = Bitmap.createBitmap(240, 320, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(0xff2979cc.toInt())
                try { resolver.openOutputStream(uri, "w").use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, checkNotNull(it))) } }
                finally { bitmap.recycle() }
                check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) == 1)
            }
            val order = uris.indices.sortedWith(compareByDescending<Int> { resolver.productTimelineInstant(uris[it]) }
                .thenByDescending { ContentUris.parseId(uris[it]) }).map { "$token-$it.jpg" }
            ActivityScenario.launch(MainActivity::class.java).use {
                val albums = context.getString(DesignR.string.design_nav_albums)
                repeat(3) { if (!device.wait(Until.hasObject(By.text(albums)), if (it == 0) 10_000 else 3_000)) device.pressBack() }
                checkNotNull(device.wait(Until.findObject(By.text(albums)), 10_000)).click()
                checkNotNull(device.wait(Until.findObject(By.text(token)), 10_000)).click()
                checkNotNull(device.wait(Until.findObject(By.descContains(order.first())), 10_000)).click()
                assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                lateinit var viewer: ViewerViewModel
                instrumentation.runOnMainSync {
                    val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ViewerActivity>().single()
                    viewer = ViewModelProvider(activity)[ViewerViewModel::class.java]
                }
                assertTrue("The opened page must show its name", barsShow(order.first(), 5000))
                assertTrue(awaitResumedComposeSettled())
                body(viewer, order)
            }
        } finally {
            device.pressBack()
            uris.forEach { resolver.delete(it, null, null) }
            Configurator.getInstance().waitForIdleTimeout = idle
        }
    }

    private companion object {
        val TAP_DELAYS = longArrayOf(0, 10, 20, 50, 100, 150)
        val SWIPE_DELAYS = longArrayOf(0, 10, 20)
    }
}
