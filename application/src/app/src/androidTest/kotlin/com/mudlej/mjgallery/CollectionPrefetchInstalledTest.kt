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
import com.mudlej.mjgallery.media.PreviewPerformanceCounters
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class CollectionPrefetchInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun albumsAlbumContentsAndFoldersWarmTheirLoadedNeighbors() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val prefix = "MJPrefetch-${System.nanoTime()}"
        val uris = mutableListOf<Uri>()
        var counters: PreviewPerformanceCounters? = null
        fun seed(path: String, id: Int) {
            val uri = resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$prefix-$id.png")
                put(MediaStore.Images.Media.RELATIVE_PATH, path)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            })!!
            uris += uri
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.GREEN)
            try { resolver.openOutputStream(uri)!!.use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
            finally { bitmap.recycle() }
            assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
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
                repeat(5) { device.swipe(device.displayWidth / 2, device.displayHeight / 3,
                    device.displayWidth / 2, device.displayHeight * 4 / 5, 5) }
            }
        }
        fun open(label: String) {
            val node = device.wait(Until.findObject(By.descContains("$label,")), 5000)
            assertNotNull(label, node); node!!.click()
        }
        suspend fun scrollAndCheck(surface: String) {
            counters!!.reset()
            device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4,
                device.displayWidth / 2, device.displayHeight / 2, 30)
            withTimeout(10000) { while (counters!!.snapshot().prefetchRequests == 0L) delay(20) }
            instrumentation.sendStatus(0, android.os.Bundle().apply { putString("collection_prefetch", "$surface ${counters!!.snapshot()}") })
        }
        try {
            repeat(20) { seed("Pictures/$prefix/Item${it.toString().padStart(2, '0')}/", it) }
            repeat(60) { seed("Pictures/$prefix/Many/", it + 20) }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { counters = it.previewPerformanceCounters.also { value -> value.setEnabled(true) } }
                root("Albums")
                instrumentation.uiAutomation.clearCache()
                val many = device.wait(Until.findObject(By.descContains("Many,")), 10000)
                if (many == null) device.dumpWindowHierarchy(System.out)
                assertNotNull("Many album must be visible before testing prefetch", many)
                scrollAndCheck("Albums")
                device.swipe(device.displayWidth / 2, device.displayHeight / 2, device.displayWidth / 2, device.displayHeight * 3 / 4, 30)
                open("Many")
                assertNotNull(device.wait(Until.findObject(By.descContains("$prefix-")), 10000))
                scrollAndCheck("Album contents")
                device.pressBack()
                root("Folders")
                open("Pictures")
                open(prefix)
                assertNotNull(device.wait(Until.findObject(By.descContains("Item00,")), 10000))
                scrollAndCheck("Folders")
            }
        } finally {
            counters?.setEnabled(false)
            uris.forEach { resolver.delete(it, null, null) }
        }
    }
}
