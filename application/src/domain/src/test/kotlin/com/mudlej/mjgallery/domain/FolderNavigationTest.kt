package com.mudlej.mjgallery.domain

import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.navigation.FolderRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.isValidForRoot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test

class FolderNavigationTest {
    @Test fun exactSegmentsAndDeepStacksRoundTrip() {
        val path = "Pictures/Trips/2026/September/Day 1/100%_original/"
        val leaf = FolderId("external_primary", path)
        val chain = generateSequence(leaf) { it.parent }.toList().asReversed()
        val routes: List<SecondaryRouteDescriptor> = chain.map(::FolderRouteDescriptor)
        assertTrue(routes.isValidForRoot(RootDestination.FOLDERS))
        assertEquals(routes, Json.decodeFromString<List<SecondaryRouteDescriptor>>(Json.encodeToString(routes)))
        assertEquals("100%_original", leaf.name)
        assertEquals(path, leaf.relativePath)
        assertFalse(routes.isValidForRoot(RootDestination.ALBUMS))
        assertFalse(routes.drop(1).isValidForRoot(RootDestination.FOLDERS))
        assertFalse((routes.take(1) + routes.drop(2)).isValidForRoot(RootDestination.FOLDERS))
        assertFalse((routes + SettingsRouteDescriptor).isValidForRoot(RootDestination.FOLDERS))
    }

    @Test fun VolumeAndProviderSpellingNeverMerge() {
        val a = FolderId("external_primary", "Pictures/A/")
        assertNotEquals(a, a.copy(volumeName = "card"))
        assertNotEquals(a, a.copy(relativePath = "Pictures/a/"))
        assertNotEquals(a, a.copy(relativePath = "Pictures/A"))
        assertEquals(FolderId("external_primary", "Pictures/"), a.parent)
        assertNull(a.parent?.parent)
        assertEquals("/", FolderId("card", "/").name)
        assertFalse(listOf(FolderRouteDescriptor(a.parent!!), FolderRouteDescriptor(a.copy(volumeName = "card")))
            .isValidForRoot(RootDestination.FOLDERS))
    }
}
