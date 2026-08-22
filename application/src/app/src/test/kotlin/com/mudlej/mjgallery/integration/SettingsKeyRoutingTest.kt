package com.mudlej.mjgallery.integration

import com.mudlej.mjgallery.domain.diagnostics.ProcessRouteCategory
import com.mudlej.mjgallery.domain.navigation.SettingsSection
import com.mudlej.mjgallery.navigation.AppNavKey
import com.mudlej.mjgallery.navigation.SettingsKey
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SettingsKeyRoutingTest {
    @Test
    fun `every typed settings section survives navigation state restoration`() {
        SettingsSection.entries.forEach { section ->
            val key: AppNavKey = SettingsKey(section)
            val restored = Json.decodeFromString<AppNavKey>(Json.encodeToString(key))

            assertEquals(SettingsKey(section), restored)
            assertEquals(section, (restored as SettingsKey).section)
        }
    }

    @Test
    fun `every typed settings section remains a settings process route`() {
        SettingsSection.entries.forEach { section ->
            assertEquals(
                ProcessRouteCategory.SETTINGS,
                SettingsKey(section).toStageZeroProcessSummary().route,
            )
        }
    }
}
