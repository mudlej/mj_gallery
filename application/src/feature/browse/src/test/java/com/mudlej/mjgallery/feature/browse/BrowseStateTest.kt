package com.mudlej.mjgallery.feature.browse
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile

import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class BrowseStateTest {
    @Test
    fun `grid cannot expose zero columns`() {
        assertThrows(IllegalArgumentException::class.java) {
            BrowseState<String>(
                root = BrowseRoot.TIMELINE,
                layout = BrowseLayout.GRID,
                content = BrowseContent.Empty(BrowseEmptyReason.NO_ACCESSIBLE_MEDIA),
                gridColumns = 0,
            )
        }
    }

    @Test
    fun `automatic timeline columns preserve density with profile caps`() {
        assertEquals(3, columns(320f, TimelineGridProfile.COMPACT))
        assertEquals(3, columns(360f, TimelineGridProfile.COMPACT))
        assertEquals(5, columns(600f, TimelineGridProfile.COMPACT))
        assertEquals(8, columns(1000f, TimelineGridProfile.EXPANDED))
        assertEquals(10, columns(1600f, TimelineGridProfile.EXPANDED))
        assertEquals(2, columns(120f, TimelineGridProfile.EXPANDED))
        assertEquals(1, columns(60f, TimelineGridProfile.EXPANDED))
    }

    @Test
    fun `fixed timeline columns honor exact profile and safety boundaries`() {
        TimelineGridColumnChoice.entries
            .filter { it.columns != null && it.isValidFor(TimelineGridProfile.COMPACT) }
            .forEach { choice ->
                assertEquals(
                    choice.columns,
                    columns(1000f, TimelineGridProfile.COMPACT, choice),
                )
            }
        TimelineGridColumnChoice.entries
            .filter { it.columns != null && it.isValidFor(TimelineGridProfile.EXPANDED) }
            .forEach { choice ->
                assertEquals(
                    choice.columns,
                    columns(2000f, TimelineGridProfile.EXPANDED, choice),
                )
            }
        assertEquals(
            2,
            columns(120f, TimelineGridProfile.EXPANDED, TimelineGridColumnChoice.TEN),
        )
        assertThrows(IllegalArgumentException::class.java) {
            TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.SIX,
            )
        }
    }

    @Test
    fun `focus resolver preserves exact identity at its current ordinal`() {
        val sections = sections("survivor", "before", "after")

        assertEquals(
            BrowseFocusAnchor("survivor", 0),
            resolveBrowseFocusAnchor(BrowseFocusAnchor("survivor", 2), sections),
        )
    }

    @Test
    fun `focus resolver uses deterministic nearest surviving ordinal when identity is missing`() {
        val sections = sections("first", "last")

        assertEquals(
            BrowseFocusAnchor("last", 1),
            resolveBrowseFocusAnchor(BrowseFocusAnchor("removed", 1), sections),
        )
        assertEquals(
            BrowseFocusAnchor("last", 1),
            resolveBrowseFocusAnchor(BrowseFocusAnchor("removed", 8), sections),
        )
        assertEquals(
            BrowseFocusAnchor("first", 0),
            resolveBrowseFocusAnchor(BrowseFocusAnchor("removed", 0), sections),
        )
        assertNull(
            resolveBrowseFocusAnchor(
                BrowseFocusAnchor("removed", 0),
                emptyList<BrowseSection<String>>(),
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

    private fun sections(vararg stableIds: String): List<BrowseSection<String>> = listOf(
        BrowseSection(
            stableId = "section",
            heading = "Section",
            entries = stableIds.map { stableId ->
                BrowseEntry.Media(
                    mediaKey = stableId,
                    stableId = stableId,
                    title = stableId,
                    subtitle = null,
                    preview = null,
                    accessibilityDescription = stableId,
                )
            },
        ),
    )
}
