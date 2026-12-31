package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.preferences.GridSetting
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import com.mudlej.mjgallery.preferences.maximumColumns
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class TimelineGridResolverTest {
    @Test
    fun `grid profile changes at six hundred dp`() {
        assertEquals(TimelineGridProfile.COMPACT, resolveTimelineGridProfile(599.99f))
        assertEquals(TimelineGridProfile.EXPANDED, resolveTimelineGridProfile(600f))
    }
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
    fun `automatic columns preserve compact expanded and narrow safe results`() {
        assertEquals(3, columns(320f, TimelineGridProfile.COMPACT))
        assertEquals(5, columns(600f, TimelineGridProfile.COMPACT))
        assertEquals(8, columns(1000f, TimelineGridProfile.EXPANDED))
        assertEquals(10, columns(1600f, TimelineGridProfile.EXPANDED))
        assertEquals(1, columns(60f, TimelineGridProfile.EXPANDED))
    }

    @Test
    fun `profile caps and invalid fixed choices remain explicit`() {
        assertEquals(5, columns(4000f, TimelineGridProfile.COMPACT))
        assertEquals(10, columns(4000f, TimelineGridProfile.EXPANDED))
        assertThrows(IllegalArgumentException::class.java) {
            TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.SIX,
            )
        }
    }

    @Test
    fun `album photos accept every saved column count on both screen sizes`() {
        for (profile in TimelineGridProfile.entries) for (density in MediaGridDensity.entries) {
            val choice = TimelineGridColumnChoice.valueOf(density.name)
            val configuration = albumContentGridConfiguration(profile, choice)
            val expected = density.columns ?: profile.maximumColumns

            assertEquals(expected, resolveTimelineColumnCount(4000f, configuration), "$profile $density")
            assertEquals(10, resolveTimelineMaximumColumnCount(4000f, configuration), "$profile $density")
        }
    }

    @Test
    fun `album photos show as many columns as fit a phone and automatic matches the Timeline`() {
        val phone = TimelineGridProfile.COMPACT
        assertEquals(6, resolveTimelineColumnCount(411f, albumContentGridConfiguration(phone, TimelineGridColumnChoice.SIX)))
        assertEquals(8, resolveTimelineColumnCount(411f, albumContentGridConfiguration(phone, TimelineGridColumnChoice.TEN)))
        for (width in listOf(320f, 411f, 599f)) assertEquals(columns(width, phone),
            resolveTimelineColumnCount(width, albumContentGridConfiguration(phone, TimelineGridColumnChoice.AUTOMATIC)))
    }

    @Test
    fun `the highest column count in Settings is what each grid shows`() {
        val phone = TimelineGridProfile.COMPACT
        val ten = MediaGridConfiguration(MediaGridDensity.TEN)
        for (width in 320..599) {
            fun offered(surface: MediaGridSurface?) = GridSetting(surface, null, null).maximumColumns(phone, width)
            assertEquals(offered(null), columns(width.toFloat(), phone, TimelineGridColumnChoice.FIVE), "$width")
            assertEquals(offered(MediaGridSurface.ALBUM_CONTENT),
                resolveTimelineColumnCount(width.toFloat(), albumContentGridConfiguration(phone, TimelineGridColumnChoice.TEN)), "$width")
            assertEquals(offered(MediaGridSurface.FOLDER_MEDIA), resolveMediaGridColumnCount(width.toFloat(), ten), "$width")
            assertEquals(offered(MediaGridSurface.ALBUMS), resolveMediaGridColumnCount(width.toFloat(), ten,
                ALBUM_GRID_SIDE_PADDING_DP.toFloat(), ALBUM_GRID_GAP_DP.toFloat()), "$width")
        }
    }

    @Test
    fun `saveable media keys distinguish every stable identity term`() {
        val identities = listOf(
            key("external_primary", MediaKind.IMAGE, 42),
            key("0123-4567", MediaKind.IMAGE, 42),
            key("external_primary", MediaKind.VIDEO, 42),
        )

        assertEquals(3, identities.map(::timelineTileSaveableKey).toSet().size)
    }

    @Test
    fun `settled tile edge uses the largest actual integer grid slot`() {
        assertEquals(
            115,
            resolveTimelineTileEdgePx(
                availableWidthPx = 360,
                columns = 3,
                horizontalPaddingPx = 4,
                itemGapPx = 4,
            ),
        )
        assertEquals(
            48,
            resolveTimelineTileEdgePx(
                availableWidthPx = 264,
                columns = 5,
                horizontalPaddingPx = 4,
                itemGapPx = 4,
            ),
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

    private fun key(volume: String, kind: MediaKind, id: Long): MediaKey =
        requireNotNull(MediaKey.create(volume, kind, id).getOrNull())
}
