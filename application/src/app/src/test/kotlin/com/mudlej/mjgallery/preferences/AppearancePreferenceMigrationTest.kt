package com.mudlej.mjgallery.preferences

import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppearancePreferenceMigrationTest {
    @Test
    fun `legacy pinned seeds migrate to exact named palettes`() {
        mapOf(
            0xff6750a4L to "VIOLET",
            0xff006874L to "OCEAN",
            0xff386a20L to "FOREST",
            0xff984061L to "ROSE",
        ).forEach { (seed, expected) ->
            val migrated = migrate(legacyPinned(seed))
            assertEquals(expected, migrated[palette])
            assertLegacyKeysRemoved(migrated)
        }
    }

    @Test
    fun `dynamic and named palettes survive while stale keys are removed`() {
        listOf("DYNAMIC", "FOREST").forEach { value ->
            val source = mutablePreferencesOf(
                palette to value,
                pinnedPaletteSeed to 0xff984061L,
                effect to "LIVE",
            )
            val migrated = migrate(source)
            assertEquals(value, migrated[palette])
            assertLegacyKeysRemoved(migrated)
        }
    }

    @Test
    fun `missing and arbitrary pinned seeds use Violet fallback`() {
        val missing = mutablePreferencesOf(palette to "PINNED", effect to "FROSTED")
        val arbitrary = legacyPinned(0xff123456L)

        listOf(missing, arbitrary).forEach { source ->
            val migrated = migrate(source)
            assertEquals("VIOLET", migrated[palette])
            assertLegacyKeysRemoved(migrated)
        }
    }

    @Test
    fun `unknown palette remains malformed after obsolete keys are removed`() {
        val source = mutablePreferencesOf(
            palette to "UNKNOWN",
            pinnedPaletteSeed to 0xff6750a4L,
            effect to "LIVE",
        )
        val migrated = migrate(source)

        assertEquals("UNKNOWN", migrated[palette])
        assertLegacyKeysRemoved(migrated)
    }

    @Test
    fun `migration is idempotent`() {
        val first = migrate(legacyPinned(0xff006874L))
        assertFalse(runBlocking { AppearancePreferenceMigration.shouldMigrate(first) })
        val second = migrate(first)

        assertEquals(first.asMap(), second.asMap())
    }

    private fun legacyPinned(seed: Long) = mutablePreferencesOf(
        palette to "PINNED",
        pinnedPaletteSeed to seed,
        effect to "LIVE",
    )

    private fun migrate(source: Preferences): Preferences = runBlocking {
        if (AppearancePreferenceMigration.shouldMigrate(source)) {
            AppearancePreferenceMigration.migrate(source)
        } else {
            source
        }
    }

    private fun assertLegacyKeysRemoved(preferences: Preferences) {
        assertNull(preferences[pinnedPaletteSeed])
        assertNull(preferences[effect])
        assertTrue(preferences[palette] != null)
    }

    private companion object {
        val palette = stringPreferencesKey("palette")
        val pinnedPaletteSeed = longPreferencesKey("pinned_palette_seed")
        val effect = stringPreferencesKey("effect")
    }
}
