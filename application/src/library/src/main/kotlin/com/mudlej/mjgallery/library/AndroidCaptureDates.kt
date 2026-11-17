package com.mudlej.mjgallery.library

import android.content.ContentUris
import android.content.Context
import android.database.sqlite.SQLiteException
import android.media.ExifInterface
import android.os.Bundle
import android.os.OperationCanceledException
import android.content.ContentResolver
import android.provider.MediaStore
import com.mudlej.mjgallery.domain.media.ExifDateTags
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.embeddedCaptureDate
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import com.mudlej.mjgallery.library.db.LibraryDatabase
import com.mudlej.mjgallery.library.db.applyPendingDates
import com.mudlej.mjgallery.library.db.DateRuleStateEntity
import com.mudlej.mjgallery.library.db.IndexedDate
import com.mudlej.mjgallery.library.db.PendingDateEntity
import androidx.room.withTransaction
import com.mudlej.mjgallery.domain.media.TIMELINE_DATE_RULE_VERSION
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.time.ZoneId
import javax.inject.Inject

internal class AndroidCaptureDateSource @Inject constructor(
    @ApplicationContext private val context: Context,
) : CaptureDateSource {
    override fun rows(volumeName: String, kind: MediaKind, undatedOnly: Boolean, generationAfter: Long?): List<DateRow>? = try {
        val selection = ACTIVE + (if (undatedOnly) " AND $UNDATED" else "") +
            if (generationAfter != null) " AND ${MediaStore.MediaColumns.GENERATION_MODIFIED} > ?" else ""
        context.contentResolver.query(
            if (kind == MediaKind.IMAGE) MediaStore.Images.Media.getContentUri(volumeName)
            else MediaStore.Video.Media.getContentUri(volumeName),
            PROJECTION,
            Bundle().apply {
                putString(ContentResolver.QUERY_ARG_SQL_SELECTION, selection)
                generationAfter?.let { putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf(it.toString())) }
                putString(ContentResolver.QUERY_ARG_SQL_SORT_ORDER, "${MediaStore.MediaColumns._ID} ASC")
            },
            null,
        )?.use { cursor ->
            val rows = ArrayList<DateRow>(cursor.count.coerceAtLeast(0))
            while (cursor.moveToNext()) {
                val id = cursor.getLong(0)
                if (id < 0L) continue
                rows += DateRow(
                    kind = kind,
                    mediaStoreId = id,
                    displayName = cursor.getString(1).orEmpty(),
                    mimeType = cursor.getString(2).orEmpty(),
                    size = cursor.getLong(3).coerceAtLeast(0L),
                    dateTakenMillis = cursor.getLong(4),
                    dateModifiedSeconds = cursor.getLong(5),
                    dateAddedSeconds = cursor.getLong(6).coerceAtLeast(0L),
                    generationModified = cursor.getLong(7).coerceAtLeast(0L),
                )
            }
            rows
        }
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: SQLiteException) {
        null
    } catch (_: OperationCanceledException) {
        null
    }

    override fun probe(volumeName: String, mediaStoreId: Long, nowMillis: Long, zone: ZoneId): CaptureProbe = try {
        val uri = ContentUris.withAppendedId(MediaStore.Images.Media.getContentUri(volumeName), mediaStoreId)
        context.contentResolver.openFileDescriptor(uri, "r")?.use { descriptor ->
            val exif = ExifInterface(descriptor.fileDescriptor)
            CaptureProbe.Read(
                embeddedCaptureDate(
                    ExifDateTags(
                        original = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL),
                        originalOffset = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
                        digitized = exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED),
                        digitizedOffset = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED),
                        modified = exif.getAttribute(ExifInterface.TAG_DATETIME),
                        modifiedOffset = exif.getAttribute(ExifInterface.TAG_OFFSET_TIME),
                    ),
                    nowMillis,
                    zone,
                ),
            )
        } ?: CaptureProbe.Failed
    } catch (_: IOException) {
        CaptureProbe.Failed
    } catch (_: RuntimeException) {
        CaptureProbe.Failed
    }

    private companion object {
        const val ACTIVE = "${MediaStore.MediaColumns.IS_PENDING} = 0 AND ${MediaStore.MediaColumns.IS_TRASHED} = 0"
        const val UNDATED = "(${MediaStore.MediaColumns.DATE_TAKEN} IS NULL OR ${MediaStore.MediaColumns.DATE_TAKEN} <= 0)"
        val PROJECTION = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_TAKEN,
            MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.MediaColumns.GENERATION_MODIFIED,
        )
    }
}

internal class RoomCaptureDateStore @Inject constructor(
    private val database: LibraryDatabase,
) : CaptureDateStore {
    private val dao get() = database.captureDateDao()

    override suspend fun cached(volumeName: String, mediaStoreIds: List<Long>?): Map<Long, CaptureDateEntity> {
        val rows = if (mediaStoreIds == null) dao.all(volumeName, MediaKind.IMAGE)
        else mediaStoreIds.chunked(CHUNK).flatMap { dao.findIn(volumeName, MediaKind.IMAGE, it) }
        return rows.associateBy(CaptureDateEntity::mediaStoreId)
    }

    override suspend fun prune(volumeName: String, mediaStoreIds: List<Long>) {
        mediaStoreIds.chunked(CHUNK).forEach { dao.delete(volumeName, MediaKind.IMAGE, it) }
    }

    override suspend fun indexed(volumeName: String, kind: MediaKind, epoch: Long, mediaStoreIds: List<Long>) =
        mediaStoreIds.chunked(CHUNK).flatMap { dao.indexed(volumeName, kind, epoch, it) }.associateBy(IndexedDate::mediaStoreId)

    override suspend fun save(cache: List<CaptureDateEntity>, pending: List<PendingDateEntity>) = database.withTransaction {
        if (cache.isNotEmpty()) dao.upsert(cache)
        if (pending.isNotEmpty()) dao.upsertPending(pending)
    }

    override suspend fun ruleCurrent(volumeName: String) = dao.ruleVersion(volumeName) == TIMELINE_DATE_RULE_VERSION

    override suspend fun markRuleCurrent(volumeName: String) =
        dao.markRule(DateRuleStateEntity(volumeName, TIMELINE_DATE_RULE_VERSION))

    override suspend fun hasPending() = dao.hasPending()

    override suspend fun visiblePendingCount(epoch: Long) = dao.visiblePendingCount(epoch)

    override suspend fun applyPending(epoch: Long) = database.applyPendingDates(epoch)

    private companion object {
        const val CHUNK = 500
    }
}
