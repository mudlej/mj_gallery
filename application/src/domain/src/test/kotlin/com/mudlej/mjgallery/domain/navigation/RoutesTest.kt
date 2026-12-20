package com.mudlej.mjgallery.domain.navigation

import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.media.FolderId
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RoutesTest {
    @Test
    fun `settings hub admits only canonical direct children`() {
        assertTrue(emptyList<SecondaryRouteDescriptor>().isValidSecondaryRouteStack())
        assertTrue(listOf(SettingsRouteDescriptor).isValidSecondaryRouteStack())
        assertTrue(
            listOf(SettingsRouteDescriptor, SettingsPageRouteDescriptor())
                .isValidSecondaryRouteStack(),
        )
        SettingTarget.entries.forEach { target ->
            assertTrue(
                listOf(SettingsRouteDescriptor, SettingsPageRouteDescriptor(target))
                    .isValidSecondaryRouteStack(),
            )
        }
        assertTrue(
            listOf(SettingsRouteDescriptor, AboutRouteDescriptor, OpenSourceLicensesRouteDescriptor)
                .isValidSecondaryRouteStack(),
        )
        assertTrue(
            listOf(SettingsRouteDescriptor, DiagnosticsRouteDescriptor, DiagnosticExportReviewRouteDescriptor)
                .isValidSecondaryRouteStack(),
        )
    }

    @Test
    fun `a settings page route names the page of its target and rejects a mismatch`() {
        SettingTarget.entries.forEach { target ->
            assertEquals(target.page, SettingsPageRouteDescriptor(target).page)
        }
        assertEquals(SettingsPage.APPEARANCE, SettingsPageRouteDescriptor().page)
        SettingsPage.entries.forEach { page ->
            assertTrue(
                listOf(SettingsRouteDescriptor, SettingsPageRouteDescriptor(page = page))
                    .isValidSecondaryRouteStack(),
            )
        }
        assertFalse(
            listOf(
                SettingsRouteDescriptor,
                SettingsPageRouteDescriptor(SettingTarget.THEME, SettingsPage.SHARING),
            ).isValidSecondaryRouteStack(),
        )
    }

    @Test
    fun `routes saved before pages existed open the page that now holds their setting`() {
        val json = Json
        assertEquals(
            SettingsPageRouteDescriptor(SettingTarget.APP_LANGUAGE, SettingsPage.GENERAL),
            json.decodeFromString<SecondaryRouteDescriptor>("""{"type":"appearance","target":"APP_LANGUAGE"}"""),
        )
        assertEquals(
            SettingsPageRouteDescriptor(page = SettingsPage.APPEARANCE),
            json.decodeFromString<SecondaryRouteDescriptor>("""{"type":"appearance"}"""),
        )
        val browsing: SecondaryRouteDescriptor = SettingsPageRouteDescriptor(page = SettingsPage.BROWSING)
        assertEquals(browsing, json.decodeFromString<SecondaryRouteDescriptor>(json.encodeToString(browsing)))
    }

    @Test
    fun `settings page route is terminal`() {
        assertFalse(
            listOf(
                SettingsRouteDescriptor,
                SettingsPageRouteDescriptor(),
                AboutRouteDescriptor,
            ).isValidSecondaryRouteStack(),
        )
    }

    @Test
    fun `exact album route is admitted only beneath Albums`() {
        val routes = listOf(AlbumRouteDescriptor(AlbumId("external_primary", "DCIM/Camera/")))

        assertTrue(routes.isValidForRoot(RootDestination.ALBUMS))
        assertFalse(routes.isValidForRoot(RootDestination.TIMELINE))
        assertFalse(routes.isValidSecondaryRouteStack())
    }

    @Test
    fun `folder root is represented by the root route and never a persisted empty folder id`() {
        val nested = listOf(FolderRouteDescriptor(FolderId("external_primary", "Pictures/")))
        val root = listOf(FolderRouteDescriptor(FolderId("external_primary", "")))

        assertTrue(nested.isValidForRoot(RootDestination.FOLDERS))
        assertFalse(root.isValidForRoot(RootDestination.FOLDERS))
    }

    @Test
    fun hiddenRouteIsValidOnlyAloneUnderTrash() {
        assertTrue(listOf(HiddenRouteDescriptor).isValidForRoot(RootDestination.TRASH))
        assertFalse(listOf(HiddenRouteDescriptor).isValidForRoot(RootDestination.TIMELINE))
        assertFalse(listOf(HiddenRouteDescriptor, SettingsRouteDescriptor).isValidForRoot(RootDestination.TRASH))
    }

    @Test
    fun `search opens alone, then one album or a folder chain, beneath the browse roots only`() {
        val album = AlbumRouteDescriptor(AlbumId("external_primary", "DCIM/Camera/"))
        val deep = FolderRouteDescriptor(FolderId("external_primary", "Pictures/Trips/"))
        val deeper = FolderRouteDescriptor(FolderId("external_primary", "Pictures/Trips/Rome/"))
        val top = FolderRouteDescriptor(FolderId("external_primary", "Pictures/"))
        val allowed = listOf(
            listOf(SearchRouteDescriptor),
            listOf(SearchRouteDescriptor, album),
            listOf(SearchRouteDescriptor, top),
            listOf(SearchRouteDescriptor, deep),
            listOf(SearchRouteDescriptor, deep, deeper),
            listOf(SearchRouteDescriptor, top, deep, deeper),
        )
        for (root in listOf(RootDestination.TIMELINE, RootDestination.ALBUMS, RootDestination.FOLDERS)) {
            allowed.forEach { assertTrue(it.isValidForRoot(root), "$root $it") }
        }
        for (root in listOf(RootDestination.MEMORIES, RootDestination.TRASH)) {
            allowed.forEach { assertFalse(it.isValidForRoot(root), "$root $it") }
        }
        val refused = listOf(
            listOf(SearchRouteDescriptor, album, album),
            listOf(SearchRouteDescriptor, album, deep),
            listOf(SearchRouteDescriptor, deep, album),
            listOf(SearchRouteDescriptor, deeper, deep),
            listOf(SearchRouteDescriptor, top, deeper),
            listOf(SearchRouteDescriptor, FolderRouteDescriptor(FolderId("external_primary", ""))),
            listOf(SearchRouteDescriptor, deep, FolderRouteDescriptor(FolderId("other", "Pictures/Trips/Rome/"))),
            listOf(SearchRouteDescriptor, SearchRouteDescriptor),
            listOf(SearchRouteDescriptor, SettingsRouteDescriptor),
            listOf(SearchRouteDescriptor, HiddenRouteDescriptor),
            listOf(album, SearchRouteDescriptor),
            listOf(top, SearchRouteDescriptor),
            listOf(top, deep, SearchRouteDescriptor),
            listOf(SettingsRouteDescriptor, SearchRouteDescriptor),
            listOf(HiddenRouteDescriptor, SearchRouteDescriptor),
        )
        for (root in RootDestination.entries) refused.forEach { assertFalse(it.isValidForRoot(root), "$root $it") }
        assertFalse(listOf(SearchRouteDescriptor).isValidSecondaryRouteStack())
    }

    @Test
    fun `existing folder and album rules are unchanged by search`() {
        val deep = FolderRouteDescriptor(FolderId("external_primary", "Pictures/Trips/"))
        val top = FolderRouteDescriptor(FolderId("external_primary", "Pictures/"))
        assertFalse(listOf(deep).isValidForRoot(RootDestination.FOLDERS))
        assertTrue(listOf(top, deep).isValidForRoot(RootDestination.FOLDERS))
        assertFalse(listOf(top).isValidForRoot(RootDestination.TIMELINE))
        assertFalse(listOf(AlbumRouteDescriptor(AlbumId("external_primary", "DCIM/"))).isValidForRoot(RootDestination.FOLDERS))
    }

    @Test
    fun `a shortcut folder opens at the root and its children walk back to it`() {
        val deep = FolderRouteDescriptor(FolderId("external_primary", "Pictures/Trips/"), fromShortcut = true)
        val child = FolderRouteDescriptor(FolderId("external_primary", "Pictures/Trips/Rome/"))
        val unrelated = FolderRouteDescriptor(FolderId("external_primary", "Pictures/Other/"))

        assertTrue(listOf(deep).isValidForRoot(RootDestination.FOLDERS))
        assertFalse(listOf(FolderRouteDescriptor(FolderId("external_primary", "Pictures/Trips/")))
            .isValidForRoot(RootDestination.FOLDERS))
        assertTrue(listOf(deep, child).isValidForRoot(RootDestination.FOLDERS))
        assertFalse(listOf(deep, unrelated).isValidForRoot(RootDestination.FOLDERS))
        assertFalse(
            listOf(child.copy(fromShortcut = false), unrelated.copy(fromShortcut = true))
                .isValidForRoot(RootDestination.FOLDERS),
        )
    }

    @Test
    fun `search chains never open through a shortcut`() {
        val deep = FolderRouteDescriptor(FolderId("external_primary", "Pictures/Trips/"))
        val shortcut = FolderRouteDescriptor(FolderId("external_primary", "Pictures/Trips/"), fromShortcut = true)
        assertFalse(listOf(SearchRouteDescriptor, shortcut).isValidForRoot(RootDestination.FOLDERS))
    }
    @Test
    fun `favorites opens alone under Memories, and after Search beneath the browse roots`() {
        val favorites = listOf(FavoritesRouteDescriptor)
        val afterSearch = listOf(SearchRouteDescriptor, FavoritesRouteDescriptor)
        for (root in RootDestination.entries) {
            assertEquals(root == RootDestination.MEMORIES, favorites.isValidForRoot(root), "$root")
            assertEquals(root in setOf(RootDestination.TIMELINE, RootDestination.ALBUMS, RootDestination.FOLDERS),
                afterSearch.isValidForRoot(root), "$root")
        }
        val album = AlbumRouteDescriptor(AlbumId("external_primary", "DCIM/Camera/"))
        val top = FolderRouteDescriptor(FolderId("external_primary", "Pictures/"))
        val refused = listOf(
            listOf(FavoritesRouteDescriptor, FavoritesRouteDescriptor),
            listOf(FavoritesRouteDescriptor, album),
            listOf(FavoritesRouteDescriptor, top),
            listOf(FavoritesRouteDescriptor, SearchRouteDescriptor),
            listOf(FavoritesRouteDescriptor, SettingsRouteDescriptor),
            listOf(SearchRouteDescriptor, FavoritesRouteDescriptor, album),
            listOf(SearchRouteDescriptor, album, FavoritesRouteDescriptor),
            listOf(SearchRouteDescriptor, top, FavoritesRouteDescriptor),
            listOf(album, FavoritesRouteDescriptor),
            listOf(top, FavoritesRouteDescriptor),
            listOf(SettingsRouteDescriptor, FavoritesRouteDescriptor),
            listOf(HiddenRouteDescriptor, FavoritesRouteDescriptor),
        )
        for (root in RootDestination.entries) refused.forEach { assertFalse(it.isValidForRoot(root), "$root $it") }
        assertFalse(favorites.isValidSecondaryRouteStack())
    }

    @Test
    fun `the favorites route survives storage`() {
        val stored = Json.encodeToString<List<SecondaryRouteDescriptor>>(listOf(FavoritesRouteDescriptor))
        assertEquals(listOf(FavoritesRouteDescriptor), Json.decodeFromString<List<SecondaryRouteDescriptor>>(stored))
    }

    @Test
    fun `an album opens alone under Memories as well as Albums`() {
        val album = listOf(AlbumRouteDescriptor(AlbumId("external_primary", "DCIM/Camera/")))

        assertTrue(album.isValidForRoot(RootDestination.ALBUMS))
        assertTrue(album.isValidForRoot(RootDestination.MEMORIES))
        for (root in listOf(RootDestination.TIMELINE, RootDestination.FOLDERS, RootDestination.TRASH)) {
            assertFalse(album.isValidForRoot(root), "$root")
        }
        assertFalse(album.isValidSecondaryRouteStack())
    }
}
