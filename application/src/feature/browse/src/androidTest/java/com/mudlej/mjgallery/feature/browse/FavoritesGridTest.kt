package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.rememberMjHeaderScroll
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.preferences.MediaGridDensity
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FavoritesGridTest {
    @get:Rule val compose = createComposeRule()

    private val tiles = (0L until 200L).map { id ->
        MediaTile(key(id), "fav-$id.jpg", "image/jpeg", 40, 40, 0, 1_700_000_000_000L - id * 1_000, 1, 1, 10)
    }

    @Test fun anOffsetLargerThanTheCurrentTileStillPlacesTheGrid() {
        val anchor = tiles[60]
        val placed = show(FavoritesPresentation(generation = 3, anchor = anchor.position(), pixelOffset = -5_000), anchor.key)
        compose.waitUntil(5_000) { placed.isNotEmpty() }
        compose.onNodeWithTag("favorite-mark").assertExists()
    }

    @Test fun aReturnedTileOutsideTheRestoredViewportIsScrolledIntoView() {
        val returned = tiles[150]
        val placed = show(FavoritesPresentation(generation = 4, anchor = tiles[0].position(), returnKey = returned.key),
            returned.key)
        compose.waitUntil(5_000) { placed.isNotEmpty() }
        compose.runOnIdle { assertEquals(listOf(4L to true), placed) }
        val tile = compose.onNodeWithTag("favorite-mark").fetchSemanticsNode().boundsInRoot
        val host = compose.onNodeWithTag("favorites-host").fetchSemanticsNode().boundsInRoot
        val grid = compose.onNodeWithTag("favorites-grid").fetchSemanticsNode().boundsInRoot
        assertTrue("The returned tile must start inside the grid, was $tile in $grid", tile.top >= grid.top - 1f)
        assertTrue("The returned tile must end inside the page, was $tile in $host", tile.bottom <= host.bottom + 1f)
    }

    @Test fun lastViewedTileShowsLabelAndSpokenState() {
        val target = tiles[0]
        val placed = show(FavoritesPresentation(generation = 5, anchor = target.position(), pixelOffset = 0),
            target.key, lastViewed = target.key)
        compose.waitUntil(5_000) { placed.isNotEmpty() }
        compose.onNodeWithTag("timeline-last-viewed", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("last viewed", substring = true).assertExists()
    }

    private fun show(initial: FavoritesPresentation, marked: MediaKey, lastViewed: MediaKey? = null): List<Pair<Long, Boolean>> {
        val state = mutableStateOf(initial)
        val placed = mutableListOf<Pair<Long, Boolean>>()
        compose.setContent {
            CompositionLocalProvider(LocalLastViewedMedia provides remember { mutableStateOf(lastViewed) }) {
                MaterialTheme {
                    val items = remember { flowOf(PagingData.from(tiles)) }.collectAsLazyPagingItems()
                    Box(Modifier.size(360.dp, 640.dp).testTag("favorites-host")) {
                        FavoritesGrid(state.value, items, TimelinePreview { media, label, _, _, modifier ->
                            Box((if (media.key == marked) modifier.testTag("favorite-mark") else modifier)
                                .semantics { contentDescription = label })
                        }, { MediaGridDensity.FOUR }, null, 0f, rememberMjHeaderScroll(),
                            onPlaced = { generation, shown ->
                                placed += generation to shown
                                state.value = state.value.copy(positioned = true)
                            }, onAnchor = { _, _ -> }, modifier = Modifier)
                    }
                }
            }
        }
        return placed
    }

    private fun MediaTile.position() = TimelinePosition(timelineInstant, dateAdded, key)

    private fun key(id: Long) = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id + 1).getOrNull())
}
