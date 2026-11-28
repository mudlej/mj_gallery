package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Rect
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
import com.mudlej.mjgallery.library.RefreshTrigger
import com.mudlej.mjgallery.media.PreviewPerformanceCounters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionPrefetchInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun albumsAlbumContentsAndFoldersWarmTheirLoadedNeighbors() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val resolver = context.contentResolver
        val device = UiDevice.getInstance(instrumentation)
        val density = context.resources.displayMetrics.density
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val prefix = "MJPrefetch-${System.nanoTime()}"
        val uris = mutableListOf<Uri>()
        var counters: PreviewPerformanceCounters? = null
        val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888).apply { eraseColor(android.graphics.Color.GREEN) }
        val png = java.io.ByteArrayOutputStream().also { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }.toByteArray()
        bitmap.recycle()
        fun seed(path: String, id: Int) {
            val uri = resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$prefix-$id.png")
                put(MediaStore.Images.Media.RELATIVE_PATH, path)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            })!!
            uris += uri
            resolver.openOutputStream(uri)!!.use { it.write(png) }
            assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
        }
        fun library() = (context.applicationContext as MjGalleryApplication).libraryCoordinator.state.value
        fun bar() = device.findObject(By.desc("Main destinations"))?.visibleBounds
        fun dismissBanner() { device.findObject(By.desc("Dismiss"))?.click() }
        fun root(name: String) {
            var found = false
            for (attempt in 0 until 6) {
                instrumentation.uiAutomation.clearCache()
                val nodes = device.wait(Until.findObjects(By.text(name)), 1000)
                if (!nodes.isNullOrEmpty()) { nodes.maxBy { it.visibleBounds.bottom }.click(); found = true; break }
                device.pressBack()
            }
            assertTrue("Root navigation: $name", found)
            device.waitForIdle()
            dismissBanner()
        }
        fun tiles(match: String): List<Pair<String, Rect>>? = try {
            instrumentation.uiAutomation.clearCache()
            device.findObjects(By.descContains(match)).map { it.contentDescription to it.visibleBounds }
        } catch (_: androidx.test.uiautomator.StaleObjectException) { null }
        fun settled(match: String): List<Pair<String, Rect>> {
            var last: List<Pair<String, Rect>>? = null
            val deadline = SystemClock.uptimeMillis() + 10_000
            while (SystemClock.uptimeMillis() < deadline) {
                val now = tiles(match)
                if (!now.isNullOrEmpty() && now == last) return now
                last = now
                SystemClock.sleep(200)
            }
            throw AssertionError("Tiles matching $match never settled")
        }
        fun open(label: String) {
            val node = settled("$label,").firstOrNull()?.second
            assertNotNull(label, node)
            device.click(node!!.centerX(), node.centerY())
            device.waitForIdle()
        }
        fun quiet() {
            var last = counters!!.snapshot()
            var stableSince = SystemClock.uptimeMillis()
            val deadline = stableSince + 60_000
            while (SystemClock.uptimeMillis() < deadline && SystemClock.uptimeMillis() - stableSince < 3_000) {
                SystemClock.sleep(200)
                val now = counters!!.snapshot()
                if (now.prefetchRequests != last.prefetchRequests || now.originalSourceDecodes != last.originalSourceDecodes) {
                    stableSince = SystemClock.uptimeMillis()
                }
                last = now
            }
        }
        fun scrollAndCheck(surface: String, match: String, cover: (Rect) -> android.graphics.Point?) {
            quiet()
            counters!!.reset()
            var swipes = 0
            while (counters!!.snapshot().prefetchRequests == 0L && swipes < 40) {
                device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 5, device.displayWidth / 2, device.displayHeight / 4, 8)
                settled(match)
                swipes++
            }
            val shown = settled(match)
            val snapshot = counters!!.snapshot()
            instrumentation.sendStatus(0, android.os.Bundle().apply { putString("collection_prefetch", "$surface $swipes $snapshot") })
            assertTrue("$surface: deep neighbours were never prefetched after $swipes swipes: $snapshot", snapshot.prefetchRequests > 0)
            val overlay = bar()
            val screen = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            try {
                val points = shown.mapNotNull { (description, bounds) -> cover(bounds)?.takeIf { point ->
                    point.y in 0 until screen.height && overlay?.contains(point.x, point.y) != true
                }?.let { description to it } }
                assertTrue("$surface: no fully visible tile to check", points.isNotEmpty())
                val placeholders = points.filter { (_, point) ->
                    val pixel = screen.getPixel(point.x, point.y)
                    !(android.graphics.Color.green(pixel) > 180 && android.graphics.Color.red(pixel) < 100 &&
                        android.graphics.Color.blue(pixel) < 100)
                }.map { it.first }
                assertTrue("$surface: tiles still undecoded after the scroll settled: $placeholders", placeholders.isEmpty())
            } finally { screen.recycle() }
        }
        try {
            repeat(COLLECTIONS) { seed("Pictures/$prefix/Item${it.toString().padStart(3, '0')}/", it) }
            repeat(ALBUM_ITEMS) { seed("Pictures/$prefix/AMany/", COLLECTIONS + it) }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { counters = it.previewPerformanceCounters.also { value -> value.setEnabled(true) } }
                (context.applicationContext as MjGalleryApplication).libraryCoordinator.requestRefresh(RefreshTrigger.PERMISSION_RESULT)
                val deadline = SystemClock.uptimeMillis() + 60_000
                while (SystemClock.uptimeMillis() < deadline &&
                    (library() as? LibraryState.Ready)?.let { it.itemCount >= uris.size && !it.refreshing } != true) SystemClock.sleep(50)
                root("Albums")
                assertNotNull("Seeded albums must be visible before testing prefetch",
                    device.wait(Until.findObject(By.descContains("Pictures/$prefix/")), 10_000))
                open("AMany")
                assertNotNull(device.wait(Until.findObject(By.descContains("$prefix-")), 10_000))
                scrollAndCheck("Album contents", "$prefix-") { tile ->
                    if (tile.height() * 10 < tile.width() * 9) null else android.graphics.Point(tile.centerX(), tile.centerY())
                }
                device.pressBack()
                device.waitForIdle()
                scrollAndCheck("Albums", "Pictures/$prefix/") { card ->
                    if (card.height() * 10 < card.width() * 9) null else android.graphics.Point(card.centerX(), card.top + card.width() / 3)
                }
                root("Folders")
                open("Pictures")
                open(prefix)
                assertNotNull(device.wait(Until.findObject(By.descContains("Item000,")), 10_000))
                scrollAndCheck("Folders", "Item") { row ->
                    val inset = ((12 + 28) * density).toInt()
                    if (row.height() < 56 * density) null else android.graphics.Point(row.left + inset, row.centerY())
                }
            }
        } finally {
            counters?.setEnabled(false)
            uris.forEach { resolver.delete(it, null, null) }
        }
    }

    private companion object {
        const val COLLECTIONS = 200
        const val ALBUM_ITEMS = 200
    }
}
