package com.mudlej.mjgallery

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import java.security.MessageDigest
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.first
import com.mudlej.mjgallery.library.TransferPhase
import org.junit.Assert.*

internal class TransferTestFiles(private val fixture: InstalledShellScenarioFixture, grantOriginal: Boolean = true) : AutoCloseable {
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
        val (source, mime) = resolver.query(seed,
            arrayOf(MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.MIME_TYPE), null, null, null)!!.use {
            check(it.moveToFirst()); it.getString(0) to it.getString(1)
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
        android.media.MediaScannerConnection.scanFile(context, arrayOf(target), arrayOf(mime)) { _, uri ->
            if (uri == null) scanned.completeExceptionally(IllegalStateException("Fixture scan failed")) else scanned.complete(uri)
        }
        val result = runBlocking { withTimeout(5000) { scanned.await() } }
        val collection = if (mime.startsWith("video/")) MediaStore.Video.Media.getContentUri("external_primary")
            else MediaStore.Images.Media.getContentUri("external_primary")
        val foreign = ContentUris.withAppendedId(collection, ContentUris.parseId(result))
        external += foreign
        val owner = resolver.query(foreign, arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)!!.use {
            check(it.moveToFirst()); it.getString(0)
        }
        assertNotEquals("The transfer must exercise another owner's media", context.packageName, owner)
        resolver.delete(seed, null, null)
        return foreign
    }
    fun foreignJpeg(name: String): MetadataPhoto {
        val file = File(context.cacheDir, "$token-metadata.jpg")
        try {
            val image = Bitmap.createBitmap(80, 80, Bitmap.Config.ARGB_8888)
            try {
                image.eraseColor(0xff2979cc.toInt())
                file.outputStream().use { check(image.compress(Bitmap.CompressFormat.JPEG, 95, it)) }
            } finally { image.recycle() }
            ExifInterface(file.path).apply {
                CAMERA_METADATA.forEach { (tag, value) -> setAttribute(tag, value) }
                setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL,
                    java.time.format.DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", java.util.Locale.US)
                        .withZone(java.time.ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(System.currentTimeMillis() + 86_400_000)))
                setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+00:00")
                saveAttributes()
            }
            val originalDigest = file.inputStream().use(::hash)
            val seed = seedBytes(sourcePath, "$token-seed.jpg", "image/jpeg") { output ->
                file.inputStream().use { it.copyTo(output) }
            }
            val source = externalCopy(seed, name)
            assertEquals(originalDigest, hash(source))
            assertCameraMetadata(source)
            return MetadataPhoto(source, originalDigest)
        } finally { file.delete() }
    }
    fun assertCameraMetadata(uri: Uri) {
        resolver.openInputStream(MediaStore.setRequireOriginal(uri))!!.use { input ->
            val exif = ExifInterface(input)
            for (tag in CAMERA_METADATA.keys) assertNotNull("Missing original EXIF $tag at $uri", exif.getAttribute(tag))
            assertEquals(CAMERA_METADATA.getValue(ExifInterface.TAG_MAKE), exif.getAttribute(ExifInterface.TAG_MAKE))
            assertEquals(CAMERA_METADATA.getValue(ExifInterface.TAG_MODEL), exif.getAttribute(ExifInterface.TAG_MODEL))
            val location = FloatArray(2)
            assertTrue("Missing GPS coordinates at $uri", exif.getLatLong(location))
            assertEquals(25.25f, location[0], 0.0001f)
            assertEquals(55.5f, location[1], 0.0001f)
        }
    }
    fun hash(uri: Uri): String = resolver.openInputStream(MediaStore.setRequireOriginal(uri))!!.use(::hash)
    private fun hash(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(8192)
        while (true) { val size = input.read(buffer); if (size < 0) break; digest.update(buffer, 0, size) }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }
    fun pendingTransfers(): List<Uri> = MediaStore.getExternalVolumeNames(context).flatMap { volume ->
        val collection = MediaStore.Files.getContentUri(volume)
        val args = Bundle().apply {
            putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
            putString(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION,
                "${MediaStore.MediaColumns.IS_PENDING} = 1 AND ${MediaStore.MediaColumns.DISPLAY_NAME} LIKE ? AND ${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?")
            putStringArray(android.content.ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf("mj-transfer-%", context.packageName))
        }
        resolver.query(collection, arrayOf(MediaStore.MediaColumns._ID), args, null)!!.use { cursor ->
            buildList { while (cursor.moveToNext()) add(ContentUris.withAppendedId(collection, cursor.getLong(0))) }
        }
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
    data class MetadataPhoto(val uri: Uri, val sha256: String)

    private companion object {
        val CAMERA_METADATA = mapOf(
            ExifInterface.TAG_GPS_LATITUDE to "25/1,15/1,0/1",
            ExifInterface.TAG_GPS_LATITUDE_REF to "N",
            ExifInterface.TAG_GPS_LONGITUDE to "55/1,30/1,0/1",
            ExifInterface.TAG_GPS_LONGITUDE_REF to "E",
            ExifInterface.TAG_MAKE to "MJ Fixture Camera",
            ExifInterface.TAG_MODEL to "Metadata Preservation",
        )
    }
}

internal fun InstalledUiFixture.nameNewTransferFolder(name: String) {
    repeat(3) {
        waitForText("New folder").click()
        device.wait(Until.findObject(By.res("transfer-folder-name")), 3000)?.let { it.text = name; return }
    }
    throw AssertionError("New folder dialog did not open")
}
