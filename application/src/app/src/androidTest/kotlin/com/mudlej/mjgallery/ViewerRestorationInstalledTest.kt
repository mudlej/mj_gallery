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
    @Suppress("DEPRECATION")
    @Test fun clearedCacheAndConsumedTokenRecreationExposesTheRetainedConfirmedFitOnFirstDraw() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val name = "viewer-restore-${System.nanoTime()}.png"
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
                lateinit var original: ViewerActivity
                lateinit var retained: ViewerFrame
                lateinit var model: ViewerViewModel
                instrumentation.runOnMainSync {
                    original = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                        .filterIsInstance<ViewerActivity>().single()
                    model = ViewModelProvider(original)[ViewerViewModel::class.java]
                    retained = checkNotNull(model.stillState.value.frame)
                    assertTrue(model.canExpose())
                    (context.applicationContext as MjGalleryApplication).previewCacheController
                        .onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
                    val bounds = original.windowManager.currentWindowMetrics.bounds
                    assertNull("The recreation must not depend on a Coil cache hit", original.images.cached(retained.source, bounds.width(), bounds.height()))
                }
                val firstDraw = CountDownLatch(1)
                val outcome = AtomicReference<Boolean>()
                val listener = ActivityLifecycleCallback { activity, stage ->
                    if (activity is ViewerActivity && activity !== original && stage == Stage.CREATED) {
                        activity.window.decorView.viewTreeObserver.addOnDrawListener(object : ViewTreeObserver.OnDrawListener {
                            override fun onDraw() {
                                if (outcome.get() != null) return
                                val current = ViewModelProvider(activity)[ViewerViewModel::class.java]
                                outcome.set(current === model && current.canExpose() && current.state.value.confirmed &&
                                    current.stillState.value.frame === retained)
                                firstDraw.countDown()
                                activity.window.decorView.post { activity.window.decorView.viewTreeObserver.removeOnDrawListener(this) }
                            }
                        })
                    }
                }
                instrumentation.runOnMainSync {
                    ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(listener)
                    original.recreate()
                }
                try {
                    assertTrue("Recreation must reach a first exposure", firstDraw.await(10, TimeUnit.SECONDS))
                    assertEquals("First exposure must already be the retained, reader-confirmed fit", true, outcome.get())
                    assertTrue(device.wait(Until.hasObject(By.res("media-viewer")), 3000))
                    assertFalse(device.hasObject(By.text(context.getString(com.mudlej.mjgallery.feature.viewer.R.string.viewer_loading))))
                    val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
                    try { assertEquals(0xff2979cc.toInt(), screen.getPixel(screen.width / 2, screen.height / 2)) }
                    finally { screen.recycle() }
                } finally {
                    instrumentation.runOnMainSync { ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(listener) }
                }
                device.pressBack()
                assertTrue(device.wait(Until.gone(By.res("media-viewer")), 3000))
            }
        } finally { device.pressBack(); resolver.delete(uri, null, null) }
    }
}
