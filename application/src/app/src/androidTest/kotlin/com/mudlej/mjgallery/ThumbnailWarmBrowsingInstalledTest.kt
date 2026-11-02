package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.media.PreviewPerformanceCounters
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class ThumbnailWarmBrowsingInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun pageAlbumAndHundredImageReturnsReuseDisplayedOrCachedThumbnails() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val externalPackage = InstrumentationRegistry.getArguments().getString("thumbnailTargetPackage")
        require(externalPackage == null || externalPackage == "com.mudlej.mjgallery")
        java.io.File(context.filesDir, "thumbnail-warm-return.txt").delete()
        val device = UiDevice.getInstance(instrumentation)
        val idle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        if (externalPackage != null) instrumentation.uiAutomation.grantRuntimePermission(externalPackage,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val prefix = "MJWarm-${System.nanoTime()}"
        val uris = mutableListOf<Uri>()
        var counters: PreviewPerformanceCounters? = PreviewPerformanceCounters()
        val receipts = mutableListOf<String>()
        val bitmap = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        fun root(label: String) {
            repeat(6) {
                instrumentation.uiAutomation.clearCache()
                val node = device.wait(Until.findObjects(By.text(label)), 1000)?.maxByOrNull { it.visibleBounds.bottom }
                if (node != null) { node.click(); return }
                device.pressBack()
            }
            error("Missing root $label")
        }
        fun visible(label: String): Boolean {
            instrumentation.uiAutomation.clearCache()
            val bounds = device.findObject(By.descContains(label))?.visibleBounds ?: return false
            if (bounds.width() < 10 || bounds.height() < 10) return false
            val screenshot = instrumentation.uiAutomation.takeScreenshot() ?: return false
            return try {
                val color = screenshot.getPixel(bounds.centerX(), bounds.top + bounds.height() / 3)
                Color.green(color) > 200 && Color.red(color) < 30
            } finally { screenshot.recycle() }
        }
        suspend fun awaitPixels(label: String) {
            withTimeout(10_000) { while (!visible(label)) delay(16) }
        }
        suspend fun awaitVisibleRequestsSettled() {
            withTimeout(5_000) {
                var previous = counters!!.snapshot().renderRequests
                var stableSince = SystemClock.elapsedRealtime()
                while (SystemClock.elapsedRealtime() - stableSince < 400) {
                    delay(20)
                    val current = counters!!.snapshot().renderRequests
                    if (current != previous) { previous = current; stableSince = SystemClock.elapsedRealtime() }
                }
            }
        }
        suspend fun receipt(name: String, label: String, action: () -> Unit) {
            awaitVisibleRequestsSettled()
            val before = counters!!.snapshot()
            val beforeLibrary = (context.applicationContext as MjGalleryApplication).libraryCoordinator.state.value
            val started = SystemClock.elapsedRealtimeNanos()
            action()
            awaitPixels(label)
            if (externalPackage == null) assertEquals("$name must retain the already displayed viewport; before=$before after=${counters!!.snapshot()} libraryBefore=$beforeLibrary libraryAfter=${(context.applicationContext as MjGalleryApplication).libraryCoordinator.state.value} receipts=$receipts",
                before.renderRequests, counters!!.snapshot().renderRequests)
            receipts += "$name elapsedMs=${(SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0} before=$before after=${counters!!.snapshot()}"
        }
        fun scroll(forward: Boolean) {
            val top = device.displayHeight / 3
            val bottom = device.displayHeight * 4 / 5
            device.swipe(device.displayWidth / 2, if (forward) bottom else top,
                device.displayWidth / 2, if (forward) top else bottom, 45)
        }
        try {
            repeat(120) { index ->
                val uri = resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, "$prefix-$index.png")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$prefix/")
                    put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                    put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis() + index)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                })!!
                uris += uri
                resolver.openOutputStream(uri)!!.use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
            }
            (if (externalPackage == null) ActivityScenario.launch(MainActivity::class.java) else null).use { scenario ->
                if (externalPackage != null) context.startActivity(android.content.Intent()
                    .setClassName(externalPackage, "$externalPackage.MainActivity")
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                scenario?.onActivity { counters = it.previewPerformanceCounters.also { c -> c.setEnabled(true); c.reset() } }
                root("Timeline")
                repeat(12) { scroll(false) }
                awaitPixels("$prefix-119.png")
                root("Albums")
                awaitPixels("$prefix,")
                receipt("page-return", "$prefix-119.png") { root("Timeline") }
                root("Memories")
                receipt("memories-return", "$prefix-119.png") { root("Timeline") }
                root("Albums")
                awaitPixels("$prefix,")
                device.wait(Until.findObject(By.descContains("$prefix,")), 5000)!!.click()
                awaitPixels("$prefix-119.png")
                receipt("album-return", "$prefix,") { device.pressBack() }
                root("Timeline")
                var foundBottom = false
                for (attempt in 0 until 24) {
                    if (visible("$prefix-0.png")) { foundBottom = true; break }
                    scroll(true)
                }
                assertTrue("Must traverse at least 119 images before checking return", foundBottom)
                val before = counters!!.snapshot()
                for (attempt in 0 until 24) {
                    if (visible("$prefix-119.png")) break
                    scroll(false)
                }
                awaitPixels("$prefix-119.png")
                val after = counters!!.snapshot()
                if (externalPackage == null) assertTrue("Scroll return must exercise cache reuse", after.memoryHits + after.thumbnailDiskHits > before.memoryHits + before.thumbnailDiskHits)
                receipts += "scroll-119-return before=$before after=$after"
                repeat(5) { index ->
                    val name = "$prefix-fresh-$index.png"
                    val uri = resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                        put(MediaStore.Images.Media.DISPLAY_NAME, name)
                        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$prefix/")
                        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                        put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis() + 1000 + index)
                        put(MediaStore.Images.Media.IS_PENDING, 1)
                    })!!
                    uris += uri
                    resolver.openOutputStream(uri)!!.use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                    val started = SystemClock.elapsedRealtimeNanos()
                    assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
                    awaitPixels(name)
                    receipts += "fresh-$index visiblePixelsMs=${(SystemClock.elapsedRealtimeNanos() - started) / 1_000_000.0}"
                }
                assertTrue(device.takeScreenshot(java.io.File(context.filesDir, "thumbnail-warm-return.png")))
                android.util.Log.i("MJWarmReturn", receipts.joinToString("\n"))
                java.io.File(context.filesDir, "thumbnail-warm-return.txt").writeText(receipts.joinToString("\n"))
                instrumentation.sendStatus(0, android.os.Bundle().apply { putString("warm_browsing", receipts.joinToString("\n")) })
            }
        } finally {
            counters?.setEnabled(false)
            bitmap.recycle()
            uris.forEach { resolver.delete(it, null, null) }
            Configurator.getInstance().waitForIdleTimeout = idle
        }
    }
}
