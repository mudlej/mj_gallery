package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AlbumStartPlacementTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun firstOpenKeepsInitialDayHeaderVisibleWhenContentExceedsViewport() {
        val album = AlbumId("external_primary", "Pictures/Tall/")
        val identity = AlbumContentIdentity(1, 1, album, ZoneId.systemDefault().id)
        val today = LocalDate.now().toEpochDay()
        val values = (0 until 60).map { ordinal ->
            val id = ordinal + 1L
            val key = requireNotNull(
                MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull(),
            )
            val instant = 100_000L - ordinal
            val tile = MediaTile(
                key,
                "$id.jpg",
                "image/jpeg",
                10,
                10,
                0,
                instant,
                instant / 1_000,
                1,
                1,
            )
            AlbumMediaPagingItem(
                identity,
                TimelinePageItem(
                    tile,
                    TimelinePosition(instant, instant / 1_000, key),
                    ordinal,
                    1,
                    today,
                    ordinal == 0,
                ),
            )
        }
        val acknowledged = CopyOnWriteArrayList<AlbumMediaAnchor>()
        compose.setContent {
            val items = remember { flowOf(PagingData.from(values)) }.collectAsLazyPagingItems()
            MjGalleryTheme {
                Box(Modifier.height(500.dp)) {
                    AlbumDetailScreen(
                        album,
                        AlbumDetailScreenState.Content(
                            album,
                            MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL),
                            values.size,
                            identity,
                            AlbumMediaAnchor(values.first().item.position, 0, 0, identity),
                            AlbumDetailPlacement.START_GROUP_HEADER,
                            false,
                        ),
                        items,
                        identity,
                        TimelinePreview { _, _, _, _, _ -> },
                        {},
                        {},
                        {},
                        acknowledged::add,
                    )
                }
            }
        }

        compose.waitUntil(5_000) { acknowledged.isNotEmpty() }
        compose.onNodeWithText("Today").assertIsDisplayed()
        compose.onNodeWithContentDescription("1.jpg", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("60.jpg", substring = true).assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(values.first().item.media.key, acknowledged.first().position.key)
        }
    }
}
