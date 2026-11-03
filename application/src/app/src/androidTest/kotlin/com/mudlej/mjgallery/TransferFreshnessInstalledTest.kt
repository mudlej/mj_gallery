package com.mudlej.mjgallery

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.library.TransferPhase
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class TransferFreshnessInstalledTest {
    @Test fun publishedImageAppearsWhileLargeCopyIsRunning() {
        val config = Configurator.getInstance()
        val previousIdle = config.waitForIdleTimeout
        config.waitForIdleTimeout = 0
        try { InstalledShellScenarioFixture.launch().use { fixture ->
            val files = TransferTestFiles(fixture)
            val ui = fixture.ui
            try {
                val name = "${files.token}-large.png"
                val image = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
                val header = try { ByteArrayOutputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it); it.toByteArray() } }
                    finally { image.recycle() }
                files.seedBytes(files.sourcePath, name, "image/png") { output ->
                    output.write(header)
                    val block = ByteArray(1024 * 1024)
                    repeat(192) { output.write(block) }
                }
                ui.clickSelectableText("Timeline")
                val tile = requireNotNull(ui.device.wait(Until.findObject(By.descContains(name)), 8000))
                (ui.clickableAncestor(tile) ?: tile).longClick()
                ui.waitForText("1 selected")
                requireNotNull(ui.device.wait(Until.findObject(By.desc("More options")), 3000)).click()
                ui.waitForText("Copy").click()
                assertTrue(ui.device.wait(Until.hasObject(By.res("transfer-bar")), 5000))
                ui.clickSelectableText("Folders")
                requireNotNull(ui.device.wait(Until.findObject(By.descStartsWith("Folder Pictures,")), 5000)).click()
                ui.nameNewTransferFolder(files.destinationName)
                ui.waitForText("Create").click()
                requireNotNull(ui.device.wait(Until.findObject(By.res("transfer-submit").enabled(true)), 3000)).click()
                val transfers = (ui.instrumentation.targetContext.applicationContext as MjGalleryApplication).transfers
                runBlocking { withTimeout(5000) { transfers.observe().first { it?.phase == TransferPhase.RUNNING } } }
                ui.device.pressBack()
                ui.device.pressBack()
                ui.clickSelectableText("Timeline")
                val during = runBlocking { transfers.observe().first() }
                assertTrue("The measurement must overlap a running copy: ${during?.phase} ${during?.items?.map { it.failure }}", during?.running == true)
                val newName = "${files.token}-new.png"
                files.seed(files.sourcePath, newName, 0xffcc7929.toInt())
                val availableAt = SystemClock.elapsedRealtimeNanos()
                assertTrue(ui.device.wait(Until.hasObject(By.descContains(newName)), 1500))
                val elapsedMs = (SystemClock.elapsedRealtimeNanos() - availableAt) / 1_000_000.0
                assertTrue("The new image must become visible before the copy finishes",
                    runBlocking { transfers.observe().first()?.running } == true)
                println("Transfer freshness: available-to-visible-ms=$elapsedMs")
                assertTrue("New media must not wait for the large transfer: $elapsedMs ms", elapsedMs < 1500)
                assertTrue(ui.device.wait(Until.gone(By.res("transfer-bar")), 60000))
                assertEquals(1, files.rows(files.destinationPath).size)
            } finally { files.close() }
        } } finally { config.waitForIdleTimeout = previousIdle }
    }
}
