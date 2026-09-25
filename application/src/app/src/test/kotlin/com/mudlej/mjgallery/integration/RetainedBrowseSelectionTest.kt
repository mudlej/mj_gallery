package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.RootKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class RetainedBrowseSelectionTest {
    @Test fun retainsOnlyTheLastBrowsePresentationAcrossMemories() {
        val timeline = RootKey(RootDestination.TIMELINE) to "timeline-entry"
        val memories = RootKey(RootDestination.MEMORIES) to "memories-entry"
        val albums = RootKey(RootDestination.ALBUMS) to "albums-entry"
        val timelineSelected = RetainedBrowseSelection().next(timeline, 0)
        val memoriesSelected = timelineSelected.next(memories, 0)
        assertEquals(timeline, memoriesSelected.previous)
        assertEquals(memoriesSelected, memoriesSelected.next(memories, 0))
        assertNull(memoriesSelected.next(albums, 0).previous)
        assertNull(memoriesSelected.next(memories, 1).previous)
    }

    @Test fun replacementEntryInvalidatesTheOldPresentation() {
        val timeline = RootKey(RootDestination.TIMELINE)
        val original = timeline to "original-entry"
        val replacement = timeline to "replacement-entry"
        val next = RetainedBrowseSelection().next(original, 0).next(replacement, 0)
        assertEquals(original, next.previous)
        assertEquals(replacement, next.current)
        assertNull(next.next(replacement, 1).previous)
    }
}
