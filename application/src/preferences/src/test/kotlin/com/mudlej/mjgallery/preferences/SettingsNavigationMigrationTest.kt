package com.mudlej.mjgallery.preferences

import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.mudlej.mjgallery.domain.navigation.AboutRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsPageRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingTarget
import com.mudlej.mjgallery.domain.navigation.DiagnosticsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.OpenSourceLicensesRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.SettingsRouteDescriptor
import com.mudlej.mjgallery.domain.navigation.isValidSecondaryRouteStack
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SettingsNavigationMigrationTest {
    @Test
    fun `terminal legacy settings sections become valid hub children`() {
        val expected = mapOf(
            "LANGUAGE" to SettingsPageRouteDescriptor(),
            "APPEARANCE" to SettingsPageRouteDescriptor(),
            "DIAGNOSTICS" to DiagnosticsRouteDescriptor,
        )

        expected.forEach { (section, child) ->
            assertMigratesTo(
                source = """[{"type":"settings","section":"$section"}]""",
                expected = listOf(SettingsRouteDescriptor, child),
            )
        }
        assertMigratesTo(
            source = """[{"type":"settings","section":null}]""",
            expected = listOf(SettingsRouteDescriptor),
        )
    }

    @Test
    fun `legacy settings routes with children preserve their legal tail`() {
        listOf("LANGUAGE", "APPEARANCE", "DIAGNOSTICS").forEach { section ->
            val source =
                """[{"type":"settings","section":"$section"},{"type":"about"},{"type":"licenses"}]"""
            assertEquals(
                """[{"type":"settings"},{"type":"about"},{"type":"licenses"}]""",
                requireNotNull(migrateSettingsRoutes(source)),
            )
        }
    }

    @Test
    fun `split and persisted appearance categories preserve null and valid targets`() {
        val legacyCategories = listOf("LANGUAGE", "TIMELINE_GRID", "APPEARANCE")
        legacyCategories.forEach { category ->
            assertMigratesTo(
                source =
                    """[{"type":"settings"},{"type":"settings_category","category":"$category","target":null}]""",
                expected = listOf(SettingsRouteDescriptor, SettingsPageRouteDescriptor()),
            )
        }
        SettingTarget.entries.forEach { target ->
            legacyCategories.forEach { category ->
                assertMigratesTo(
                    source =
                        """[{"type":"settings"},{"type":"settings_category","category":"$category","target":"${target.name}"}]""",
                    expected = listOf(SettingsRouteDescriptor, SettingsPageRouteDescriptor(target)),
                )
            }
        }
    }

    @Test
    fun `canonical appearance routes are no-op and migration is idempotent`() {
        val canonical = buildList {
            add("""[{"type":"settings"}]""")
            add("""[{"type":"settings"},{"type":"appearance"}]""")
            SettingTarget.entries.forEach { target ->
                add(
                    """[{"type":"settings"},{"type":"appearance","target":"${target.name}"}]""",
                )
            }
        }
        canonical.forEach { encoded ->
            assertNull(migrateSettingsRoutes(encoded))
            val preferences = mutablePreferencesOf(secondaryRoutes to encoded)
            assertFalse(runBlocking { SettingsNavigationMigration.shouldMigrate(preferences) })
        }

        val first = requireNotNull(
            migrateSettingsRoutes("""[{"type":"settings","section":"LANGUAGE"}]"""),
        )
        assertNull(migrateSettingsRoutes(first))
    }

    @Test
    fun `malformed unknown and invalid candidates remain untouched`() {
        val unchanged = listOf(
            "not-json",
            "{}",
            """[{"type":"about"}]""",
            """[{"type":"settings","section":"UNKNOWN"}]""",
            """[{"type":"settings","section":"UNKNOWN"},{"type":"about"}]""",
            """[{"type":"settings","section":{"bad":true}}]""",
            """[{"type":"settings"},{"type":"settings_category","category":"UNKNOWN"}]""",
            """[{"type":"settings"},{"type":"settings_category","category":"APPEARANCE","target":"UNKNOWN"}]""",
            """[{"type":"settings"},{"type":"settings_category","category":"APPEARANCE","target":{}}]""",
            """[{"type":"settings"},{"type":"settings_category","category":"APPEARANCE"},{"type":"about"}]""",
            """[{"type":"settings","section":"LANGUAGE"},{"type":"diagnostics"},{"type":"about"}]""",
        )
        unchanged.forEach { encoded ->
            assertNull(migrateSettingsRoutes(encoded))
            val source = mutablePreferencesOf(secondaryRoutes to encoded)
            assertFalse(runBlocking { SettingsNavigationMigration.shouldMigrate(source) })
            assertEquals(encoded, source[secondaryRoutes])
        }
    }

    private fun assertMigratesTo(
        source: String,
        expected: List<SecondaryRouteDescriptor>,
    ) {
        val migrated = requireNotNull(migrateSettingsRoutes(source))
        val decoded = Json.decodeFromString<List<SecondaryRouteDescriptor>>(migrated)
        assertEquals(expected, decoded)
        assertTrue(decoded.isValidSecondaryRouteStack())
    }

    private companion object {
        val secondaryRoutes = stringPreferencesKey("secondary_routes")
    }
}
