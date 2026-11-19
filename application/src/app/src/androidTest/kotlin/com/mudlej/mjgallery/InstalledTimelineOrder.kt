package com.mudlej.mjgallery

import android.content.ContentResolver
import android.net.Uri
import android.provider.MediaStore
import com.mudlej.mjgallery.domain.media.TimelineDateSources
import com.mudlej.mjgallery.domain.media.timelineInstant
import java.time.ZoneId

internal fun ContentResolver.productTimelineInstant(uri: Uri): Long = checkNotNull(
    query(
        uri,
        arrayOf(
            MediaStore.MediaColumns.DATE_TAKEN, MediaStore.MediaColumns.DATE_MODIFIED,
            MediaStore.MediaColumns.DATE_ADDED, MediaStore.MediaColumns.DISPLAY_NAME,
        ),
        null, null, null,
    ),
).use { cursor ->
    check(cursor.moveToFirst())
    timelineInstant(
        TimelineDateSources(cursor.getLong(0), cursor.getLong(1), cursor.getLong(2), cursor.getString(3).orEmpty()),
        System.currentTimeMillis(), ZoneId.systemDefault(),
    )
}
