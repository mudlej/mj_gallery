package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.feature.browse.TimelineEmptyReason
import com.mudlej.mjgallery.feature.browse.TimelineScreenState
import com.mudlej.mjgallery.library.LibraryState
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

class TimelineViewModelTest {
    @Test
    fun `library phases reduce without inferring empty from paging`() {
        assertEquals(TimelineScreenState.Bootstrapping, LibraryState.Bootstrapping.toScreenState())
        assertInstanceOf(
            TimelineScreenState.PermissionRequired::class.java,
            LibraryState.Denied(DENIED).toScreenState(),
        )
        assertInstanceOf(
            TimelineScreenState.Content::class.java,
            LibraryState.Ready(FULL, itemCount = 1).toScreenState(),
        )
        assertEquals(
            TimelineScreenState.Content(FULL, refreshFailed = true),
            LibraryState.Ready(FULL, itemCount = 1, refreshFailed = true).toScreenState(),
        )
        assertEquals(
            TimelineScreenState.Empty(TimelineEmptyReason.NO_ACCESSIBLE_MEDIA, FULL),
            LibraryState.Ready(FULL, itemCount = 0).toScreenState(),
        )
        assertEquals(
            TimelineScreenState.Empty(TimelineEmptyReason.SELECTED_SET_EMPTY, SELECTED),
            LibraryState.Ready(SELECTED, itemCount = 0).toScreenState(),
        )
        assertEquals(
            TimelineScreenState.Unavailable,
            LibraryState.Ready(FULL, itemCount = 0, refreshFailed = true).toScreenState(),
        )
        assertEquals(
            TimelineScreenState.Unavailable,
            LibraryState.Unavailable(FULL, null).toScreenState(),
        )
    }

    private companion object {
        val DENIED = MediaAccessScope(MediaGrant.DENIED, MediaGrant.DENIED)
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val SELECTED = MediaAccessScope(MediaGrant.SELECTED, MediaGrant.SELECTED)
    }
}
