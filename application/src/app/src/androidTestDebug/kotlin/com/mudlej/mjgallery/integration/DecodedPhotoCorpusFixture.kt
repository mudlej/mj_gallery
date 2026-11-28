package com.mudlej.mjgallery.integration

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.provider.MediaStore
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

internal data class DecodedPhoto(
    val uri: Uri,
    val name: String,
    val date: LocalDate,
    val taken: Long,
    val primary: Int,
    val secondary: Int,
)

internal class DecodedPhotoCorpusFixture(
    private val context: Context,
    val prefix: String,
    private val evidence: DecodedPhotoEvidenceFixture,
) : AutoCloseable {
    private val resolver = context.contentResolver
    private val relativePath = "Pictures/MJGalleryTests/$prefix/"
    private val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
    private val ownedPhotos = mutableListOf<DecodedPhoto>()
    val photos: List<DecodedPhoto> get() = ownedPhotos

    fun assertNoForeignDatesInFixtureRange(oldest: LocalDate) {
        val boundary = oldest.atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .forEach { uri ->
                resolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns._ID),
                    """
                        (${MediaStore.MediaColumns.DATE_TAKEN} >= ? OR
                            (COALESCE(${MediaStore.MediaColumns.DATE_TAKEN}, 0) <= 0 AND
                                ${MediaStore.MediaColumns.DATE_ADDED} >= ?))
                        AND ${MediaStore.MediaColumns.IS_PENDING} = 0
                        AND ${MediaStore.MediaColumns.IS_TRASHED} = 0
                    """.trimIndent(),
                    arrayOf(boundary.toString(), (boundary / 1_000).toString()),
                    null,
                ).use {
                    checkNotNull(it)
                    check(!it.moveToFirst()) {
                        "Existing media overlaps the future fixture dates; refusing to alter or hide it"
                    }
                }
            }
    }

    fun seed(dates: List<LocalDate>) {
        dates.forEachIndexed { dateIndex, date ->
            repeat(12) { within ->
                val name = "$prefix$date-${within.toString().padStart(2, '0')}.jpg"
                val taken = date.atTime(12, 0, 59 - within).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                val uri = requireNotNull(resolver.insert(collection, ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, relativePath)
                    put(MediaStore.Images.Media.DATE_TAKEN, taken)
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }))
                val photo = DecodedPhoto(uri, name, date, taken, palette(dateIndex), palette(32 + within))
                ownedPhotos += photo
                writeJpeg(photo)
                requireNotNull(resolver.openFileDescriptor(uri, "rw")).use { descriptor ->
                    val exif = ExifInterface(descriptor.fileDescriptor)
                    val utc = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss", Locale.US)
                        .withZone(ZoneOffset.UTC).format(java.time.Instant.ofEpochMilli(taken))
                    exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, utc)
                    exif.setAttribute(ExifInterface.TAG_DATETIME, utc)
                    exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, "+00:00")
                    exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, "+00:00")
                    exif.saveAttributes()
                }
                assertEquals(1, resolver.update(uri, ContentValues().apply {
                    put(MediaStore.Images.Media.DATE_TAKEN, taken)
                    put(MediaStore.Images.Media.IS_PENDING, 0)
                }, null, null))
            }
        }
        evidence.writeCorpus(ownedPhotos)
    }

    fun verifyProviderPhotos() {
        ownedPhotos.forEach { photo ->
            resolver.query(
                photo.uri,
                arrayOf(
                    MediaStore.Images.Media.DISPLAY_NAME,
                    MediaStore.Images.Media.DATE_TAKEN,
                    MediaStore.Images.Media.IS_PENDING,
                    MediaStore.Images.Media.IS_TRASHED,
                    MediaStore.Images.Media.WIDTH,
                    MediaStore.Images.Media.HEIGHT,
                    MediaStore.Images.Media.RELATIVE_PATH,
                    MediaStore.MediaColumns.OWNER_PACKAGE_NAME,
                ),
                null,
                null,
                null,
            ).use {
                checkNotNull(it)
                assertTrue("Provider lost ${photo.uri}", it.moveToFirst())
                assertEquals(photo.name, it.getString(0))
                assertEquals("Provider DATE_TAKEN must be authoritative, not a filename date", photo.taken, it.getLong(1))
                assertEquals(0, it.getInt(2))
                assertEquals(0, it.getInt(3))
                assertEquals(192, it.getInt(4))
                assertEquals(192, it.getInt(5))
                assertEquals(relativePath, it.getString(6))
                assertEquals("Fixture must remain deletable by the target UID", context.packageName, it.getString(7))
            }
        }
    }

    fun roomPhotosMatch(expected: List<DecodedPhoto> = ownedPhotos): Boolean {
        val file = context.getDatabasePath("mj-library.db")
        if (!file.isFile) return expected.isEmpty()
        return SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            if (expected.isEmpty()) return@use db.rawQuery(
                "SELECT COUNT(*) FROM media_item WHERE displayName LIKE ?",
                arrayOf("$prefix%"),
            ).use { it.moveToFirst() && it.getInt(0) == 0 }
            db.rawQuery(
                """
                    SELECT m.mediaStoreId, m.displayName, m.timelineInstant FROM media_item m
                    JOIN access_state a ON a.singletonId = 1 AND a.phase = 'READY'
                        AND a.accessEpoch = m.accessEpoch
                    JOIN volume_checkpoint v ON v.volumeName = m.volumeName AND v.mounted = 1
                        AND v.reconcileState = 'READY' AND v.committedAccessEpoch = a.accessEpoch
                    WHERE m.volumeName = 'external_primary' AND m.kind = 'IMAGE'
                        AND m.displayName LIKE ?
                    ORDER BY m.timelineInstant DESC
                """.trimIndent(),
                arrayOf("$prefix%"),
            ).use { cursor ->
                cursor.count == expected.size && expected.all { photo ->
                    cursor.moveToNext() && cursor.getLong(0) == ContentUris.parseId(photo.uri) &&
                        cursor.getString(1) == photo.name && cursor.getLong(2) == photo.taken
                }
            }
        }
    }

    override fun close() {
        var failure: Throwable? = null
        try {
            evidence.writeCorpus(ownedPhotos)
        } catch (caught: Throwable) {
            failure = caught
        }
        ownedPhotos.forEach { photo ->
            try {
                resolver.delete(photo.uri, null, null)
                resolver.query(
                    photo.uri,
                    arrayOf(MediaStore.Images.Media._ID),
                    Bundle().apply {
                        putInt(MediaStore.QUERY_ARG_MATCH_PENDING, MediaStore.MATCH_INCLUDE)
                        putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE)
                    },
                    null,
                ).use {
                    checkNotNull(it) { "Cannot verify deletion of ${photo.uri}" }
                    check(!it.moveToFirst()) { "MediaStore retained owned fixture ${photo.uri}" }
                }
            } catch (caught: Throwable) {
                if (failure == null) failure = caught else failure.addSuppressed(caught)
            }
        }
        try {
            if (ownedPhotos.isNotEmpty()) {
                val deadline = SystemClock.uptimeMillis() + 30_000L
                var generation = MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL_PRIMARY)
                var stableSince = SystemClock.uptimeMillis()
                while (SystemClock.uptimeMillis() < deadline && SystemClock.uptimeMillis() - stableSince < 100) {
                    SystemClock.sleep(32)
                    val current = MediaStore.getGeneration(context, MediaStore.VOLUME_EXTERNAL_PRIMARY)
                    if (current != generation) {
                        generation = current
                        stableSince = SystemClock.uptimeMillis()
                    }
                }
                val app = context.applicationContext as com.mudlej.mjgallery.MjGalleryApplication
                androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    app.libraryCoordinator.retry()
                }
                while (!roomPhotosMatch(emptyList()) && SystemClock.uptimeMillis() < deadline) {
                    SystemClock.sleep(32)
                }
                check(roomPhotosMatch(emptyList())) { "Production index retained deleted fixture rows after cleanup reconciliation" }
            }
        } catch (caught: Throwable) {
            if (failure == null) failure = caught else failure.addSuppressed(caught)
        }
        failure?.let { throw it }
    }

    private fun writeJpeg(photo: DecodedPhoto) {
        val bitmap = Bitmap.createBitmap(192, 192, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(photo.primary)
            val paint = Paint().apply { color = photo.secondary }
            canvas.drawRect(96f, 0f, 192f, 96f, paint)
            canvas.drawRect(0f, 96f, 96f, 192f, paint)
            requireNotNull(resolver.openOutputStream(photo.uri, "w")).use {
                check(bitmap.compress(Bitmap.CompressFormat.JPEG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun palette(token: Int): Int = Color.rgb(
        40 + (token / 16 % 4) * 64,
        40 + (token / 4 % 4) * 64,
        40 + (token % 4) * 64,
    )
}
