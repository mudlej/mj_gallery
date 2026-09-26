package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.StartupPreviewWarmupReader
import com.mudlej.mjgallery.media.PREVIEW_VIEWPORT_MAX_CANDIDATES
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.PreviewSource
import com.mudlej.mjgallery.media.PreviewViewportDemand
import com.mudlej.mjgallery.media.PreviewViewportDirection
import com.mudlej.mjgallery.preferences.AppPreferences
import java.util.TimeZone

private data class StartupWarmupCandidates(val revision: Long, val sources: List<PreviewSource>)

@Composable
fun StartupBrowsePreviewWarmup(
    libraryState: LibraryState,
    preferences: AppPreferences,
    rootWidthPx: Int,
    rootHeightPx: Int,
    reader: StartupPreviewWarmupReader,
    prefetch: PreviewPrefetchLifecycle,
) {
    val ready = (libraryState as? LibraryState.Ready)?.takeIf {
        it.itemCount > 0 && it.presentationRevision > 0 && rootWidthPx > 0 && rootHeightPx > 0
    }
    val locale = LocalConfiguration.current.locales[0].toLanguageTag()
    val timeZone = TimeZone.getDefault().id
    val density = LocalDensity.current.density
    val albumsEdge = if (rootWidthPx > 0) albumsCoverEdgePx(rootWidthPx, density, preferences) else 0
    val folderEdge = folderCoverEdgePx(density)
    val timelineEdge = if (rootWidthPx > 0) timelineTileEdgePx(rootWidthPx, density, preferences) else 0
    val timelineCount = if (ready != null) timelineStartTileCount(rootWidthPx, rootHeightPx, density, preferences) else 0
    val candidates by produceState<StartupWarmupCandidates?>(null, ready?.presentationRevision, ready?.visibility,
        albumsEdge, folderEdge, timelineEdge, timelineCount, locale, timeZone) {
        if (ready == null) {
            value = null
            return@produceState
        }
        val revision = ready.presentationRevision
        val albums = reader.albumCovers(revision, PREVIEW_VIEWPORT_MAX_CANDIDATES).getOrNull().orEmpty()
            .map { it.toPreviewSource(albumsEdge, cover = true) }
        val folders = reader.rootFolderCovers(revision, locale, timeZone, PREVIEW_VIEWPORT_MAX_CANDIDATES).getOrNull().orEmpty()
            .map { it.toPreviewSource(folderEdge, cover = true) }
        val timeline = reader.timelineStart(TimelineQuery(TimelineDirection.NEWEST_FIRST, timeZone), revision,
            timelineCount.coerceIn(1, PREVIEW_VIEWPORT_MAX_CANDIDATES)).getOrNull().orEmpty()
            .map { it.toPreviewSource(timelineEdge) }
        value = StartupWarmupCandidates(revision, startupWarmupOrder(albums, folders, timeline))
    }
    val current = candidates?.takeIf { ready != null && it.sources.isNotEmpty() }
    prefetch(current?.let {
        PreviewViewportDemand(it.revision, "startup:$locale:$timeZone", PreviewViewportDirection.FORWARD,
            emptyList(), it.sources, essential = true)
    }, current != null)
}

internal fun startupWarmupOrder(
    albums: List<PreviewSource>,
    folders: List<PreviewSource>,
    timeline: List<PreviewSource>,
): List<PreviewSource> {
    val start = timeline.take(PREVIEW_VIEWPORT_MAX_CANDIDATES)
    val directories = folders.take(PREVIEW_VIEWPORT_MAX_CANDIDATES - start.size)
    val covers = albums.take(PREVIEW_VIEWPORT_MAX_CANDIDATES - start.size - directories.size)
    return covers.asReversed() + directories.asReversed() + start.asReversed()
}
