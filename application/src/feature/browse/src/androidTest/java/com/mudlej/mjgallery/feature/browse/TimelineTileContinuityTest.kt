package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.*
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.util.Locale

class TimelineTileContinuityTest {
    @get:Rule val compose = createComposeRule()

    @Test fun revisionInsertionAndColumnChangePreserveUnchangedTileOwners() {
        var revision by mutableStateOf(1L)
        var columns by mutableStateOf(3)
        var keys by mutableStateOf((1L..6L).toList())
        val mounts = mutableMapOf<MediaKey, Int>()
        val disposals = mutableMapOf<MediaKey, Int>()
        compose.setContent {
            val rows = keys.mapIndexed { ordinal, id ->
                val key = MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()!!
                val tile = MediaTile(key, "$id.jpg", "image/jpeg", 100, 100, 0, 1000, 1, 1, 1)
                TimelinePageItem(tile, TimelinePosition(1000, 1, key), ordinal, revision, 0, ordinal == 0)
            }
            val days = TimelineDayIndex.Builder(revision, "UTC").apply { append(0, rows.size) }.build()
            val navigation = TimelineNavigation(days, TimelineDirection.NEWEST_FIRST, columns, 60f, 1000f,
                4f, 4f, 40f, 4f)
            MjGalleryTheme {
                TimelineRows(navigation, rememberLazyListState(), rows.size, { rows.getOrNull(it) },
                    TimelinePreview { tile, _, _, _, _ ->
                        DisposableEffect(tile.key) {
                            mounts[tile.key] = (mounts[tile.key] ?: 0) + 1
                            onDispose { disposals[tile.key] = (disposals[tile.key] ?: 0) + 1 }
                        }
                    }, Locale.US, PaddingValues(0.dp), Modifier, false)
            }
        }
        compose.runOnIdle { assertEquals(6, mounts.size); revision++ }
        compose.runOnIdle { assertEquals(6, mounts.values.sum()); assertEquals(0, disposals.values.sum()) }
        compose.runOnIdle { keys = listOf(7L) + keys; revision++ }
        compose.runOnIdle { assertEquals(7, mounts.values.sum()); assertEquals(0, disposals.values.sum()); columns = 2 }
        compose.runOnIdle { assertEquals(7, mounts.values.sum()); assertEquals(0, disposals.values.sum()) }
        compose.runOnIdle { keys = listOf(8L); revision++ }
        compose.runOnIdle { assertEquals(8, mounts.values.sum()); assertEquals(7, disposals.values.sum()) }
    }
}
