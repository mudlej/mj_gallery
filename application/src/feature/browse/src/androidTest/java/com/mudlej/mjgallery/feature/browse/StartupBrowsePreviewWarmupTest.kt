package com.mudlej.mjgallery.feature.browse

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import arrow.core.right
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.LibraryVisibility
import com.mudlej.mjgallery.library.StartupPreviewWarmupReader
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.media.PreviewViewportDemand
import com.mudlej.mjgallery.preferences.AppPreferences
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StartupBrowsePreviewWarmupTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun readyLibraryWarmsEveryCoverAndTheTimelineStartAsOneEssentialDemandEvenWhileRefreshing() {
        val scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val visibility = LibraryVisibility(1, mapOf("external_primary" to "v1"))
        val state = mutableStateOf<LibraryState>(LibraryState.Ready(scope, 3, 7, refreshing = true, visibility = visibility))
        val requests = CopyOnWriteArrayList<PreviewViewportDemand>()
        val timelineLimits = CopyOnWriteArrayList<Int>()
        val reader = object : StartupPreviewWarmupReader {
            override suspend fun albumCovers(revision: Long, limit: Int) = (1L..150L).map(::media).right()
            override suspend fun rootFolderCovers(revision: Long, localeTag: String, timeZoneId: String, limit: Int) =
                (1_001L..1_040L).map(::media).right()
            override suspend fun timelineStart(query: TimelineQuery, revision: Long, limit: Int) =
                (2_001L until 2_001L + limit).map(::media).also {
                    assertEquals(TimelineDirection.NEWEST_FIRST, query.direction)
                    timelineLimits += limit
                }.right()
        }
        val preferences = AppPreferences()
        var density = 0f
        compose.setContent {
            density = LocalDensity.current.density
            StartupBrowsePreviewWarmup(state.value, preferences, 1_080, 2_000, reader,
                PreviewPrefetchLifecycle { demand, eligible -> if (eligible && demand != null) requests += demand })
        }
        compose.waitUntil(5_000) { requests.isNotEmpty() }
        val demand = requests.last()
        val timelineCount = timelineStartTileCount(1_080, 2_000, density, preferences)
        assertTrue(demand.essential)
        assertEquals(7L, demand.generationId)
        assertEquals(listOf(timelineCount), timelineLimits)
        assertEquals(150 + 40 + timelineCount, demand.candidates.size)
        assertEquals((150L downTo 1L) + (1_040L downTo 1_001L) + (2_000L + timelineCount downTo 2_001L),
            demand.candidates.map { it.key.mediaStoreId })
        assertTrue(demand.candidates.take(150).all { it.cover && it.actualEdgePx == albumsCoverEdgePx(1_080, density, preferences) })
        assertTrue(demand.candidates.drop(150).take(40).all { it.cover && it.actualEdgePx == folderCoverEdgePx(density) })
        assertTrue(demand.candidates.drop(190).all { !it.cover && it.actualEdgePx == timelineTileEdgePx(1_080, density, preferences) })

        compose.runOnIdle { state.value = LibraryState.Ready(scope, 3, 8, visibility = visibility) }
        compose.waitUntil(5_000) { requests.last().generationId == 8L }
        assertEquals(demand.candidates, requests.last().candidates)
    }

    private fun media(id: Long) = MediaTile(
        requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
        "$id.jpg", "image/jpeg", 100, 100, 0, 1_000, 1, 1, 100,
    )
}
