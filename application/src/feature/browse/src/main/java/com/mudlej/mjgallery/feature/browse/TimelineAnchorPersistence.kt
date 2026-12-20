package com.mudlej.mjgallery.feature.browse

import android.os.Bundle
import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery

internal fun SavedStateHandle.readTimelineAnchor(): TimelineViewportAnchor? {
    val volumeName = get<String>(SAVED_VOLUME_NAME) ?: return null
    val kindName = get<String>(SAVED_KIND) ?: return null
    val mediaStoreId = get<Long>(SAVED_MEDIA_STORE_ID) ?: return null
    val timelineInstant = get<Long>(SAVED_TIMELINE_INSTANT) ?: return null
    val dateAdded = get<Long>(SAVED_DATE_ADDED) ?: return null
    val presentationRevision = get<Long>(SAVED_PRESENTATION_REVISION) ?: return null
    val pixelOffset = get<Int>(SAVED_PIXEL_OFFSET) ?: return null
    val generationId = get<Long>(SAVED_GENERATION_ID) ?: return null
    val directionName = get<String>(SAVED_QUERY_DIRECTION) ?: return null
    val timeZoneId = get<String>(SAVED_QUERY_TIME_ZONE) ?: return null
    val field = get<String>(SAVED_QUERY_FIELD)?.let { name -> MediaSortField.entries.firstOrNull { it.name == name } ?: return null }
        ?: MediaSortField.DATE_TAKEN
    val size = get<Long>(SAVED_SIZE)?.takeIf { it >= 0 } ?: 0L
    val globalOrdinal = if (get<Boolean>(SAVED_AT_START) == true) 0 else null
    if (timelineInstant < 0 || dateAdded < 0 || presentationRevision < 0 || generationId <= 0) return null
    val kind = try {
        MediaKind.valueOf(kindName)
    } catch (_: IllegalArgumentException) {
        return null
    }
    val direction = try {
        TimelineDirection.valueOf(directionName)
    } catch (_: IllegalArgumentException) {
        return null
    }
    val query = try {
        TimelineQuery(direction, timeZoneId, field)
    } catch (_: IllegalArgumentException) {
        return null
    } catch (_: java.time.DateTimeException) {
        return null
    }
    val key = MediaKey.create(volumeName, kind, mediaStoreId).getOrNull() ?: return null
    return TimelineViewportAnchor(
        TimelinePosition(timelineInstant, dateAdded, key, size, get<String>(SAVED_NAME_KEY).orEmpty()),
        presentationRevision,
        pixelOffset,
        TimelineGenerationIdentity(generationId, query),
        globalOrdinal,
    )
}

internal fun SavedStateHandle.writeTimelineAnchor(anchor: TimelineViewportAnchor) {
    val position = anchor.position
    this[SAVED_VOLUME_NAME] = position.key.volumeName
    this[SAVED_KIND] = position.key.kind.name
    this[SAVED_MEDIA_STORE_ID] = position.key.mediaStoreId
    this[SAVED_TIMELINE_INSTANT] = position.timelineInstant
    this[SAVED_DATE_ADDED] = position.dateAdded
    this[SAVED_PRESENTATION_REVISION] = anchor.presentationRevision
    this[SAVED_PIXEL_OFFSET] = anchor.pixelOffset
    this[SAVED_GENERATION_ID] = anchor.generationIdentity.generationId
    this[SAVED_QUERY_DIRECTION] = anchor.generationIdentity.query.direction.name
    this[SAVED_QUERY_TIME_ZONE] = anchor.generationIdentity.query.timeZoneId
    this[SAVED_QUERY_FIELD] = anchor.generationIdentity.query.field.name
    this[SAVED_SIZE] = position.size
    this[SAVED_NAME_KEY] = position.nameSortKey
    this[SAVED_AT_START] = anchor.globalOrdinal == 0
}

internal fun TimelineViewportAnchor.toSavedStateBundle() = Bundle().apply {
    putString(SAVED_VOLUME_NAME, position.key.volumeName)
    putString(SAVED_KIND, position.key.kind.name)
    putLong(SAVED_MEDIA_STORE_ID, position.key.mediaStoreId)
    putLong(SAVED_TIMELINE_INSTANT, position.timelineInstant)
    putLong(SAVED_DATE_ADDED, position.dateAdded)
    putLong(SAVED_PRESENTATION_REVISION, presentationRevision)
    putInt(SAVED_PIXEL_OFFSET, pixelOffset)
    putLong(SAVED_GENERATION_ID, generationIdentity.generationId)
    putString(SAVED_QUERY_DIRECTION, generationIdentity.query.direction.name)
    putString(SAVED_QUERY_TIME_ZONE, generationIdentity.query.timeZoneId)
    putString(SAVED_QUERY_FIELD, generationIdentity.query.field.name)
    putLong(SAVED_SIZE, position.size)
    putString(SAVED_NAME_KEY, position.nameSortKey)
    putBoolean(SAVED_AT_START, globalOrdinal == 0)
}

internal fun SavedStateHandle.clearTimelineAnchor() {
    TIMELINE_SAVED_STATE_KEYS.forEach { remove<Any?>(it) }
}

internal const val SAVED_VOLUME_NAME = "timeline.anchor.volume"
internal const val SAVED_KIND = "timeline.anchor.kind"
internal const val SAVED_MEDIA_STORE_ID = "timeline.anchor.id"
internal const val SAVED_TIMELINE_INSTANT = "timeline.anchor.instant"
internal const val SAVED_DATE_ADDED = "timeline.anchor.added"
internal const val SAVED_PRESENTATION_REVISION = "timeline.anchor.revision"
internal const val SAVED_PIXEL_OFFSET = "timeline.anchor.offset"
internal const val SAVED_GENERATION_ID = "timeline.anchor.generation"
internal const val SAVED_QUERY_DIRECTION = "timeline.anchor.direction"
internal const val SAVED_QUERY_TIME_ZONE = "timeline.anchor.time-zone"
internal const val SAVED_QUERY_FIELD = "timeline.anchor.field"
internal const val SAVED_SIZE = "timeline.anchor.size"
internal const val SAVED_NAME_KEY = "timeline.anchor.name"
internal const val SAVED_AT_START = "timeline.anchor.at-start"

private val TIMELINE_SAVED_STATE_KEYS = listOf(
    SAVED_VOLUME_NAME,
    SAVED_KIND,
    SAVED_MEDIA_STORE_ID,
    SAVED_TIMELINE_INSTANT,
    SAVED_DATE_ADDED,
    SAVED_PRESENTATION_REVISION,
    SAVED_PIXEL_OFFSET,
    SAVED_GENERATION_ID,
    SAVED_QUERY_DIRECTION,
    SAVED_QUERY_TIME_ZONE,
    SAVED_QUERY_FIELD,
    SAVED_SIZE,
    SAVED_NAME_KEY,
    SAVED_AT_START,
)
