package com.mudlej.mjgallery

import com.mudlej.mjgallery.domain.media.MediaCollectionMembership
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class MemoryStoryMembershipTest {
    @Test fun `Open in Viewer keeps a Favorites story inside Favorites membership`() {
        assertEquals(MediaCollectionMembership.Favorites, memoryStoryMembership(favorites = true))
    }

    @Test fun `Open in Viewer uses Timeline membership for a Memories day story`() {
        assertEquals(MediaCollectionMembership.Timeline, memoryStoryMembership(favorites = false))
    }
}
