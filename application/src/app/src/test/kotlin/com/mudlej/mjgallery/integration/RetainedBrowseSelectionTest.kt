package com.mudlej.mjgallery.integration

import android.content.ComponentCallbacks2
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.navigation.RootKey
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RetainedBrowseSelectionTest {
    private val timeline = RootKey(RootDestination.TIMELINE) to "timeline-entry"
    private val albums = RootKey(RootDestination.ALBUMS) to "albums-entry"
    private val folders = RootKey(RootDestination.FOLDERS) to "folders-entry"
    private val memories = RootKey(RootDestination.MEMORIES) to "memories-entry"

    @Test fun retainsEveryVisitedBrowseRootAndOneDrillIn() {
        val album = AlbumKey(AlbumId("external_primary", "DCIM/Camera/")) to "album-entry"
        val selection = RetainedBrowseSelection().next(timeline, 0).next(albums, 0).next(album, 0)
            .next(albums, 0).next(folders, 0)
        assertEquals(setOf("timeline-entry", "albums-entry", "album-entry"), selection.retainedKeys)
        assertEquals(setOf("albums-entry", "folders-entry", "album-entry"), selection.next(timeline, 0).retainedKeys)
    }

    @Test fun searchIsKeptBehindTheAlbumItOpens() {
        val search = com.mudlej.mjgallery.navigation.SearchKey to "search-entry"
        val album = AlbumKey(AlbumId("external_primary", "DCIM/Camera/")) to "album-entry"
        val onSearch = RetainedBrowseSelection().next(timeline, 0).next(search, 0)
        assertEquals(setOf("timeline-entry"), onSearch.retainedKeys)
        assertEquals(setOf("timeline-entry", "search-entry"), onSearch.next(album, 0).retainedKeys)
    }

    @Test fun memoriesKeepsTheVisitedRoots() {
        val selection = RetainedBrowseSelection().next(timeline, 0).next(albums, 0).next(memories, 0)
        assertEquals(setOf("timeline-entry", "albums-entry"), selection.retainedKeys)
        assertEquals(selection, selection.next(memories, 0))
        assertEquals(setOf("albums-entry"), selection.next(timeline, 0).retainedKeys)
    }

    @Test fun replacementEntryInvalidatesTheOldPresentation() {
        val replacement = timeline.first to "replacement-entry"
        val next = RetainedBrowseSelection().next(timeline, 0).next(albums, 0).next(replacement, 0)
        assertEquals(setOf("albums-entry"), next.retainedKeys)
        assertEquals(replacement, next.current)
    }

    @Test fun releaseClearsEverything() {
        val selection = RetainedBrowseSelection().next(timeline, 0).next(albums, 0).next(folders, 0)
        val released = selection.next(folders, 1)
        assertTrue(released.retainedKeys.isEmpty())
        assertNull(released.previous)
    }

    @Test fun onlyMemoryPressureReleases() {
        @Suppress("DEPRECATION")
        val released = listOf(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE, ComponentCallbacks2.TRIM_MEMORY_COMPLETE)
        @Suppress("DEPRECATION")
        val kept = listOf(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE, ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        released.forEach { assertTrue(releasesRetention(it), "level $it") }
        kept.forEach { assertFalse(releasesRetention(it), "level $it") }
    }
}
