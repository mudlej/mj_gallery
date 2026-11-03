package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import androidx.test.uiautomator.Direction
import java.io.File
import org.junit.Assert.*
import org.junit.Test

class MediaSelectionShareInstalledTest {
    @Test fun timelineSelectionRotationMixedSharingAndViewerSharing() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val ui = fixture.ui
            val context = ui.instrumentation.targetContext
            val resolver = context.contentResolver
            val sources = seed(fixture, video = true)
            try {
                ui.clickSelectableText("Timeline")
                item(fixture, sources[1], true)
                item(fixture, sources[0], false).longClick()
                ui.waitForText("1 selected")
                assertFalse(ui.device.hasObject(By.desc("Main destinations")))
                item(fixture, sources[1], true).click()
                ui.waitForText("2 selected")
                fixture.activity.recreate()
                ui.waitForText("2 selected")
                share(fixture, "Received 2 */* read-only", sources)
                ui.waitForText("2 selected")
                ui.device.pressBack()
                ui.waitForRootNavigation()
                assertFalse(ui.device.hasObject(By.text("2 selected")))
                item(fixture, sources[0], false).click()
                assertTrue(ui.device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                share(fixture, "Received 1 image/png read-only", listOf(sources[0]))
                assertTrue(ui.device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                ui.device.pressBack()
                ui.waitForRootNavigation()
            } finally {
                resolver.delete(sources[0], null, null)
                resolver.delete(sources[1], null, null)
            }
        }
    }

    @Test fun albumAndFolderSelectionClearBeforeBackAndTrackDeletedItems() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val ui = fixture.ui
            val sources = seed(fixture, video = false)
            val remaining = sources.toMutableSet()
            val resolver = ui.instrumentation.targetContext.contentResolver
            val name = requireNotNull(resolver.query(sources[0], arrayOf(MediaStore.MediaColumns.RELATIVE_PATH), null, null, null)).use {
                check(it.moveToFirst()); it.getString(0).trimEnd('/').substringAfterLast('/')
            }
            try {
                ui.clickSelectableText("Albums")
                seek(fixture, By.text(name)).click()
                item(fixture, sources[0], false).longClick()
                ui.waitForText("1 selected")
                share(fixture, "Received 1 image/png read-only", listOf(sources[0]))
                ui.device.pressBack()
                ui.waitForNonSelectableTitle(name)
                assertFalse(ui.device.hasObject(By.desc("Main destinations")))
                ui.device.pressBack()
                ui.waitForRootNavigation()
                ui.clickSelectableText("Folders")
                seek(fixture, By.descStartsWith("Folder Pictures,")).click()
                seek(fixture, By.descStartsWith("Folder $name,")).click()
                item(fixture, sources[0], false).longClick()
                item(fixture, sources[1], false).click()
                ui.waitForText("2 selected")
                assertEquals(1, resolver.delete(sources[0], null, null))
                remaining.remove(sources[0])
                ui.waitForText("1 selected")
                share(fixture, "Received 1 image/png read-only", listOf(sources[1]))
                ui.device.pressBack()
                ui.waitForNonSelectableTitle(name)
                ui.device.pressBack()
                ui.waitForNonSelectableTitle("Pictures")
                ui.device.pressBack()
                ui.waitForRootNavigation()
            } finally { remaining.forEach { resolver.delete(it, null, null) } }
        }
    }

    private fun share(fixture: InstalledShellScenarioFixture, receipt: String, selected: List<Uri>) {
        val ui = fixture.ui
        val button = requireNotNull(ui.device.wait(Until.findObject(By.desc("Share").enabled(true)), 5000))
        button.click()
        val unavailable = ui.waitForText("Without metadata — coming later")
        assertTrue("Metadata removal must remain disabled", generateSequence(unavailable) { it.parent }.take(5).any { !it.isEnabled })
        ui.waitForText("Original").click()
        var receiver = ui.device.wait(Until.findObject(By.text("Share test")), 3000)
        repeat(3) {
            if (receiver == null) {
                ui.device.swipe(ui.device.displayWidth / 2, ui.device.displayHeight * 4 / 5,
                    ui.device.displayWidth / 2, ui.device.displayHeight / 4, 24)
                receiver = ui.device.wait(Until.findObject(By.text("Share test")), 2000)
            }
        }
        if (receiver == null) { ui.device.dumpWindowHierarchy(System.out); error("Sharesheet target missing") }
        requireNotNull(receiver).click()
        val result = ui.device.wait(Until.findObject(By.textStartsWith("Received ")), 5000)
        if (result == null) { ui.device.dumpWindowHierarchy(System.out); error("Receiver could not read grants") }
        val report = result.text.lines()
        assertEquals(receipt, report.first())
        val streams = report.drop(1).map(Uri::parse)
        val expected = selected.map { uri ->
            val collection = if (ui.instrumentation.targetContext.contentResolver.getType(uri)?.startsWith("video/") == true)
                MediaStore.Video.Media.getContentUri(MediaStore.getVolumeName(uri))
            else MediaStore.Images.Media.getContentUri(MediaStore.getVolumeName(uri))
            ContentUris.withAppendedId(collection, ContentUris.parseId(uri))
        }.toSet()
        assertEquals("Share must not duplicate a stream", streams.size, streams.toSet().size)
        assertEquals("Share must grant exactly the selected media", expected, streams.toSet())
        ui.device.pressBack()
    }

    private fun item(fixture: InstalledShellScenarioFixture, uri: Uri, video: Boolean): androidx.test.uiautomator.UiObject2 {
        val ui = fixture.ui
        val name = requireNotNull(ui.instrumentation.targetContext.contentResolver.query(uri,
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)).use { check(it.moveToFirst()); it.getString(0) }
        val node = seek(fixture, By.descContains(name))
        ui.device.waitForIdle()
        val settled = ui.device.findObject(By.descContains(name)) ?: node
        return ui.clickableAncestor(settled) ?: error("Media item has no click action")
    }

    private fun seek(fixture: InstalledShellScenarioFixture, selector: androidx.test.uiautomator.BySelector): androidx.test.uiautomator.UiObject2 {
        val ui = fixture.ui
        ui.device.wait(Until.findObject(selector), 3000)?.let { return it }
        for (direction in listOf(Direction.UP, Direction.DOWN)) repeat(12) {
            ui.largestScrollable()?.scroll(direction, .8f)
            ui.device.wait(Until.findObject(selector), 300)?.let { return it }
        }
        ui.device.dumpWindowHierarchy(System.out)
        error("Fixture item was not reachable: $selector")
    }

    private fun seed(fixture: InstalledShellScenarioFixture, video: Boolean): List<Uri> {
        val ui = fixture.ui
        val context = ui.instrumentation.targetContext
        if (Build.VERSION.SDK_INT >= 33) {
            ui.automation.grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_IMAGES)
            ui.automation.grantRuntimePermission(context.packageName, Manifest.permission.READ_MEDIA_VIDEO)
        } else ui.automation.grantRuntimePermission(context.packageName, Manifest.permission.READ_EXTERNAL_STORAGE)
        fixture.activity.onActivity { it.libraryCoordinator.requestRefresh(com.mudlej.mjgallery.library.RefreshTrigger.PERMISSION_RESULT) }
        val token = "Select${System.nanoTime()}"
        val resolver = context.contentResolver
        val sources = mutableListOf<Uri>()
        try {
            repeat(2) { i ->
                val isVideo = video && i == 1
                val uri = requireNotNull(resolver.insert(if (isVideo) MediaStore.Video.Media.getContentUri("external_primary")
                    else MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "$token-$i.${if (isVideo) "mp4" else "png"}")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/$token/")
                    put(MediaStore.MediaColumns.MIME_TYPE, if (isVideo) "video/mp4" else "image/png")
                    put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis() + 86_400_000 + i * 60_000)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }))
                sources += uri
                if (isVideo) {
                    val file = File(context.cacheDir, "$token.mp4")
                    try {
                        createViewerTestVideo(file)
                        resolver.openOutputStream(uri).use { output -> file.inputStream().use { it.copyTo(requireNotNull(output)) } }
                    } finally { file.delete() }
                } else {
                    val bitmap = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
                    bitmap.eraseColor(0xff2979cc.toInt())
                    try { resolver.openOutputStream(uri).use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, requireNotNull(it))) } }
                    finally { bitmap.recycle() }
                }
                check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
            }
            return sources
        } catch (failure: Throwable) { sources.forEach { resolver.delete(it, null, null) }; throw failure }
    }
}
