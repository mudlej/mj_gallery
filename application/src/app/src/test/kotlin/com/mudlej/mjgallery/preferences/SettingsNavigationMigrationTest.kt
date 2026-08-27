package com.mudlej.mjgallery.preferences

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mudlej.mjgallery.domain.navigation.DiagnosticsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsCategory
import com.mudlej.mjgallery.domain.navigation.SettingsCategoryRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsTarget
import com.mudlej.mjgallery.domain.navigation.isValidSecondaryRouteStack
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsNavigationMigrationTest {
    @Test
    fun `terminal legacy settings sections become valid hub children`() {
        val expected = mapOf(
            "LANGUAGE" to SettingsCategoryRouteDescriptor(SettingsCategory.APPEARANCE),
            "APPEARANCE" to SettingsCategoryRouteDescriptor(SettingsCategory.APPEARANCE),
            "DIAGNOSTICS" to DiagnosticsRouteDescriptor,
        )

        expected.forEach { (section, child) ->
            val migrated = migrate("""[{"type":"settings","section":"$section"}]""")
            val routes = Json.decodeFromString<List<SecondaryRouteDescriptor>>(migrated)

            assertEquals(listOf(SettingsRouteDescriptor, child), routes)
            assertTrue(routes.isValidSecondaryRouteStack())
        }
    }

    @Test
    fun `split category routes collapse into Appearance and preserve targets`() {
        mapOf(
            "LANGUAGE" to SettingsTarget.APP_LANGUAGE,
            "TIMELINE_GRID" to SettingsTarget.COMPACT_GRID,
        ).forEach { (legacyCategory, target) ->
            val migrated = migrate(
                """[{"type":"settings"},{"type":"settings_category","category":"$legacyCategory","target":"${target.name}"}]""",
            )
            val routes = Json.decodeFromString<List<SecondaryRouteDescriptor>>(migrated)

            assertEquals(
                listOf(
                    SettingsRouteDescriptor,
                    SettingsCategoryRouteDescriptor(SettingsCategory.APPEARANCE, target),
                ),
                routes,
            )
            assertTrue(routes.isValidSecondaryRouteStack())
        }
    }

    @Test
    fun `legacy settings child tail is preserved exactly`() {
        val legacy = """[{"type":"settings","section":"APPEARANCE"},{"type":"about"},{"type":"licenses"}]"""
        val migrated = migrate(legacy)

        assertEquals(
            """[{"type":"settings"},{"type":"about"},{"type":"licenses"}]""",
            migrated,
        )
        assertTrue(
            Json.decodeFromString<List<SecondaryRouteDescriptor>>(migrated)
                .isValidSecondaryRouteStack(),
        )
    }

    @Test
    fun `plain hub malformed and unknown routes remain untouched`() {
        listOf(
            """[{"type":"settings"}]""",
            "not-json",
            """[{"type":"settings","section":"UNKNOWN"}]""",
            """[{"type":"settings","section":"UNKNOWN"},{"type":"about"}]""",
            """[{"type":"about"}]""",
        ).forEach { encoded ->
            val source = mutablePreferencesOf(secondaryRoutes to encoded)

            assertFalse(runBlocking { SettingsNavigationMigration.shouldMigrate(source) })
            assertEquals(encoded, source[secondaryRoutes])
        }
    }

    @Test
    fun `settings navigation migration is idempotent`() {
        val first = migrate("""[{"type":"settings","section":"LANGUAGE"}]""")
        val preferences = mutablePreferencesOf(secondaryRoutes to first)

        assertFalse(runBlocking { SettingsNavigationMigration.shouldMigrate(preferences) })
        assertEquals(first, preferences[secondaryRoutes])
    }

    private fun migrate(encoded: String): String {
        val source = mutablePreferencesOf(secondaryRoutes to encoded)
        val migrated: Preferences = runBlocking {
            if (SettingsNavigationMigration.shouldMigrate(source)) {
                SettingsNavigationMigration.migrate(source)
            } else {
                source
            }
        }
        return requireNotNull(migrated[secondaryRoutes])
    }

    private companion object {
        val secondaryRoutes = stringPreferencesKey("secondary_routes")
    }
}
