package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.media.PreviewPerformanceCounters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverWarmupInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun unvisitedAlbumsAndFoldersOpenWithWarmedCoversAndNoNewDecodes() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val resolver = context.contentResolver
        val uris = mutableListOf<Uri>()
        val prefix = "MJWarm-${System.nanoTime()}"
        var counters: PreviewPerformanceCounters? = null
        fun root(label: String) {
            instrumentation.uiAutomation.clearCache()
            requireNotNull(device.findObjects(By.text(label)).maxByOrNull { it.visibleBounds.bottom }).click()
            device.waitForIdle()
        }
        fun seen(description: String): Boolean {
            val deadline = SystemClock.uptimeMillis() + 15_000
            while (SystemClock.uptimeMillis() < deadline) {
                instrumentation.uiAutomation.clearCache()
                if (device.wait(Until.findObject(By.descContains(description)), 1_000) != null) return true
                device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 5, device.displayWidth / 2, device.displayHeight / 3, 30)
            }
            InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let {
                device.dumpWindowHierarchy(java.io.File(it, "cover-warmup-failure.xml"))
                device.takeScreenshot(java.io.File(it, "cover-warmup-failure.png"))
            }
            return false
        }
        fun settle() {
            var last = counters!!.snapshot()
            var stableSince = SystemClock.uptimeMillis()
            val deadline = stableSince + 30_000
            while (SystemClock.uptimeMillis() < deadline && SystemClock.uptimeMillis() - stableSince < 3_000) {
                SystemClock.sleep(200)
                val now = counters!!.snapshot()
                if (now.originalSourceDecodes != last.originalSourceDecodes || now.thumbnailDiskWrites != last.thumbnailDiskWrites ||
                    now.prefetchRequests != last.prefetchRequests) stableSince = SystemClock.uptimeMillis()
                last = now
            }
        }
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { counters = it.previewPerformanceCounters.also { c -> c.setEnabled(true); c.reset() } }
                root("Timeline")
                fun library() = (context.applicationContext as MjGalleryApplication).libraryCoordinator.state.value
                val before = (library() as LibraryState.Ready).itemCount
                repeat(6) { index ->
                    val bitmap = Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(android.graphics.Color.rgb(40 * index, 255 - 30 * index, 90))
                    val uri = resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, "$prefix-$index.png")
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$prefix-$index/")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis() + index)
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    })!!
                    uris += uri
                    try { resolver.openOutputStream(uri)!!.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                    finally { bitmap.recycle() }
                    assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
                }
                val deadline = SystemClock.uptimeMillis() + 15_000
                while (SystemClock.uptimeMillis() < deadline &&
                    (library() as? LibraryState.Ready)?.let { it.itemCount >= before + 6 && !it.refreshing } != true) SystemClock.sleep(50)
                assertTrue("Library must publish the seeded images: ${library()}",
                    (library() as? LibraryState.Ready)?.let { it.itemCount >= before + 6 && !it.refreshing } == true)
                settle()
                val warmed = counters!!.snapshot()
                root("Albums")
                assertTrue("Albums must show $prefix-5", seen("$prefix-5,"))
                settle()
                val albums = counters!!.snapshot()
                root("Folders")
                device.wait(Until.findObject(By.descContains("Pictures")), 10_000)
                settle()
                val folders = counters!!.snapshot()
                val receipt = "warmed=$warmed\nalbums=$albums\nfolders=$folders"
                android.util.Log.i("MJCoverWarmup", receipt)
                val entryWarmup = (albums.requestedSizeBuckets[128] ?: 0) - (warmed.requestedSizeBuckets[128] ?: 0)
                assertTrue(receipt, albums.originalSourceDecodes - warmed.originalSourceDecodes <= entryWarmup)
                assertEquals(receipt, albums.thumbnailDiskWrites, folders.thumbnailDiskWrites)
            }
        } finally {
            counters?.setEnabled(false)
            uris.forEach { resolver.delete(it, null, null) }
        }
    }
}
