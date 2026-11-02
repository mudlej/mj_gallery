package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import com.mudlej.mjgallery.design.R as DesignR
import com.mudlej.mjgallery.feature.browse.R as BrowseR
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledFoldersFlowTest {
    @get:org.junit.Rule
    val mediaManagement = com.mudlej.mjgallery.MediaManagementGrantRule()

    @Test fun nestedFoldersRecreateRestoreParentsAndReceiveNewImages() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val device = UiDevice.getInstance(instrumentation)
        val idle = Configurator.getInstance().waitForIdleTimeout
        Configurator.getInstance().waitForIdleTimeout = 0
        instrumentation.uiAutomation.grantRuntimePermission(context.packageName,
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
        val token = System.nanoTime()
        val parent = "MJFolders$token"
        val path = "Pictures/$parent/A/B/C/D/E/"
        val uris = mutableListOf<Uri>()
        val timings = mutableListOf<String>()
        fun image(relativePath: String, name: String): Uri {
            val uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Images.Media.DATE_TAKEN, System.currentTimeMillis())
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
            uris += uri
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(0xff336699.toInt())
                context.contentResolver.openOutputStream(uri, "w").use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(it))) }
            } finally { bitmap.recycle() }
            return uri
        }
        fun publish(uri: Uri) { assertEquals(1, context.contentResolver.update(uri,
            ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)) }
        fun waitFor(selector: BySelector): UiObject2 {
            val end = SystemClock.uptimeMillis() + 5_000
            do {
                instrumentation.uiAutomation.clearCache()
                device.findObject(selector)?.let { return it }
                SystemClock.sleep(16)
            } while (SystemClock.uptimeMillis() < end)
            error("Folder UI did not reach $selector")
        }
        fun open(name: String) { waitFor(By.descStartsWith("Folder $name,")).click() }
        fun settledBounds(selector: BySelector): android.graphics.Rect {
            var last = waitFor(selector).visibleBounds
            while (true) {
                SystemClock.sleep(100)
                val next = waitFor(selector).visibleBounds
                if (next == last) return next
                last = next
            }
        }
        try {
            publish(image(path, "leaf-$token.png"))
            publish(image("Pictures/$parent/", "direct-$token.png"))
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                waitFor(By.text(context.getString(DesignR.string.design_nav_folders))).click()
                open("Pictures")
                open(parent)
                waitFor(By.descContains("direct-$token.png"))
                assertFalse(device.hasObject(By.descContains("leaf-$token.png")))
                val parentBounds = settledBounds(By.descStartsWith("Folder A,"))
                waitFor(By.descStartsWith("Folder A,")).click()
                for (name in listOf("B", "C", "D", "E")) open(name)
                waitFor(By.descContains("leaf-$token.png"))
                assertFalse(device.hasObject(By.text(context.getString(DesignR.string.design_nav_timeline))))
                scenario.recreate()
                waitFor(By.descContains("leaf-$token.png"))
                repeat(3) { index ->
                    val name = "fresh-$token-$index.png"
                    val uri = image(path, name)
                    val start = SystemClock.elapsedRealtimeNanos()
                    publish(uri)
                    waitFor(By.descContains(name))
                    timings += "nested iteration=$index visibleMs=${(SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0}"
                }
                repeat(5) {
                    waitFor(By.desc(context.getString(BrowseR.string.browse_folder_back))).click()
                    val expected = listOf("D", "C", "B", "A", parent)[it]
                    waitFor(By.text(expected))
                }
                assertEquals(parentBounds, settledBounds(By.descStartsWith("Folder A,")))
                val newFolder = "New$token"
                val newUri = image("Pictures/$parent/$newFolder/", "new-folder-$token.png")
                val start = SystemClock.elapsedRealtimeNanos()
                publish(newUri)
                waitFor(By.descStartsWith("Folder $newFolder,"))
                timings += "new-folder visibleMs=${(SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0}"
                waitFor(By.descContains("Folder A, 4 items"))
                open(newFolder)
                waitFor(By.descContains("new-folder-$token.png"))
                assertEquals(1, context.contentResolver.delete(newUri, null, null))
                uris.remove(newUri)
                waitFor(By.descStartsWith("Folder A,"))
                instrumentation.uiAutomation.clearCache()
                assertFalse(device.hasObject(By.descStartsWith("Folder $newFolder,")))
                waitFor(By.desc(context.getString(BrowseR.string.browse_folder_back))).click()
                waitFor(By.descStartsWith("Folder $parent,"))
                waitFor(By.desc(context.getString(BrowseR.string.browse_folder_back))).click()
                waitFor(By.text(context.getString(DesignR.string.design_nav_timeline)))
            }
        } finally {
            uris.forEach { context.contentResolver.delete(it, null, null) }
            Configurator.getInstance().waitForIdleTimeout = idle
            InstrumentationRegistry.getArguments().getString("additionalTestOutputDir")?.let {
                File(it, "folders-installed-latency.txt").writeText(timings.joinToString("\n"))
                device.takeScreenshot(File(it, "folders-installed-emulator-5564.png"))
            }
        }
    }
}
