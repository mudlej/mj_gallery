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
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class CoverFallbackInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun albumsAndDescendantFoldersUseTheSampledReadableCoverAcrossPublicationWithoutRetry() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        if (Build.VERSION.SDK_INT >= 33) instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_VIDEO)
        val resolver = context.contentResolver
        val uris = mutableListOf<Uri>()
        val albumName = "MJCover-${System.nanoTime()}"
        val folderName = "$albumName-Parent"
        val ranking = linkedMapOf<String, MutableList<Pair<Uri, Int>>>()
        fun seed(path: String, rank: Int, video: Boolean = false,
            color: Int? = if (rank == 6) android.graphics.Color.RED else if (rank == 10) android.graphics.Color.GREEN else null) {
            val uri = resolver.insert(if (video) MediaStore.Video.Media.getContentUri("external_primary")
                else MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$albumName-$rank.${if (video) "mp4" else "png"}")
                put(MediaStore.Images.Media.MIME_TYPE, if (video) "video/mp4" else "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, path)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            })!!
            uris += uri
            ranking.getOrPut(path) { mutableListOf() } += uri to rank
            resolver.openOutputStream(uri)!!.use { output ->
                if (color != null) {
                    val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(color)
                    try { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) } finally { bitmap.recycle() }
                } else output.write(if (video) byteArrayOf(0, 0, 0, 24, 0x66, 0x74, 0x79, 0x70, 0x69, 0x73, 0x6f, 0x6d,
                    0, 0, 0, 0, 0x69, 0x73, 0x6f, 0x6d, 0x6d, 0x70, 0x34, 0x32)
                    else byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
            }
            assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
        }
        val searches = HashMap<String, Int>()
        fun green(label: String): Boolean {
            instrumentation.uiAutomation.clearCache()
            val bar = device.findObject(By.desc("Main destinations"))?.visibleBounds?.top ?: device.displayHeight
            val bounds = device.findObject(By.descContains("$label,"))?.visibleBounds
            if (bounds == null || bounds.height() <= 0 || bounds.bottom > bar) {
                val misses = (searches[label] ?: 0) + 1
                searches[label] = misses
                val x = device.displayWidth / 2
                if (misses % 8 == 0) repeat(3) { device.swipe(x, device.displayHeight / 3, x, device.displayHeight * 4 / 5, 5) }
                else device.swipe(x, device.displayHeight * 3 / 5, x, device.displayHeight * 2 / 5, 20)
                device.waitForIdle()
                return false
            }
            val shot = instrumentation.uiAutomation.takeScreenshot() ?: return false
            return try {
                val list = bounds.width() > bounds.height() * 2
                val pixel = shot.getPixel(if (list) bounds.left + bounds.height() / 2 else bounds.centerX(),
                    if (list) bounds.centerY() else bounds.top + bounds.height() / 4)
                android.graphics.Color.green(pixel) > 200 && android.graphics.Color.red(pixel) < 40
            } finally { shot.recycle() }
        }
        suspend fun awaitCover(label: String) {
            repeat(3) { device.swipe(device.displayWidth / 2, device.displayHeight / 3, device.displayWidth / 2, device.displayHeight * 4 / 5, 5) }
            try { withTimeout(15000) { while (!green(label)) delay(30) } }
            catch (failure: kotlinx.coroutines.TimeoutCancellationException) {
                device.dumpWindowHierarchy(System.out)
                throw AssertionError("Expected sampled green cover for $label", failure)
            }
        }
        fun root(name: String) {
            var found = false
            for (attempt in 0 until 6) {
                instrumentation.uiAutomation.clearCache()
                val nodes = device.wait(Until.findObjects(By.text(name)), 1000)
                if (!nodes.isNullOrEmpty()) { nodes.maxBy { it.visibleBounds.bottom }.click(); found = true; break }
                device.pressBack()
            }
            assertTrue("Root navigation: $name", found)
            if (name == "Albums") {
                repeat(3) { device.swipe(device.displayWidth / 2, device.displayHeight / 3,
                    device.displayWidth / 2, device.displayHeight * 4 / 5, 5) }
            }
        }
        try {
            for (rank in 20 downTo 1) {
                seed("Pictures/$albumName/", rank)
                seed("Pictures/$folderName/Deep/", rank)
            }
            seed("DCIM/$albumName-Video/", 1, color = android.graphics.Color.GREEN)
            seed("DCIM/$albumName-Bad/", 1)
            val second = System.currentTimeMillis() / 1000
            withTimeout(2000) { while (System.currentTimeMillis() / 1000 == second) delay(10) }
            seed("DCIM/$albumName-Video/", 0, video = true)
            for ((path, expected) in ranking) {
                val ordered = expected.map { (uri, rank) ->
                    resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_ADDED), null, null, null)!!.use {
                        assertTrue("Published row remains readable: $uri", it.moveToFirst())
                        Triple(rank, resolver.productTimelineInstant(uri),
                            android.content.ContentUris.parseId(uri))
                    }
                }.sortedWith(compareByDescending<Triple<Int, Long, Long>> { it.second }.thenByDescending { it.third })
                assertEquals("Authoritative fixture ordering for $path", expected.map { it.second }.sorted(), ordered.map { it.first })
            }
            ActivityScenario.launch(MainActivity::class.java).use {
                root("Albums")
                seed("Pictures/$albumName-Late/", 1, color = android.graphics.Color.GREEN)
                awaitCover(albumName)
                awaitCover("$albumName-Video")
                awaitCover("$albumName-Late")
                assertNotNull(device.wait(Until.findObject(By.descContains("$albumName-Bad,")), 5000))
                assertNull("Covers never expose a Retry control", device.wait(Until.findObject(By.desc("Retry cover")), 3000))
                awaitCover(albumName)
                root("Folders")
                val pictures = device.wait(Until.findObject(By.descContains("Pictures,")), 5000)
                assertNotNull(pictures)
                pictures!!.click()
                awaitCover(folderName)
                assertTrue(device.takeScreenshot(java.io.File(context.filesDir, "cover-fallback.png")))
                device.pressBack()
                root("Albums")
                awaitCover(albumName)
            }
        } finally { uris.forEach { resolver.delete(it, null, null) } }
    }
}
