package com.mudlej.mjgallery.feature.browse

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
    fun `timeline columns keep compact phones dense and narrow hinges touch safe`() {
        assertEquals(3, resolveTimelineColumnCount(320f))
        assertEquals(3, resolveTimelineColumnCount(360f))
        assertEquals(5, resolveTimelineColumnCount(600f))
        assertEquals(2, resolveTimelineColumnCount(120f))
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
