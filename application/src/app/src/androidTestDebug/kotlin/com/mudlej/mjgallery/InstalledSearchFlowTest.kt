package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiObject2
import androidx.test.uiautomator.Until
import com.mudlej.mjgallery.design.R as DesignR
import com.mudlej.mjgallery.feature.browse.R as BrowseR
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class InstalledSearchFlowTest {
    @get:org.junit.Rule
    val mediaManagement = MediaManagementGrantRule()

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val device = UiDevice.getInstance(instrumentation)

    @Test
    fun searchFindsTheItemItsAlbumAndFolderOpensThemAndRestores() {
        grantImageAccess()
        val token = System.nanoTime().toString().takeLast(9)
        val album = "Srch$token"
        val path = "Pictures/$album/"
        val names = listOf("srch$token-a.png", "srch$token-b.png")
        val uris = names.mapIndexed { index, name -> insertImage(path, name, if (index == 0) 0xff336699.toInt() else 0xffaa6633.toInt()) }
        val query = "rch$token"
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                val timeline = context.getString(DesignR.string.design_nav_timeline)
                tap(By.text(timeline), "Timeline root")
                openSearch("Timeline search action")
                await(By.res("library-search"), "search field").text = query
                inResults(By.descContains(names[0]), "the matching tile")
                inResults(By.descStartsWith("Album $album, "), "the matching album")
                inResults(By.descStartsWith("Folder $album"), "the matching folder")

                tapInResults(By.descStartsWith("Album $album, "), "the album row")
                assertTrue("The album did not open over search", device.wait(Until.gone(By.res("library-search")), DEADLINE))
                await(By.descContains(names[1]), "album content")
                device.pressBack()
                await(By.res("library-search"), "search after the album")
                assertEquals(query, device.findObject(By.res("library-search")).text)
                inResults(By.descStartsWith("Album $album, "), "the album row after returning")
                inResults(By.descContains(names[0]), "the tile after returning")

                tapInResults(By.descContains(names[0]), "the tile")
                await(By.res("media-viewer"), "viewer")
                await(By.textContains(" of 2"), "viewer position over the two results")
                device.pressBack()
                assertTrue("The viewer did not close", device.wait(Until.gone(By.res("media-viewer")), DEADLINE))
                inResults(By.descContains(names[0]), "the opened tile after the viewer")

                scenario.recreate()
                await(By.res("library-search"), "search after recreation")
                assertEquals(query, device.findObject(By.res("library-search")).text)
                inResults(By.descContains(names[0]), "results after recreation")

                leaveSearch()
                await(By.text(timeline), "Timeline root after Back")
                await(By.desc(context.getString(BrowseR.string.browse_search)), "Timeline search action after Back")

                for (root in listOf(DesignR.string.design_nav_albums, DesignR.string.design_nav_folders)) {
                    val label = context.getString(root)
                    tap(By.text(label), "$label root")
                    awaitSelected(label)
                    device.waitForIdle()
                    openSearch("$label search action")
                    leaveSearch()
                    awaitSelected(label)
                }
            }
        } finally {
            uris.forEach { context.contentResolver.delete(it, null, null) }
        }
    }

    private fun await(selector: BySelector, what: String): UiObject2 =
        device.wait(Until.findObject(selector), DEADLINE) ?: run {
            device.dumpWindowHierarchy(System.out)
            throw AssertionError("$what was not shown")
        }

    private fun awaitSelected(label: String) {
        val deadline = android.os.SystemClock.uptimeMillis() + DEADLINE
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            try {
                if (device.findObjects(By.text(label)).any { node ->
                        generateSequence(node) { it.parent }.any { it.isSelected || it.isChecked } }) return
            } catch (_: androidx.test.uiautomator.StaleObjectException) { }
            android.os.SystemClock.sleep(100)
        }
        throw AssertionError("$label root was not selected")
    }

    private fun openSearch(what: String) {
        repeat(3) {
            tap(By.desc(context.getString(BrowseR.string.browse_search)), what)
            if (device.wait(Until.hasObject(By.res("library-search")), 3_000)) return
        }
        device.dumpWindowHierarchy(System.out)
        throw AssertionError("$what did not open search")
    }

    private fun tap(selector: BySelector, what: String) {
        repeat(5) {
            try {
                await(selector, what).click()
                return
            } catch (_: androidx.test.uiautomator.StaleObjectException) {
                device.waitForIdle()
            }
        }
        throw AssertionError("$what kept changing under the tap")
    }

    private fun leaveSearch() {
        repeat(2) {
            device.pressBack()
            if (device.wait(Until.gone(By.res("library-search")), 3_000)) return
        }
        throw AssertionError("Back did not leave search")
    }

    private fun tapInResults(selector: BySelector, what: String) {
        repeat(5) {
            try {
                inResults(selector, what).click()
                return
            } catch (_: androidx.test.uiautomator.StaleObjectException) {
                device.waitForIdle()
            }
        }
        throw AssertionError("$what kept changing under the tap")
    }

    private fun inResults(selector: BySelector, what: String): UiObject2 {
        val deadline = android.os.SystemClock.uptimeMillis() + DEADLINE
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            try {
                device.findObject(By.res("search-results"))?.findObject(selector)?.let { return it }
            } catch (_: androidx.test.uiautomator.StaleObjectException) { }
            android.os.SystemClock.sleep(50)
        }
        device.dumpWindowHierarchy(System.out)
        throw AssertionError("$what was not in the search results")
    }

    private fun insertImage(path: String, name: String, color: Int): Uri {
        val uri = requireNotNull(context.contentResolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY),
            ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, name)
                put(MediaStore.Images.Media.MIME_TYPE, "image/png")
                put(MediaStore.Images.Media.RELATIVE_PATH, path)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
        try {
            context.contentResolver.openOutputStream(uri, "w").use { stream ->
                val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(color)
                    check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(stream)))
                } finally {
                    bitmap.recycle()
                }
            }
            context.contentResolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (failure: Throwable) {
            context.contentResolver.delete(uri, null, null)
            throw failure
        }
    }

    private fun grantImageAccess() {
        val permission = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, permission)
        }
    }

    private companion object {
        const val DEADLINE = 10_000L
    }
}
