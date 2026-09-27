package com.mudlej.mjgallery.feature.browse

import android.os.Bundle
import androidx.core.os.bundleOf
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import com.mudlej.mjgallery.library.AlbumReader
import com.mudlej.mjgallery.library.AlbumTimelineReader
import com.mudlej.mjgallery.library.AlbumWarmupReader
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineWarmupReader
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.PreferenceUpdateFailure
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile

private const val ALBUM_VOLUME = "timeline.album.volume"
private const val ALBUM_PATH = "timeline.album.path"

fun timelineAlbumArguments(album: AlbumId): Bundle = bundleOf(ALBUM_VOLUME to album.volumeName, ALBUM_PATH to album.relativePath)

internal fun SavedStateHandle.timelineAlbum(): AlbumId? {
    val volume = get<String>(ALBUM_VOLUME) ?: return null
    return AlbumId(volume, get<String>(ALBUM_PATH) ?: return null)
}

internal class TimelineSource(
    val reader: TimelineReader,
    val warmup: TimelineWarmupReader?,
    val membership: MediaCollectionMembership,
    val writeGridColumns: suspend (TimelineGridProfile, TimelineGridColumnChoice) -> Either<PreferenceUpdateFailure, Unit>,
) {
    companion object {
        fun of(
            handle: SavedStateHandle,
            timelineReader: TimelineReader,
            timelineWarmup: TimelineWarmupReader,
            albumReader: AlbumReader,
            albumWarmup: AlbumWarmupReader,
            preferences: PreferenceStore,
        ): TimelineSource {
            val album = handle.timelineAlbum() ?: return TimelineSource(timelineReader, timelineWarmup,
                MediaCollectionMembership.Timeline, preferences::updateTimelineGridColumns)
            val reader = AlbumTimelineReader(album, albumReader, albumWarmup)
            return TimelineSource(reader, reader, MediaCollectionMembership.Album(album), { profile, choice ->
                preferences.updateMediaGridDensity(MediaGridSurface.ALBUM_CONTENT, profile, MediaGridDensity.valueOf(choice.name))
            })
        }
    }
}
