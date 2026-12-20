package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SearchRouteDescriptor
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.FolderKey
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SearchKey
import com.mudlej.mjgallery.navigation.SettingsKey
import com.mudlej.mjgallery.preferences.AppPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SearchNavigationTest {
    private val timeline = RootKey(RootDestination.TIMELINE)
    private val album = AlbumKey(AlbumId("external_primary", "DCIM/Camera/"))
    private val trips = FolderKey(FolderId("external_primary", "Pictures/Trips/"))
    private val rome = FolderKey(FolderId("external_primary", "Pictures/Trips/Rome/"))

    @Test fun missingShortcutAncestorReturnsToFoldersRoot() {
        val root = RootKey(RootDestination.FOLDERS)
        val shortcut = FolderKey(FolderId("external_primary", "Pictures/Trips/"), fromShortcut = true)
        val child = FolderKey(FolderId("external_primary", "Pictures/Trips/Rome/"))
        val stack = listOf(root, shortcut, child)
        assertEquals(1, stack.folderResolutionIndex(shortcut.folder))
        assertEquals(0, stack.folderResolutionIndex(FolderId("external_primary", "Pictures/")))
        assertEquals(0, stack.folderResolutionIndex(null))
    }

    @Test fun `search is never written to DataStore, so a cold start opens the root`() {
        for (stack in listOf(listOf(timeline, SearchKey), listOf(timeline, SearchKey, album), listOf(timeline, SearchKey, trips, rome))) {
            val request = NavigationRequest(stack)
            assertEquals(SearchRouteDescriptor, request.secondaryRoutes.first())
            assertEquals(emptyList<Any>(), request.savedRoutes)
            assertEquals(RootDestination.TIMELINE, request.selectedRoot)
        }
        val stored = AppPreferences(selectedRoot = RootDestination.ALBUMS, secondaryRoutes = listOf(SearchRouteDescriptor))
        assertEquals(listOf(RootKey(RootDestination.ALBUMS)), stored.restoredNavigationKeys())
    }

    @Test fun `recreation and process death keep the search stack from Navigation saved state`() {
        val coldStart = AppPreferences(selectedRoot = RootDestination.FOLDERS)
        val saved = listOf(RootKey(RootDestination.FOLDERS), SearchKey, trips)
        assertNull(reconcileRestoredNavigation(saved, coldStart))
        assertTrue(sameSavedNavigation(saved, coldStart.launchNavigationKeys(freshLaunch = false)))
        assertNull(reconcileRestoredNavigation(listOf(RootKey(RootDestination.FOLDERS)), coldStart))
    }

    @Test fun `the transition owner admits search only from the browse roots`() {
        val requests = mutableListOf<NavigationRequest>()
        for (root in RootDestination.entries) {
            requests.clear()
            NavigationTransitionOwner(listOf(RootKey(root))) { request, _ -> requests += request }.push(SearchKey)
            val admitted = root in setOf(RootDestination.TIMELINE, RootDestination.ALBUMS, RootDestination.FOLDERS)
            assertEquals(if (admitted) listOf(listOf(RootKey(root), SearchKey)) else emptyList<List<AppNavKey>>(),
                requests.map { it.stack }, "$root")
        }
        for (stack in listOf(listOf(timeline, SettingsKey), listOf(RootKey(RootDestination.ALBUMS), album),
            listOf(timeline, SearchKey))) {
            requests.clear()
            NavigationTransitionOwner(stack) { request, _ -> requests += request }.push(SearchKey)
            assertTrue(requests.isEmpty(), "$stack")
        }
        requests.clear()
        NavigationTransitionOwner(listOf(timeline, SearchKey)) { request, _ -> requests += request }.push(rome)
        assertEquals(listOf(timeline, SearchKey, rome), requests.single().stack)
    }

    @Test fun `a vanished folder resolves to its ancestor in the stack, else to the search it came from`() {
        val underSearch = listOf(timeline, SearchKey, trips, rome)
        assertEquals(2, underSearch.folderResolutionIndex(trips.folder))
        assertEquals(1, underSearch.folderResolutionIndex(FolderId("external_primary", "Pictures/")))
        assertEquals(1, underSearch.folderResolutionIndex(null))
        assertEquals(1, listOf(timeline, SearchKey, rome).folderResolutionIndex(trips.folder))
        val folders = listOf(RootKey(RootDestination.FOLDERS), FolderKey(FolderId("external_primary", "Pictures/")), trips)
        assertEquals(1, folders.folderResolutionIndex(FolderId("external_primary", "Pictures/")))
        assertEquals(0, folders.folderResolutionIndex(null))
        assertEquals(-1, folders.folderResolutionIndex(FolderId("external_primary", "Other/")))
    }
}
