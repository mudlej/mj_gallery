package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.StaleObjectException
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.media.PreviewPerformanceCounters
import com.mudlej.mjgallery.media.PreviewPerformanceSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AlbumsScrollAfterWarmupInstalledTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun everyAlbumCoverIsWarmedWithinFiveSecondsDespiteABrokenCover() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val resolver = context.contentResolver
        val uris = mutableListOf<Uri>()
        val prefix = "MJScroll-${System.nanoTime()}"
        val start = System.currentTimeMillis()
        var counters: PreviewPerformanceCounters? = null
        fun root(label: String) {
            requireNotNull(device.findObjects(By.text(label)).maxByOrNull { it.visibleBounds.bottom }).click()
        }
        fun insert(name: String, date: Long, write: (java.io.OutputStream) -> Unit) {
            val uri = resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "$name.jpg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/$name/")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.DATE_TAKEN, date)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            })!!
            uris += uri
            resolver.openOutputStream(uri)!!.use(write)
            assertEquals(1, resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null))
        }
        fun displayDecodes(snapshot: PreviewPerformanceSnapshot) =
            snapshot.sourceDecodedSizeBuckets.filterKeys { it > FAR_EDGE_PX }.values.sum()
        fun coverDecodes(snapshot: PreviewPerformanceSnapshot) =
            snapshot.sourceDecodedSizeBuckets.filterKeys { it > FAR_EDGE_PX }.values.maxOrNull() ?: 0L
        fun capture(name: String) = InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let {
            device.takeScreenshot(java.io.File(it, "$name.png"))
            device.dumpWindowHierarchy(java.io.File(it, "$name.xml"))
        }
        fun library() = (context.applicationContext as MjGalleryApplication).libraryCoordinator.state.value
        try {
            (context.applicationContext as MjGalleryApplication).libraryCoordinator
                .requestRefresh(com.mudlej.mjgallery.library.RefreshTrigger.PERMISSION_RESULT)
            val initial = SystemClock.uptimeMillis() + 30_000
            while (SystemClock.uptimeMillis() < initial && library() !is LibraryState.Ready) SystemClock.sleep(50)
            val before = (library() as LibraryState.Ready).itemCount
            run {
                val photo = Bitmap.createBitmap(3_000, 2_000, Bitmap.Config.ARGB_8888)
                try {
                    val canvas = Canvas(photo)
                    repeat(ALBUMS) { index ->
                        canvas.drawPaint(Paint().apply {
                            shader = LinearGradient(0f, 0f, 3_000f, 2_000f, android.graphics.Color.rgb(index % 256, 90, 200),
                                android.graphics.Color.rgb(20, (index * 7) % 256, 60), Shader.TileMode.CLAMP)
                        })
                        insert("$prefix-$index", start + index * 1_000L) { photo.compress(Bitmap.CompressFormat.JPEG, 85, it) }
                    }
                } finally { photo.recycle() }
                insert("$prefix-broken", start + ALBUMS / 2 * 1_000L + 500) { it.write(ByteArray(4_096) { i -> (i * 31).toByte() }) }
                val published = SystemClock.uptimeMillis() + 30_000
                while (SystemClock.uptimeMillis() < published &&
                    ((library() as? LibraryState.Ready)?.itemCount ?: 0) < before + ALBUMS + 1) SystemClock.sleep(50)
                assertTrue("Library must publish the seeded images: ${library()}",
                    ((library() as? LibraryState.Ready)?.itemCount ?: 0) >= before + ALBUMS + 1)
            }
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { counters = it.previewPerformanceCounters.also { c -> c.setEnabled(true); c.reset() } }
                requireNotNull(device.wait(Until.findObject(By.text("Albums")), 10_000))
                root("Albums")
                val opened = SystemClock.uptimeMillis()
                var lastDecodes = -1L
                var quietSince = 0L
                while (SystemClock.uptimeMillis() - opened < 5_000) {
                    val decodes = displayDecodes(counters!!.snapshot())
                    if (decodes != lastDecodes) { lastDecodes = decodes; quietSince = SystemClock.uptimeMillis() - opened }
                    SystemClock.sleep(50)
                }
                val waited = counters!!.snapshot()
                capture("albums-before-scroll")
                var swipes = 0
                var shown: List<String>? = null
                while (swipes < 80) {
                    device.swipe(device.displayWidth / 2, device.displayHeight * 3 / 4, device.displayWidth / 2, device.displayHeight / 4, 12)
                    SystemClock.sleep(150)
                    val now = device.findObjects(By.descContains(prefix)).mapNotNull {
                        try { it.contentDescription } catch (_: StaleObjectException) { null }
                    }
                    if (swipes == 0) capture("albums-first-swipe")
                    if (now.isNotEmpty() && now == shown) break
                    shown = now
                    swipes++
                }
                SystemClock.sleep(1_000)
                capture("albums-after-scroll")
                val scrolled = counters!!.snapshot()
                val receipt = "decodingQuietAfterMs=$quietSince swipes=$swipes\nwaited=$waited\nscrolled=$scrolled"
                android.util.Log.i("MJAlbumsScroll", receipt)
                assertTrue(receipt, coverDecodes(waited) >= ALBUMS - 10)
                assertTrue(receipt, swipes > 3)
                assertTrue(receipt, displayDecodes(scrolled) - displayDecodes(waited) <= 3 * scrolled.failedCurrentIdentity)
            }
        } finally {
            counters?.setEnabled(false)
            uris.forEach { resolver.delete(it, null, null) }
        }
    }

    private companion object {
        const val ALBUMS = 150
        const val FAR_EDGE_PX = 128
    }
}
