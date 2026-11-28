package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.RefreshTrigger
import com.mudlej.mjgallery.media.PreviewPerformanceCounters
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ThumbnailContinuityInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun stationaryRefreshAndInsertionDoNotReloadUnchangedVisibleThumbnails() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val timeout = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val uris = mutableListOf<Uri>()
        val prefix = "mj-continuity-${System.nanoTime()}"
        var counters: PreviewPerformanceCounters? = null
        fun publish(index: Int) {
            val uri = context.contentResolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$prefix-$index.png")
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/MJContinuity/")
                put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis() + index)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            })!!
            uris += uri
            val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(android.graphics.Color.GREEN)
                context.contentResolver.openOutputStream(uri)!!.use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            assertEquals(1, context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
        }
        fun pixelsVisible(index: Int): Boolean {
            instrumentation.uiAutomation.clearCache()
            val bounds = device.findObject(By.descContains("$prefix-$index.png"))?.visibleBounds ?: return false
            val screenshot = instrumentation.uiAutomation.takeScreenshot() ?: return false
            return try {
                val color = screenshot.getPixel(bounds.centerX(), bounds.centerY())
                android.graphics.Color.green(color) > 200 && android.graphics.Color.red(color) < 30
            } finally { screenshot.recycle() }
        }
        suspend fun awaitPixels(index: Int) = withTimeout(5000) { while (!pixelsVisible(index)) delay(16) }
        try {
            repeat(4, ::publish)
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var activity: MainActivity
                scenario.onActivity {
                    activity = it
                    counters = it.previewPerformanceCounters.also { value -> value.setEnabled(true); value.reset() }
                }
                withTimeout(5000) { activity.libraryCoordinator.state.first { it is LibraryState.Ready && !it.refreshing } }
                repeat(4) { awaitPixels(it) }
                val before = counters!!.snapshot()
                repeat(3) {
                    val refreshed = async(start = CoroutineStart.UNDISPATCHED) {
                        withTimeout(5000) {
                            activity.libraryCoordinator.state.first { it is LibraryState.Ready && it.refreshing }
                            activity.libraryCoordinator.state.first { it is LibraryState.Ready && !it.refreshing }
                        }
                    }
                    activity.libraryCoordinator.requestRefresh(RefreshTrigger.RETRY)
                    refreshed.await()
                    repeat(4) { awaitPixels(it) }
                }
                assertEquals("No-op refresh must not rebind the viewport", before.renderRequests, counters!!.snapshot().renderRequests)
                val start = android.os.SystemClock.elapsedRealtimeNanos()
                publish(4)
                awaitPixels(4)
                val newPixelsMs = (android.os.SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
                repeat(4) { awaitPixels(it) }
                val after = counters!!.snapshot()
                assertEquals("Only the newly published tile needs a request", before.renderRequests + 1, after.renderRequests)
                assertTrue(device.takeScreenshot(java.io.File(context.filesDir, "thumbnail-continuity.png")))
                instrumentation.sendStatus(0, android.os.Bundle().apply {
                    putString("thumbnail_continuity", "newPixelsMs=$newPixelsMs before=$before after=$after")
                })
            }
        } finally {
            counters?.setEnabled(false)
            uris.forEach { context.contentResolver.delete(it, null, null) }
            Configurator.getInstance().waitForIdleTimeout = timeout
        }
    }
}
