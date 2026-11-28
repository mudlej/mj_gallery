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
import kotlinx.coroutines.runBlocking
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

    @Test fun withoutMetadataSharesVerifiedCopiesUnderNeutralNames() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val ui = fixture.ui
            val resolver = ui.instrumentation.targetContext.contentResolver
            val sources = seed(fixture, video = true, exif = true)
            runBlocking { fixture.activity.preferenceStore().updateCleanSharedVideos(true).onLeft { error("$it") } }
            try {
                ui.clickSelectableText("Timeline")
                item(fixture, sources[1], true)
                item(fixture, sources[0], false).longClick()
                ui.waitForText("1 selected")
                item(fixture, sources[1], true).click()
                ui.waitForText("2 selected")
                requireNotNull(ui.device.wait(Until.findObject(By.desc("Share").enabled(true)), 5000)).click()
                ui.waitForText("Without metadata").click()
                val report = receive(fixture)
                assertEquals("Received 2 */* read-only", report.first())
                val streams = report.filter { it.startsWith("content://") }.map(Uri::parse)
                assertEquals(2, streams.size)
                assertTrue("Copies must come from the private provider: $streams", streams.all { it.authority?.endsWith(".privateshare") == true })
                val meta = report.filter { it.startsWith("meta: ") }
                assertEquals(2, meta.size)
                meta.forEach { line ->
                    assertTrue("Neutral name and no metadata: $line",
                        line.matches(Regex("meta: MJ_[a-z0-9]{8}\\.(jpg|mp4) location=false date=false camera=false")))
                }
                ui.device.pressBack()
                streams.forEach { uri ->
                    assertThrows(java.io.FileNotFoundException::class.java) { resolver.openFileDescriptor(uri, "w")?.close() }
                    assertThrows(java.io.FileNotFoundException::class.java) { resolver.openFileDescriptor(uri, "rw")?.close() }
                }
                ui.waitForText("2 selected")
            } finally { sources.forEach { resolver.delete(it, null, null) } }
        }
    }

    @Test fun withVideoCleaningOffVideosGoAsOriginals() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val ui = fixture.ui
            val resolver = ui.instrumentation.targetContext.contentResolver
            val sources = seed(fixture, video = true, exif = true)
            try {
                ui.clickSelectableText("Timeline")
                item(fixture, sources[1], true).longClick()
                ui.waitForText("1 selected")
                shareButton(fixture).click()
                val alone = receive(fixture)
                assertEquals("Received 1 video/mp4 read-only", alone.first())
                assertEquals(MediaStore.AUTHORITY, alone.filter { it.startsWith("content://") }.map(Uri::parse).single().authority)
                ui.device.pressBack()
                ui.waitForText("1 selected")
                item(fixture, sources[0], false).click()
                ui.waitForText("2 selected")
                shareButton(fixture).click()
                assertTrue(ui.device.wait(Until.hasObject(By.textContains("Videos keep their metadata; change this in Settings.")), 5000))
                ui.waitForText("Without metadata").click()
                val mixed = receive(fixture)
                assertEquals("Received 2 */* read-only", mixed.first())
                val authorities = mixed.filter { it.startsWith("content://") }.map { Uri.parse(it).authority }
                assertEquals(2, authorities.size)
                assertEquals(1, authorities.count { it == MediaStore.AUTHORITY })
                assertEquals(1, authorities.count { it?.endsWith(".privateshare") == true })
                ui.device.pressBack()
                ui.waitForText("2 selected")
            } finally { sources.forEach { resolver.delete(it, null, null) } }
        }
    }

    @Test fun rememberedWithoutMetadataSharesCopiesAndAsksForAFormatItCannotClean() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val ui = fixture.ui
            val resolver = ui.instrumentation.targetContext.contentResolver
            val sources = seed(fixture, video = false, exif = true) + bitmapFile(fixture)
            try {
                ui.clickSelectableText("Timeline")
                item(fixture, sources[0], false).longClick()
                ui.waitForText("1 selected")
                shareButton(fixture).click()
                ui.waitForText("Remember my choice").click()
                ui.waitForText("Without metadata").click()
                assertPrivate(receive(fixture), 1)
                ui.device.pressBack()
                ui.waitForText("1 selected")
                shareButton(fixture).click()
                assertPrivate(receive(fixture), 1)
                ui.device.pressBack()
                ui.waitForText("1 selected")
                ui.device.pressBack()
                ui.waitForRootNavigation()

                item(fixture, sources[2], false).longClick()
                ui.waitForText("1 selected")
                shareButton(fixture).click()
                ui.waitForText("Metadata can’t be removed from 1 item because of its file format. " +
                    "Original files can include location, date and camera details.")
                assertFalse(requireNotNull(ui.waitForText("Without metadata").parent).isEnabled)
                assertFalse(ui.device.hasObject(By.text("Remember my choice")))
                ui.waitForText("Original").click()
                val report = receive(fixture)
                assertTrue(report.first(), report.first().matches(Regex("Received 1 image/(x-ms-)?bmp read-only")))
                assertTrue(report.filter { it.startsWith("content://") }.map(Uri::parse).single().authority == MediaStore.AUTHORITY)
                ui.device.pressBack()
                ui.waitForText("1 selected")
            } finally { sources.forEach { resolver.delete(it, null, null) } }
        }
    }

    private fun shareButton(fixture: InstalledShellScenarioFixture) =
        requireNotNull(fixture.ui.device.wait(Until.findObject(By.desc("Share").enabled(true)), 5000))

    private fun assertPrivate(report: List<String>, count: Int) {
        val streams = report.filter { it.startsWith("content://") }.map(Uri::parse)
        assertEquals(count, streams.size)
        assertTrue("Copies must come from the private provider: $streams", streams.all { it.authority?.endsWith(".privateshare") == true })
    }

    private fun bitmapFile(fixture: InstalledShellScenarioFixture): Uri {
        val resolver = fixture.ui.instrumentation.targetContext.contentResolver
        val uri = requireNotNull(resolver.insert(MediaStore.Images.Media.getContentUri("external_primary"), ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "Bmp${System.nanoTime()}.bmp")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/Bmp${System.nanoTime()}/")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/bmp")
            put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis() + 2 * 86_400_000)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }))
        try {
            val side = 16
            val row = side * 3
            val pixels = row * side
            val bytes = java.nio.ByteBuffer.allocate(54 + pixels).order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .put('B'.code.toByte()).put('M'.code.toByte()).putInt(54 + pixels).putInt(0).putInt(54)
                .putInt(40).putInt(side).putInt(side).putShort(1).putShort(24).putInt(0).putInt(pixels)
                .putInt(2835).putInt(2835).putInt(0).putInt(0)
            repeat(side * side) { bytes.put(0xcc.toByte()).put(0x79).put(0x29) }
            resolver.openOutputStream(uri).use { requireNotNull(it).write(bytes.array()) }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
            return uri
        } catch (failure: Throwable) { resolver.delete(uri, null, null); throw failure }
    }

    private fun receive(fixture: InstalledShellScenarioFixture): List<String> {
        val ui = fixture.ui
        var receiver = ui.device.wait(Until.findObject(By.text("Share test")), 15000)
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
        return result.text.lines()
    }

    private fun share(fixture: InstalledShellScenarioFixture, receipt: String, selected: List<Uri>) {
        val ui = fixture.ui
        val button = requireNotNull(ui.device.wait(Until.findObject(By.desc("Share").enabled(true)), 5000))
        button.click()
        ui.waitForText("Without metadata")
        ui.waitForText("Original").click()
        val report = receive(fixture)
        assertEquals(receipt, report.first())
        val streams = report.drop(1).filter { it.startsWith("content://") }.map(Uri::parse)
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

    private fun seed(fixture: InstalledShellScenarioFixture, video: Boolean, exif: Boolean = false): List<Uri> {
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
                    put(MediaStore.MediaColumns.DISPLAY_NAME, "$token-$i.${if (isVideo) "mp4" else if (exif) "jpg" else "png"}")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/$token/")
                    put(MediaStore.MediaColumns.MIME_TYPE, if (isVideo) "video/mp4" else if (exif) "image/jpeg" else "image/png")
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
                } else if (exif) {
                    val file = File(context.cacheDir, "$token.jpg")
                    try {
                        val bitmap = Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).apply { eraseColor(0xff2979cc.toInt()) }
                        try { file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it)) } } finally { bitmap.recycle() }
                        android.media.ExifInterface(file.path).apply {
                            setAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE, "37/1,25/1,0/1")
                            setAttribute(android.media.ExifInterface.TAG_GPS_LATITUDE_REF, "N")
                            setAttribute(android.media.ExifInterface.TAG_GPS_LONGITUDE, "122/1,5/1,0/1")
                            setAttribute(android.media.ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
                            setAttribute(android.media.ExifInterface.TAG_DATETIME_ORIGINAL, "2026:11:03 10:11:12")
                            setAttribute(android.media.ExifInterface.TAG_MAKE, "MJ Camera")
                            saveAttributes()
                        }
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
