package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.diagnostics.ProcessRouteCategory
import com.mudlej.mjgallery.domain.navigation.SettingTarget
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.navigation.RootKey
import com.mudlej.mjgallery.navigation.SettingsPageKey
import com.mudlej.mjgallery.navigation.SettingsKey
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SettingsKeyRoutingTest {
    @Test
    fun `settings hub and appearance targets survive navigation state restoration`() {
        val keys: List<AppNavKey> = listOf(SettingsKey, SettingsPageKey()) +
            SettingTarget.entries.map(::SettingsPageKey)

        keys.forEach { key ->
            val restored = Json.decodeFromString<AppNavKey>(Json.encodeToString(key))
            assertEquals(key, restored)
        }
    }

    @Test
    fun `settings hub and appearance targets remain settings process routes`() {
        val keys: List<AppNavKey> = listOf(SettingsKey, SettingsPageKey()) +
            SettingTarget.entries.map(::SettingsPageKey)

        keys.forEach { key ->
            assertEquals(
                ProcessRouteCategory.SETTINGS,
                key.toStageZeroProcessSummary().route,
            )
        }
    }

    @Test
    fun `root navigation is hidden for an album detail`() {
        assertEquals(false, AlbumKey(AlbumId("external_primary", "DCIM/Camera/")).showsRootNavigation())
        assertEquals(true, com.mudlej.mjgallery.navigation.RootKey(
            com.mudlej.mjgallery.domain.navigation.RootDestination.ALBUMS,
        ).showsRootNavigation())
    }

    @Test
    fun `Trash search hides root navigation until search and selection have both ended`() {
        val trash = RootKey(RootDestination.TRASH)
        val content = navContentKey(trash)
        assertEquals(true, trash.showsRootNavigation())
        assertEquals(false, trash.showsRootNavigation(searchActive = true))
        assertEquals(false, trash.showsRootNavigation(selecting = true, searchActive = true))
        assertEquals(false, trash.showsRootNavigation(selecting = true, searchActive = false))
        assertEquals(false, trash.showsRootNavigation(searchActive = true, displayed = content, outgoing = content))
        assertEquals(true, trash.showsRootNavigation(selecting = false, searchActive = false))
    }

    @Test
    fun `root navigation remains available during an ordinary root to detail transition`() {
        val content = navContentKey(RootKey(RootDestination.TRASH))
        assertEquals(true, SettingsKey.showsRootNavigation(outgoing = content))
        assertEquals(true, SettingsKey.showsRootNavigation(displayed = content))
        assertEquals(false, SettingsKey.showsRootNavigation())
    }
}
