package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.LocalPreviewDemandActive
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.PreviewViewportDemand
import com.mudlej.mjgallery.media.PreviewViewportDirection
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun AlbumEntryWarmupEffect(
    grid: LazyGridState,
    values: List<AlbumCatalogPagingItem>,
    identity: AlbumCatalogIdentity,
    eligible: Boolean,
    prefetch: PreviewPrefetchLifecycle,
    firstPage: suspend (AlbumId, Long) -> List<MediaTile>,
) {
    val active = LocalPreviewDemandActive.current
    var visible by remember(identity) { mutableStateOf(emptyList<AlbumId>()) }
    LaunchedEffect(grid, values, identity, eligible, active) {
        if (!eligible || !active) { visible = emptyList(); return@LaunchedEffect }
        snapshotFlow {
            grid.layoutInfo.visibleItemsInfo.mapNotNull { info ->
                values.getOrNull(info.index)?.takeIf { value ->
                    value.identity == identity && value.item.summary.id.stableKey() == info.key
                }?.item?.summary?.id
            }.distinct().take(8)
        }.distinctUntilChanged().collect { visible = it }
    }
    visible.forEach { album -> key(album) {
        val media by produceState(emptyList<MediaTile>(), album, identity, eligible, active) {
            if (eligible && active) value = firstPage(album, identity.presentationRevision).take(60)
        }
        val demand = media.takeIf { it.isNotEmpty() }?.let { page ->
            PreviewViewportDemand(identity.generationId, "album-entry:${album.stableKey()}",
                PreviewViewportDirection.FORWARD, emptyList(),
                page.map { it.toPreviewSource(FAR_PREVIEW_EDGE_PX) })
        }
        prefetch(demand, eligible && active)
    } }
}
