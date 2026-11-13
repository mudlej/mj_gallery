package com.mudlej.mjgallery

import android.content.ContentUris
import android.graphics.Bitmap
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.media.privacy.PrivateShareSource
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivateShareFreshnessInstalledTest {
    @Test fun publishedImageAppearsWhileMetadataIsRemoved() {
        val config = Configurator.getInstance()
        val previousIdle = config.waitForIdleTimeout
        config.waitForIdleTimeout = 0
        try { InstalledShellScenarioFixture.launch().use { fixture ->
            val files = TransferTestFiles(fixture)
            val ui = fixture.ui
            try {
                val random = java.util.Random(7)
                val sources = (0 until 6).map { index ->
                    val uri = files.seedBytes(files.sourcePath, "${files.token}-large-$index.png", "image/png") { output ->
                        val edge = 2000
                        val image = Bitmap.createBitmap(edge, edge, Bitmap.Config.ARGB_8888)
                        try {
                            val row = IntArray(edge)
                            for (y in 0 until edge) { for (x in 0 until edge) row[x] = random.nextInt() or (0xff shl 24); image.setPixels(row, 0, edge, 0, y, edge, 1) }
                            check(image.compress(Bitmap.CompressFormat.PNG, 0, output))
                        } finally { image.recycle() }
                    }
                    PrivateShareSource(requireNotNull(MediaKey.create(MediaStore.getVolumeName(uri), MediaKind.IMAGE,
                        ContentUris.parseId(uri)).getOrNull()), 1)
                }
                ui.clickSelectableText("Timeline")
                val exporter = (ui.instrumentation.targetContext.applicationContext as MjGalleryApplication).privateShare
                val started = AtomicBoolean(false)
                val endedAt = AtomicLong(Long.MAX_VALUE)
                val export = CoroutineScope(Dispatchers.Default).async {
                    exporter.export(sources) { done, _ -> if (done >= 0) started.set(true) }.also {
                        endedAt.set(SystemClock.elapsedRealtimeNanos())
                    }
                }
                val deadline = SystemClock.elapsedRealtime() + 5000
                while (!started.get() && SystemClock.elapsedRealtime() < deadline) Thread.sleep(10)
                assertTrue("Export must start", started.get())
                val newName = "${files.token}-new.png"
                files.seed(files.sourcePath, newName, 0xffcc7929.toInt())
                val availableAt = SystemClock.elapsedRealtimeNanos()
                assertTrue(ui.device.wait(Until.hasObject(By.descContains(newName)), 1500))
                val visibleAt = SystemClock.elapsedRealtimeNanos()
                val elapsedMs = (visibleAt - availableAt) / 1_000_000.0
                val result = runBlocking { export.await() }
                println("Private share freshness: available-to-visible-ms=$elapsedMs strip-overlapped=${endedAt.get() > visibleAt} " +
                    "copies=${result.copies.size} failed=${result.failed}")
                assertTrue("The new image must become visible before metadata removal finishes", endedAt.get() > visibleAt)
                assertTrue("New media must not wait for metadata removal: $elapsedMs ms", elapsedMs < 1500)
                assertTrue("All copies verify: ${result.failed}", result.failed.isEmpty())
            } finally { files.close() }
        } } finally { config.waitForIdleTimeout = previousIdle }
    }
}
