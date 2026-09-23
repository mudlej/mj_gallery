package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalConfiguration
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.library.AlbumReader
import com.mudlej.mjgallery.library.FolderEntry
import com.mudlej.mjgallery.library.FolderQuery
import com.mudlej.mjgallery.library.FolderReader
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.PreviewSource
import com.mudlej.mjgallery.media.PreviewViewportDemand
import com.mudlej.mjgallery.media.PreviewViewportDirection
import java.util.TimeZone

@Composable
fun StartupBrowsePreviewWarmup(
    libraryState: LibraryState,
    selectedRoot: RootDestination,
    atRoot: Boolean,
    albums: AlbumReader,
    folders: FolderReader,
    prefetch: PreviewPrefetchLifecycle,
) {
    val ready = (libraryState as? LibraryState.Ready)?.takeIf {
        it.itemCount > 0 && it.presentationRevision > 0 && !it.refreshing && atRoot
    }
    val locale = LocalConfiguration.current.locales[0].toLanguageTag()
    val timeZone = TimeZone.getDefault().id
    val catalog by produceState(emptyList<PreviewSource>(), ready?.presentationRevision, ready?.visibility, selectedRoot) {
        value = emptyList()
        if (ready != null && selectedRoot != RootDestination.ALBUMS) {
            val opened = albums.openCatalog().getOrNull()?.takeIf { it.presentationRevision == ready.presentationRevision }
            value = opened?.initialItems?.take(12)?.map { it.summary.cover.toPreviewSource(FAR_PREVIEW_EDGE_PX) }.orEmpty()
        }
    }
    val directoryCovers by produceState(emptyList<PreviewSource>(), ready?.presentationRevision, ready?.visibility,
        selectedRoot, locale, timeZone) {
        value = emptyList()
        if (ready != null && selectedRoot != RootDestination.FOLDERS) {
            value = ready.visibility?.volumeVersions?.keys.orEmpty().sorted().take(2).flatMap { volume ->
                folders.open(FolderQuery(FolderId(volume, ""), locale, timeZone)).getOrNull()
                    ?.takeIf { it.presentationRevision == ready.presentationRevision }
                    ?.initialItems?.mapNotNull { (it.entry as? FolderEntry.Directory)?.cover }
                    ?.take(12)?.map { it.toPreviewSource(FAR_PREVIEW_EDGE_PX) }.orEmpty()
            }.take(20)
        }
    }
    prefetch(startupDemand(ready, "startup-albums", catalog), ready != null && selectedRoot != RootDestination.ALBUMS)
    prefetch(startupDemand(ready, "startup-folders:$locale", directoryCovers), ready != null && selectedRoot != RootDestination.FOLDERS)
}

private fun startupDemand(ready: LibraryState.Ready?, query: String, candidates: List<PreviewSource>): PreviewViewportDemand? =
    if (ready == null || candidates.isEmpty()) null else PreviewViewportDemand(
        ready.presentationRevision, query, PreviewViewportDirection.FORWARD, emptyList(), candidates)
