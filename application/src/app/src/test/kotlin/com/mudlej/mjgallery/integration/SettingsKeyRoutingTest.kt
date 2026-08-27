package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.domain.diagnostics.ProcessRouteCategory
import com.mudlej.mjgallery.domain.navigation.SettingsCategory
import com.mudlej.mjgallery.domain.navigation.SettingsTarget
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.SettingsCategoryKey
import com.mudlej.mjgallery.navigation.SettingsKey
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SettingsKeyRoutingTest {
    @Test
    fun `settings hub categories and targets survive navigation state restoration`() {
        val keys: List<AppNavKey> = listOf(SettingsKey) +
            SettingsCategory.entries.map(::SettingsCategoryKey) +
            SettingsTarget.entries.map { SettingsCategoryKey(it.category, it) }

        keys.forEach { key ->
            val restored = Json.decodeFromString<AppNavKey>(Json.encodeToString(key))
            assertEquals(key, restored)
        }
    }

    @Test
    fun `settings hub categories and targets remain settings process routes`() {
        val keys: List<AppNavKey> = listOf(SettingsKey) +
            SettingsCategory.entries.map(::SettingsCategoryKey) +
            SettingsTarget.entries.map { SettingsCategoryKey(it.category, it) }

        keys.forEach { key ->
            assertEquals(
                ProcessRouteCategory.SETTINGS,
                key.toStageZeroProcessSummary().route,
            )
        }
    }

}
