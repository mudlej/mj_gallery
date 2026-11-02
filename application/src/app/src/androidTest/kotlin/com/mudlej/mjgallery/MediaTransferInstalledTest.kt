package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until
import java.security.MessageDigest
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import com.mudlej.mjgallery.library.TransferPhase
import org.junit.Assert.*
import org.junit.Test

class MediaTransferInstalledTest {
    @Test fun videoMovesBetweenAlbumsAndFoldersOutsideMediaRoots() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val files = Files(fixture)
            val clip = File(fixture.ui.instrumentation.targetContext.cacheDir, "${files.token}.mp4")
            try {
                createViewerTestVideo(clip)
                val name = "${files.token}.mp4"
                val downloads = "Download/${files.destinationName}/"
                val archiveName = "${files.token}Archive"
                val documents = "Documents/$archiveName/"
                val customName = "${files.token}Custom"
                val custom = "MJTransfers/$customName/"
                val customSeed = files.seedBytes(files.sourcePath, "${files.token}-custom-seed.mp4", "video/mp4") { output ->
                    clip.inputStream().use { it.copyTo(output) }
                }
                files.externalCopy(customSeed, "${files.token}-custom.mp4", custom)
                files.seed(files.sourcePath, "${files.token}-keep.png", 0xff223344.toInt())
                files.seed(downloads, "${files.token}-download.png", 0xff445566.toInt())
                files.seed(documents, "${files.token}-document.png", 0xff667788.toInt())
                val seed = files.seedBytes(files.sourcePath, "${files.token}-seed.mp4", "video/mp4") { output ->
                    clip.inputStream().use { it.copyTo(output) }
                }
                val source = files.externalCopy(seed, name)
                val original = files.hash(source)
                fixture.ui.clickSelectableText("Albums")
                fixture.ui.waitForText(files.sourceName).click()
                tile(fixture, name).longClick()
                fixture.ui.waitForText("1 selected")
                action(fixture, "Move")
                fixture.ui.device.pressBack()
                fixture.ui.clickSelectableText("Folders")
                seekFolder(fixture, "Download").click()
                seekFolder(fixture, files.destinationName).click()
                awaitSubmit(fixture, enabled = true)
                fixture.ui.shell("screencap -p /data/local/tmp/mj-unrestricted-move-enabled.png")
                submit(fixture)
                assertEquals(source, files.awaitRows(downloads, 2).single { it.name == name }.uri)
                assertTrue(fixture.ui.device.wait(Until.gone(By.res("transfer-bar")), 8000))
                assertEquals(original, files.hash(source))

                tile(fixture, name).longClick()
                fixture.ui.waitForText("1 selected")
                action(fixture, "Move")
                fixture.ui.device.pressBack()
                fixture.ui.waitForText("Download")
                fixture.ui.device.pressBack()
                fixture.ui.clickSelectableText("Albums")
                fixture.ui.waitForText(archiveName).click()
                submit(fixture)
                assertEquals(source, files.awaitRows(documents, 2).single { it.name == name }.uri)
                assertTrue(fixture.ui.device.wait(Until.gone(By.res("transfer-bar")), 8000))
                tile(fixture, name).longClick()
                fixture.ui.waitForText("1 selected")
                action(fixture, "Move")
                fixture.ui.device.pressBack()
                seekAlbum(fixture, customName).click()
                submit(fixture)
                assertEquals(source, files.awaitRows(custom, 2).single { it.name == name }.uri)
                assertTrue(fixture.ui.device.wait(Until.gone(By.res("transfer-bar")), 8000))
                tile(fixture, name).longClick()
                fixture.ui.waitForText("1 selected")
                action(fixture, "Move")
                fixture.ui.device.pressBack()
                seekAlbum(fixture, files.sourceName).click()
                submit(fixture)
                assertEquals(source, files.awaitRows(files.sourcePath, 2).single { it.name == name }.uri)
                assertTrue(fixture.ui.device.wait(Until.gone(By.res("transfer-bar")), 8000))
                assertEquals(original, files.hash(source))
                assertEquals(1, files.rows(downloads).size)
                assertEquals(1, files.rows(documents).size)
                assertEquals(1, files.rows(custom).size)
            } finally { files.close(); clip.delete() }
        }
    }
    @Test fun arabicNewFolderAndLargeTextKeepTheDestinationActionReachable() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val files = Files(fixture)
            try {
                val name = "${files.token}.png"
                files.seed(files.sourcePath, name, 0xff2979cc.toInt())
                fixture.shell.selectLanguage(ARABIC_CONTROL)
                fixture.ui.putSetting("system", "font_scale", "1.5")
                fixture.activity.awaitResumed()
                selectAfterConfiguration(fixture, name)
                fixture.ui.waitForText("تم تحديد عنصر واحد")
                action(fixture, "نسخ")
                assertTrue(fixture.ui.device.wait(Until.hasObject(By.res("transfer-bar")), 5000))
                fixture.ui.clickSelectableText("المجلدات")
                requireNotNull(fixture.ui.device.wait(Until.findObject(By.descContains("Pictures")), 5000)).click()
                fixture.ui.waitForText("مجلد جديد").click()
                requireNotNull(fixture.ui.device.wait(Until.findObject(By.res("transfer-folder-name")), 3000)).text = files.destinationName
                fixture.ui.waitForText("إنشاء").click()
                awaitSubmit(fixture, enabled = true)
                fixture.ui.waitForText("نسخ هنا")
                fixture.ui.shell("screencap -p /data/local/tmp/mj-transfer-ar-large.png")
                submit(fixture)
                assertEquals(1, files.awaitRows(files.destinationPath, 1).size)
                assertTrue(fixture.ui.device.wait(Until.gone(By.res("transfer-bar")), 8000))
            } finally { files.close() }
        }
    }
    @Test fun moveBetweenMountedVolumesVerifiesCopyBeforeRemovingOriginal() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val context = fixture.ui.instrumentation.targetContext
            val volume = MediaStore.getExternalVolumeNames(context).firstOrNull { it != MediaStore.VOLUME_EXTERNAL_PRIMARY }
            org.junit.Assume.assumeNotNull(volume)
            val files = Files(fixture)
            try {
                val targetPath = "Download/${files.destinationName}/"
                val name = "${files.token}.png"
                val source = files.seed(files.sourcePath, name, 0xff2979cc.toInt())
                val digest = files.hash(source)
                fixture.ui.clickSelectableText("Timeline")
                tile(fixture, name).longClick()
                fixture.ui.waitForText("1 selected")
                action(fixture, "Move")
                files.seed(targetPath, "${files.token}-existing.png", 0xffcc7929.toInt(), volume!!)
                fixture.ui.clickSelectableText("Albums")
                fixture.ui.waitForText(files.destinationName).click()
                submit(fixture)
                val copied = files.awaitRows(targetPath, 2, volume!!).single { it.name == name }
                assertEquals(volume, MediaStore.getVolumeName(copied.uri))
                assertEquals(digest, files.hash(copied.uri))
                assertTrue(fixture.ui.device.wait(Until.gone(By.res("transfer-bar")), 10000))
                assertTrue(files.rows(files.sourcePath).isEmpty())
            } finally { files.close() }
        }
    }
    @Test fun copiesGifAndVideoWithoutChangingTheirBytes() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val files = Files(fixture)
            val clip = File(fixture.ui.instrumentation.targetContext.cacheDir, "${files.token}.mp4")
            try {
                createViewerTestVideo(clip)
                val gifName = "${files.token}.gif"
                val videoName = "${files.token}.mp4"
                val gif = files.seedBytes(files.sourcePath, gifName, "image/gif") { it.write(createViewerTestGif(true)) }
                val video = files.seedBytes(files.sourcePath, videoName, "video/mp4") { output -> clip.inputStream().use { it.copyTo(output) } }
                val hashes = mapOf(gifName to files.hash(gif), videoName to files.hash(video))
                fixture.ui.clickSelectableText("Albums")
                fixture.ui.waitForText(files.sourceName).click()
                tile(fixture, gifName).longClick()
                fixture.ui.waitForText("1 selected")
                tile(fixture, videoName).click()
                fixture.ui.waitForText("2 selected")
                action(fixture, "Copy")
                choosePictures(fixture)
                fixture.ui.waitForText("New folder").click()
                fixture.ui.device.wait(Until.findObject(By.res("transfer-folder-name")), 3000)!!.text = files.destinationName
                fixture.ui.waitForText("Create").click()
                submit(fixture)
                val copied = files.awaitRows(files.destinationPath, 2)
                copied.forEach { assertEquals(hashes.getValue(it.name), files.hash(it.uri)) }
                assertTrue(fixture.ui.device.wait(Until.gone(By.res("transfer-bar")), 8000))
            } finally { files.close(); clip.delete() }
        }
    }
    @Test fun copyToNewFolderSurvivesRotationAndKeepsOriginalBytes() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val files = Files(fixture)
            try {
                val source = files.seed(files.sourcePath, "${files.token}.png", 0xff2979cc.toInt())
                val original = files.hash(source)
                fixture.ui.clickSelectableText("Timeline")
                tile(fixture, "${files.token}.png").longClick()
                fixture.ui.waitForText("1 selected")
                action(fixture, "Copy")
                choosePictures(fixture)
                fixture.ui.waitForText("New folder").click()
                fixture.ui.device.wait(Until.findObject(By.res("transfer-folder-name")), 3000)!!.text = files.destinationName
                fixture.ui.waitForText("Create").click()
                fixture.activity.recreate()
                awaitSubmit(fixture, enabled = true)
                fixture.ui.shell("screencap -p /data/local/tmp/mj-transfer-choosing.png")
                assertTrue(files.rows(files.destinationPath).isEmpty())
                submit(fixture)
                val output = files.awaitRows(files.destinationPath, 1).single()
                assertNotEquals(source, output.uri)
                assertEquals(original, files.hash(output.uri))
                assertEquals(original, files.hash(source))
                assertTrue(fixture.ui.device.wait(Until.gone(By.res("transfer-bar")), 8000))
                assertFalse(fixture.ui.device.hasObject(By.text("1 selected")))
                fixture.ui.shell("screencap -p /data/local/tmp/mj-transfer-complete.png")
            } finally { files.close() }
        }
    }

    @Test fun viewerMoveKeepsBothNamesAndRetainsSourceIdentity() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val files = Files(fixture)
            try {
                val name = "${files.token}-collision.png"
                val source = files.seed(files.sourcePath, name, 0xff2979cc.toInt())
                val existing = files.seed(files.destinationPath, name, 0xffcc7929.toInt())
                val before = files.hash(source)
                val existingBefore = files.hash(existing)
                fixture.ui.clickSelectableText("Albums")
                fixture.ui.waitForText(files.sourceName).click()
                tile(fixture, name).click()
                assertTrue(fixture.ui.device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                action(fixture, "Move")
                assertTrue(fixture.ui.device.hasObject(By.res("media-viewer")))
                awaitSubmit(fixture, enabled = false)
                fixture.ui.device.pressBack()
                fixture.ui.waitForText(files.sourceName)
                choosePictures(fixture)
                seekFolder(fixture, files.destinationName).click()
                submit(fixture)
                val rows = files.awaitRows(files.destinationPath, 2)
                assertEquals(setOf(name, "${files.token}-collision (1).png"), rows.map { it.name }.toSet())
                assertTrue(rows.any { it.uri == source })
                assertEquals(before, files.hash(source))
                assertEquals(existingBefore, files.hash(existing))
                assertTrue(files.rows(files.sourcePath).isEmpty())
                assertTrue(fixture.ui.device.wait(Until.gone(By.res("transfer-bar")), 8000))
            } finally { files.close() }
        }
    }

    @Test fun batchCopyToExistingAlbumAndSameFolderNumbering() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val files = Files(fixture)
            try {
                val name = "${files.token}-a.png"
                files.seed(files.sourcePath, name, 0xff2979cc.toInt())
                files.seed(files.sourcePath, "${files.token}-b.png", 0xffcc7929.toInt())
                files.seed(files.destinationPath, "${files.token}-existing.png", 0xff00cc00.toInt())
                fixture.ui.clickSelectableText("Albums")
                fixture.ui.waitForText(files.sourceName).click()
                tile(fixture, name).longClick()
                fixture.ui.waitForText("1 selected")
                tile(fixture, "${files.token}-b.png").click()
                fixture.ui.waitForText("2 selected")
                action(fixture, "Copy")
                awaitSubmit(fixture, enabled = true)
                assertTrue(fixture.ui.device.hasObject(By.text(files.sourceName)))
                fixture.ui.device.pressBack()
                fixture.ui.clickSelectableText("Albums")
                fixture.ui.waitForText(files.destinationName).click()
                submit(fixture)
                files.awaitRows(files.destinationPath, 3)
                assertTrue(fixture.ui.device.wait(Until.gone(By.res("transfer-bar")), 8000))
                tile(fixture, name).longClick()
                fixture.ui.waitForText("1 selected")
                action(fixture, "Copy")
                submit(fixture)
                assertTrue(files.awaitRows(files.destinationPath, 4).any { it.name == "${files.token}-a (1).png" })
                assertTrue(fixture.ui.device.wait(Until.gone(By.res("transfer-bar")), 8000))
            } finally { files.close() }
        }
    }

    @Test fun pendingCopyUsesOrdinaryNavigationAndOnlyPastesInAlbumsOrFolders() {
        InstalledShellScenarioFixture.launch().use { fixture ->
            val files = Files(fixture)
            try {
                files.seed(files.sourcePath, "${files.token}.png", 0xff2979cc.toInt())
                fixture.ui.clickSelectableText("Timeline")
                tile(fixture, "${files.token}.png").longClick()
                fixture.ui.waitForText("1 selected")
                action(fixture, "Copy")
                awaitSubmit(fixture, enabled = false)
                assertTrue(fixture.ui.device.hasObject(By.descContains("${files.token}.png")))
                fixture.ui.shell("screencap -p /data/local/tmp/mj-transfer-normal-timeline.png")
                for (root in listOf("Memories", "Trash", "Albums", "Folders")) {
                    fixture.ui.clickSelectableText(root)
                    awaitSubmit(fixture, enabled = false)
                    assertFalse(fixture.ui.device.hasObject(By.res("transfer-folders")))
                }
                requireNotNull(fixture.ui.device.wait(Until.findObject(By.descStartsWith("Folder Pictures,")), 5000)).click()
                fixture.ui.waitForText("Pictures")
                awaitSubmit(fixture, enabled = true)
                fixture.ui.device.pressBack()
                awaitSubmit(fixture, enabled = false)
                fixture.ui.clickSelectableText("Albums")
                fixture.ui.waitForText(files.sourceName).click()
                awaitSubmit(fixture, enabled = true)
                tile(fixture, "${files.token}.png").click()
                assertTrue(fixture.ui.device.wait(Until.hasObject(By.res("media-viewer")), 5000))
                awaitSubmit(fixture, enabled = false)
                fixture.ui.device.pressBack()
                awaitSubmit(fixture, enabled = true)
                fixture.ui.waitForText("Cancel").click()
                assertTrue(fixture.ui.device.wait(Until.gone(By.res("transfer-bar")), 5000))
                assertEquals(1, files.rows(files.sourcePath).size)
                assertTrue(files.rows(files.destinationPath).isEmpty())
            } finally { files.close() }
        }
    }

    private fun choosePictures(fixture: InstalledShellScenarioFixture) {
        assertTrue(fixture.ui.device.wait(Until.hasObject(By.res("transfer-bar")), 5000))
        if (!fixture.ui.device.hasObject(By.text("Folders").selected(true))) {
            if (fixture.ui.selectableNodes("Albums").isEmpty()) {
                fixture.ui.device.pressBack()
                fixture.ui.waitForText("Albums")
            }
            fixture.ui.clickSelectableText("Folders")
        }
        requireNotNull(fixture.ui.device.wait(Until.findObject(By.descStartsWith("Folder Pictures,")), 5000)).click()
        fixture.ui.waitForText("Pictures")
    }
    private fun seekAlbum(fixture: InstalledShellScenarioFixture, name: String): androidx.test.uiautomator.UiObject2 {
        fixture.ui.clickSelectableText("Albums")
        for (attempt in 0 until 12) {
            fixture.ui.device.findObject(By.text(name))?.let { return it }
            if (fixture.ui.largestScrollable()?.scroll(Direction.UP, 1f) != true) break
        }
        for (attempt in 0 until 60) {
            fixture.ui.device.findObject(By.text(name))?.let { return it }
            if (fixture.ui.largestScrollable()?.scroll(Direction.DOWN, 1f) != true) break
        }
        fixture.ui.device.dumpWindowHierarchy(System.out)
        return fixture.ui.waitForText(name)
    }
    private fun seekFolder(fixture: InstalledShellScenarioFixture, name: String): androidx.test.uiautomator.UiObject2 {
        repeat(40) {
            fixture.ui.device.findObject(By.descStartsWith("Folder $name,"))?.let { return it }
            fixture.ui.largestScrollable()?.scroll(Direction.DOWN, .85f)
            fixture.ui.device.waitForIdle()
        }
        fixture.ui.device.dumpWindowHierarchy(System.out)
        error("Missing destination $name")
    }
    private fun awaitSubmit(fixture: InstalledShellScenarioFixture, enabled: Boolean): androidx.test.uiautomator.UiObject2 {
        val deadline = SystemClock.uptimeMillis() + 5000
        do {
            fixture.ui.automation.clearCache()
            fixture.ui.device.findObject(By.res("transfer-submit").enabled(enabled))?.let { return it }
            SystemClock.sleep(30)
        } while (SystemClock.uptimeMillis() < deadline)
        fixture.ui.device.dumpWindowHierarchy(System.out)
        error("Expected paste enabled=$enabled on the current screen")
    }
    private fun submit(fixture: InstalledShellScenarioFixture) {
        awaitSubmit(fixture, enabled = true).click()
    }
    private fun action(fixture: InstalledShellScenarioFixture, action: String) {
        requireNotNull(fixture.ui.device.wait(Until.findObject(By.desc(action).enabled(true)), 5000)).click()
        assertTrue(fixture.ui.device.wait(Until.hasObject(By.res("transfer-bar")), 5000))
        fixture.ui.device.waitForIdle()
    }
    private fun selectAfterConfiguration(fixture: InstalledShellScenarioFixture, name: String) {
        repeat(4) {
            try { tile(fixture, name).longClick(); return }
            catch (_: androidx.test.uiautomator.StaleObjectException) { fixture.ui.device.waitForIdle() }
        }
        error("Media node did not settle after configuration change")
    }
    private fun tile(fixture: InstalledShellScenarioFixture, name: String): androidx.test.uiautomator.UiObject2 {
        val node = fixture.ui.device.wait(Until.findObject(By.descContains(name)), 8000)
            ?: error("Missing media $name")
        fixture.ui.device.waitForIdle()
        val settled = fixture.ui.device.findObject(By.descContains(name)) ?: node
        return fixture.ui.clickableAncestor(settled) ?: settled
    }

    internal class Files(private val fixture: InstalledShellScenarioFixture, grantOriginal: Boolean = true) : AutoCloseable {
        private val context = fixture.ui.instrumentation.targetContext
        private val resolver = context.contentResolver
        val token = "Transfer${System.nanoTime()}"
        private val external = mutableListOf<Uri>()
        val sourceName = "${token}Source"
        val destinationName = "${token}Destination"
        val sourcePath = "Pictures/$sourceName/"
        val destinationPath = "Pictures/$destinationName/"
        init {
            fixture.ui.automation.grantRuntimePermission(context.packageName,
                if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE)
            if (grantOriginal) fixture.ui.automation.grantRuntimePermission(context.packageName, Manifest.permission.ACCESS_MEDIA_LOCATION)
            fixture.activity.onActivity { it.libraryCoordinator.requestRefresh(com.mudlej.mjgallery.library.RefreshTrigger.PERMISSION_RESULT) }
        }
        fun seed(path: String, name: String, color: Int, volume: String = "external_primary"): Uri {
            return seedBytes(path, name, "image/png", volume) { output ->
                val image = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
                try { image.eraseColor(color); check(image.compress(Bitmap.CompressFormat.PNG, 100, output)) }
                finally { image.recycle() }
            }
        }
        fun seedBytes(path: String, name: String, mime: String, volume: String = "external_primary", write: (OutputStream) -> Unit): Uri {
            val collection = if (mime.startsWith("video/")) {
                fixture.ui.automation.grantRuntimePermission(context.packageName,
                    if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO else Manifest.permission.READ_EXTERNAL_STORAGE)
                fixture.activity.onActivity { it.libraryCoordinator.requestRefresh(com.mudlej.mjgallery.library.RefreshTrigger.PERMISSION_RESULT) }
                MediaStore.Video.Media.getContentUri(volume)
            } else MediaStore.Images.Media.getContentUri(volume)
            val insertion = if (path.startsWith("Download/") || path.startsWith("Documents/"))
                MediaStore.Files.getContentUri(volume) else collection
            val uri = requireNotNull(resolver.insert(insertion, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                put(MediaStore.MediaColumns.RELATIVE_PATH, path)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.DATE_TAKEN, System.currentTimeMillis() + 86_400_000)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }))
            resolver.openOutputStream(uri)!!.use(write)
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) == 1)
            return uri
        }
        fun externalCopy(seed: Uri, name: String, folder: String? = null): Uri {
            val source = resolver.query(seed, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)!!.use {
                check(it.moveToFirst()); it.getString(0)
            }
            val root = context.getSystemService(android.os.storage.StorageManager::class.java)
                .storageVolumes.first { it.mediaStoreVolumeName == "external_primary" }.directory!!
            val parent = folder?.let { File(root, it) } ?: File(source).parentFile!!
            val target = File(parent, name).path
            check(' ' !in parent.path)
            assertEquals("", fixture.ui.shell("mkdir -p ${parent.path}").trim())
            check(' ' !in source && ' ' !in target)
            assertEquals("", fixture.ui.shell("cp $source $target").trim())
            val scanned = kotlinx.coroutines.CompletableDeferred<Uri>()
            android.media.MediaScannerConnection.scanFile(context, arrayOf(target), arrayOf("video/mp4")) { _, uri ->
                if (uri == null) scanned.completeExceptionally(IllegalStateException("Fixture scan failed")) else scanned.complete(uri)
            }
            val result = runBlocking { withTimeout(5000) { scanned.await() } }
            val video = ContentUris.withAppendedId(MediaStore.Video.Media.getContentUri("external_primary"), ContentUris.parseId(result))
            external += video
            val owner = resolver.query(video, arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)!!.use {
                check(it.moveToFirst()); it.getString(0)
            }
            assertNotEquals("The move must exercise another owner's media", context.packageName, owner)
            resolver.delete(seed, null, null)
            return video
        }
        fun hash(uri: Uri): String = resolver.openInputStream(MediaStore.setRequireOriginal(uri))!!.use {
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(8192)
            while (true) { val size = it.read(buffer); if (size < 0) break; digest.update(buffer, 0, size) }
            digest.digest().joinToString("") { byte -> "%02x".format(byte) }
        }
        fun rows(path: String, volume: String = MediaStore.VOLUME_EXTERNAL_PRIMARY): List<Row> = resolver.query(MediaStore.Files.getContentUri(volume),
            arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE),
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ? AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.IS_PENDING} = 0 AND ${MediaStore.MediaColumns.IS_TRASHED} = 0", arrayOf(path, "$token%"), null)!!.use {
            buildList { while (it.moveToNext()) {
                val collection = if (it.getString(2)?.startsWith("video/") == true) MediaStore.Video.Media.getContentUri(volume)
                    else MediaStore.Images.Media.getContentUri(volume)
                add(Row(ContentUris.withAppendedId(collection, it.getLong(0)), it.getString(1)))
            } }
        }
        fun awaitRows(path: String, count: Int, volume: String = MediaStore.VOLUME_EXTERNAL_PRIMARY): List<Row> {
            val deadline = SystemClock.uptimeMillis() + 15000
            do {
                val rows = rows(path, volume)
                if (rows.size == count) return rows
                SystemClock.sleep(30)
            } while (SystemClock.uptimeMillis() < deadline)
            fixture.ui.device.findObject(By.text("Review"))?.click()
            fixture.ui.device.waitForIdle()
            fixture.ui.device.dumpWindowHierarchy(System.out)
            error("Expected $count published items in $volume/$path, found ${rows(path, volume)}")
        }
        override fun close() {
            val transfers = (context.applicationContext as MjGalleryApplication).transfers
            runBlocking {
                val operation = transfers.observe().first()
                if (operation?.items?.any { it.sourceFolder?.relativePath?.contains("/$token") == true } == true) {
                    if (operation.phase != TransferPhase.COMPLETE) transfers.cancel(operation.id)
                    val settled = withTimeout(5000) { transfers.observe().first {
                        it == null || it.phase == TransferPhase.CANCELLED || it.phase == TransferPhase.COMPLETE
                    } }
                    settled?.let { transfers.dismiss(it.id) }
                }
            }
            val args = Bundle().apply {
                putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                    "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?")
                putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("%/$token%", context.packageName))
            }
            external.forEach { fixture.ui.shell("content delete --uri $it") }
            for (volume in MediaStore.getExternalVolumeNames(context)) {
                val collection = MediaStore.Files.getContentUri(volume)
                val ids = resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), args, null)!!.use {
                    buildList { while (it.moveToNext()) add(it.getLong(0)) }
                }
                ids.forEach { resolver.delete(ContentUris.withAppendedId(collection, it), Bundle().apply {
                    putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                    putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                }) }
            }
        }
        data class Row(val uri: Uri, val name: String)
    }
}
