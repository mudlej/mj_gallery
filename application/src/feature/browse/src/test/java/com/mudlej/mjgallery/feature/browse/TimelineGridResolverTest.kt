package com.mudlej.mjgallery.feature.browse

import androidx.paging.ItemSnapshotList
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import java.time.ZoneOffset
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class TimelineGridResolverTest {
    @Test
    fun `safe edge equation admits exactly each fixed choice`() {
        (2..TimelineGridProfile.EXPANDED.maximumColumns).forEach { columns ->
            val profile = if (columns <= TimelineGridProfile.COMPACT.maximumColumns) {
                TimelineGridProfile.COMPACT
            } else {
                TimelineGridProfile.EXPANDED
            }
            val exactWidth =
                2f * TIMELINE_GRID_HORIZONTAL_PADDING_DP +
                    columns * TIMELINE_GRID_SAFE_EDGE_DP +
                    (columns - 1) * TIMELINE_GRID_ITEM_GAP_DP
            val choice = requireNotNull(TimelineGridColumnChoice.fixed(columns))

            assertEquals(columns, columns(exactWidth, profile, choice))
            assertEquals(columns - 1, columns(exactWidth - 0.01f, profile, choice))
        }
    }

    @Test
    fun `automatic columns preserve accepted compact and expanded results`() {
        assertEquals(3, columns(320f, TimelineGridProfile.COMPACT))
        assertEquals(3, columns(360f, TimelineGridProfile.COMPACT))
        assertEquals(5, columns(600f, TimelineGridProfile.COMPACT))
        assertEquals(8, columns(1000f, TimelineGridProfile.EXPANDED))
        assertEquals(10, columns(1600f, TimelineGridProfile.EXPANDED))
        assertEquals(2, columns(120f, TimelineGridProfile.EXPANDED))
        assertEquals(1, columns(60f, TimelineGridProfile.EXPANDED))
    }

    @Test
    fun `profile caps and pathological widths remain safe`() {
        assertEquals(5, columns(4000f, TimelineGridProfile.COMPACT))
        assertEquals(10, columns(4000f, TimelineGridProfile.EXPANDED))
        assertEquals(1, columns(0f, TimelineGridProfile.COMPACT))
        assertEquals(1, columns(1f, TimelineGridProfile.EXPANDED))
    }

    @Test
    fun `fixed choices remain exact when safe and reject the wrong profile`() {
        TimelineGridColumnChoice.entries
            .filter { it.columns != null && it.isValidFor(TimelineGridProfile.COMPACT) }
            .forEach { choice ->
                assertEquals(choice.columns, columns(1000f, TimelineGridProfile.COMPACT, choice))
            }
        TimelineGridColumnChoice.entries
            .filter { it.columns != null && it.isValidFor(TimelineGridProfile.EXPANDED) }
            .forEach { choice ->
                assertEquals(choice.columns, columns(2000f, TimelineGridProfile.EXPANDED, choice))
            }
        assertThrows(IllegalArgumentException::class.java) {
            TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.SIX,
            )
        }
    }
    @Test
    fun `replacement snapshot resolver counts day headers and stable keys`() {
        val firstDay = 1_700_006_400_000L
        val secondDay = firstDay - 86_400_000L
        val first = tile(1, firstDay)
        val inserted = tile(9, firstDay)
        val focal = tile(2, firstDay)
        val nextDay = tile(3, secondDay)
        val snapshot = ItemSnapshotList(
            placeholdersBefore = 0,
            placeholdersAfter = 0,
            items = listOf(first, inserted, focal, nextDay),
        )

        assertEquals(
            3,
            resolveTimelineReplacementLazyIndex(
                snapshot = snapshot,
                start = 0,
                end = snapshot.size,
                key = timelineTileSaveableKey(focal),
                zone = ZoneOffset.UTC,
            ),
        )
        assertEquals(
            1,
            resolveTimelineReplacementLazyIndex(
                snapshot = snapshot,
                start = 3,
                end = snapshot.size,
                key = timelineTileSaveableKey(nextDay),
                zone = ZoneOffset.UTC,
            ),
        )
        assertEquals(
            null,
            resolveTimelineReplacementLazyIndex(
                snapshot = snapshot,
                start = 0,
                end = snapshot.size,
                key = timelineTileSaveableKey(tile(99, firstDay)),
                zone = ZoneOffset.UTC,
            ),
        )
    }

    private fun tile(id: Long, timelineInstant: Long): MediaTile {
        val key = requireNotNull(
            MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull(),
        )
        return MediaTile(
            key,
            id.toString(),
            "image/jpeg",
            10,
            10,
            0,
            timelineInstant,
            1,
            1,
            1,
        )
    }


    private fun columns(
        widthDp: Float,
        profile: TimelineGridProfile,
        choice: TimelineGridColumnChoice = TimelineGridColumnChoice.AUTOMATIC,
    ): Int = resolveTimelineColumnCount(
        availableWidthDp = widthDp,
        configuration = TimelineGridConfiguration(profile, choice),
    )
}
