package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.diagnostics.ProcessRouteCategory
import com.mudlej.mjgallery.domain.navigation.AppearanceTarget
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.AlbumKey
import com.mudlej.mjgallery.domain.media.AlbumId
import com.mudlej.mjgallery.navigation.AppearanceKey
import com.mudlej.mjgallery.navigation.SettingsKey
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SettingsKeyRoutingTest {
    @Test
    fun `settings hub and appearance targets survive navigation state restoration`() {
        val keys: List<AppNavKey> = listOf(SettingsKey, AppearanceKey()) +
            AppearanceTarget.entries.map(::AppearanceKey)

        keys.forEach { key ->
            val restored = Json.decodeFromString<AppNavKey>(Json.encodeToString(key))
            assertEquals(key, restored)
        }
    }

    @Test
    fun `settings hub and appearance targets remain settings process routes`() {
        val keys: List<AppNavKey> = listOf(SettingsKey, AppearanceKey()) +
            AppearanceTarget.entries.map(::AppearanceKey)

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
}
