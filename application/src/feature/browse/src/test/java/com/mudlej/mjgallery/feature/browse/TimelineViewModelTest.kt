package com.mudlej.mjgallery.feature.browse

import androidx.lifecycle.SavedStateHandle
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.feature.browse.TimelineEmptyReason
import com.mudlej.mjgallery.feature.browse.TimelineGenerationIdentity
import com.mudlej.mjgallery.feature.browse.TimelineScreenState
import com.mudlej.mjgallery.feature.browse.TimelineViewportAnchor
import com.mudlej.mjgallery.library.LibraryState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class TimelineViewModelTest {
    @Test
    fun `feature route retains the pre-move ViewModel saved-state namespace`() {
        assertEquals(
            "androidx.lifecycle.ViewModelProvider.DefaultKey:" +
                "com.mudlej.mjgallery.integration.TimelineViewModel",
            LEGACY_TIMELINE_ACTIVITY_VIEW_MODEL_KEY,
        )
        assertEquals("mj.timeline.root.TimelineViewModel", TIMELINE_ROOT_VIEW_MODEL_KEY)
    }

    @Test
    fun `library phases reduce without inferring empty from paging`() {
        assertEquals(TimelineScreenState.Bootstrapping, LibraryState.Bootstrapping.toScreenState())
        assertInstanceOf(
            TimelineScreenState.PermissionRequired::class.java,
            LibraryState.Denied(DENIED).toScreenState(),
        )
        assertEquals(
            TimelineScreenState.Empty(TimelineEmptyReason.NO_ACCESSIBLE_MEDIA, FULL),
            LibraryState.Ready(FULL, 0, 4).toScreenState(),
        )
        assertEquals(
            TimelineScreenState.Empty(TimelineEmptyReason.SELECTED_SET_EMPTY, SELECTED),
            LibraryState.Ready(SELECTED, 0, 5).toScreenState(),
        )
        assertEquals(
            TimelineScreenState.Unavailable,
            LibraryState.Ready(FULL, 0, 6, refreshFailed = true).toScreenState(),
        )
        assertEquals(
            TimelineScreenState.Unavailable,
            LibraryState.Unavailable(FULL, null).toScreenState(),
        )
    }

    @Test
    fun `reattachment waiting hides stale content but not terminal library authority`() {
        val terminalStates = listOf<TimelineScreenState>(
            TimelineScreenState.PermissionRequired(DENIED),
            TimelineScreenState.Empty(TimelineEmptyReason.NO_ACCESSIBLE_MEDIA, FULL),
            TimelineScreenState.Unavailable,
        )

        terminalStates.forEach { state ->
            assertEquals(state, timelineRouteDisplayedState(state, attachmentCanCollect = false))
        }
        assertEquals(
            TimelineScreenState.Bootstrapping,
            timelineRouteDisplayedState(
                TimelineScreenState.Content(
                    scope = FULL,
                    itemCount = 1,
                    presentationRevision = 1,
                    generationIdentity = TimelineGenerationIdentity(
                        1,
                        TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
                    ),
                    settledPlacement = null,
                ),
                attachmentCanCollect = false,
            ),
        )
    }

    @Test
    fun `complete saved MediaKey position and pixel offset round trip process state`() {
        val anchor = anchor(id = 42, revision = 9, offset = -37)
        val savedState = SavedStateHandle()
        savedState.writeTimelineAnchor(anchor)

        assertEquals(anchor, savedState.readTimelineAnchor())
        assertEquals("external_primary", savedState.get<String>(SAVED_VOLUME_NAME))
        assertEquals("IMAGE", savedState.get<String>(SAVED_KIND))
        assertEquals(42L, savedState.get<Long>(SAVED_MEDIA_STORE_ID))
        assertEquals(-37, savedState.get<Int>(SAVED_PIXEL_OFFSET))
        assertEquals(3L, savedState.get<Long>(SAVED_GENERATION_ID))
        assertEquals("NEWEST_FIRST", savedState.get<String>(SAVED_QUERY_DIRECTION))
        assertEquals("UTC", savedState.get<String>(SAVED_QUERY_TIME_ZONE))
    }

    @Test
    fun `malformed partial process state is never treated as media identity`() {
        val savedState = SavedStateHandle(
            mapOf(
                SAVED_VOLUME_NAME to "external_primary",
                SAVED_KIND to "not-a-kind",
                SAVED_MEDIA_STORE_ID to 42L,
                SAVED_TIMELINE_INSTANT to 100L,
                SAVED_DATE_ADDED to 90L,
                SAVED_PRESENTATION_REVISION to 7L,
                SAVED_PIXEL_OFFSET to 0,
            ),
        )

        assertEquals(null, savedState.readTimelineAnchor())
    }

    private fun anchor(id: Long, revision: Long, offset: Int): TimelineViewportAnchor {
        val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull())
        return TimelineViewportAnchor(
            position = TimelinePosition(100, 90, key),
            presentationRevision = revision,
            pixelOffset = offset,
            generationIdentity = TimelineGenerationIdentity(
                3L,
                TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
            ),
        )
    }

    private companion object {
        val DENIED = MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED)
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val SELECTED = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
    }
}
