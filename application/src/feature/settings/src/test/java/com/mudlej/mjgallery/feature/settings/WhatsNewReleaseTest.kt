package com.mudlej.mjgallery.feature.settings

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WhatsNewReleaseTest {
    @Test
    fun `the displayed changes match the release recorded as shown`() {
        val changesByRelease = mapOf(
            "1.2.0" to listOf(
                R.string.settings_whats_new_favorites_title to R.string.settings_whats_new_favorites_body,
                R.string.settings_whats_new_pins_title to R.string.settings_whats_new_pins_body,
                R.string.settings_whats_new_shortcuts_title to R.string.settings_whats_new_shortcuts_body,
                R.string.settings_whats_new_swipe_title to R.string.settings_whats_new_swipe_body,
                R.string.settings_whats_new_wallpaper_title to R.string.settings_whats_new_wallpaper_body,
                R.string.settings_whats_new_zoom_title to R.string.settings_whats_new_zoom_body,
                R.string.settings_whats_new_grids_title to R.string.settings_whats_new_grids_body,
                R.string.settings_whats_new_menus_title to R.string.settings_whats_new_menus_body,
                R.string.settings_whats_new_fixes_title to R.string.settings_whats_new_fixes_body,
            ),
        )
        assertEquals(
            changesByRelease[WHATS_NEW_RELEASE],
            currentChanges(),
            "Bump WHATS_NEW_RELEASE or record its changes in this test",
        )
    }

    @Suppress("UNCHECKED_CAST")
    private fun currentChanges(): List<Pair<Int, Int>> {
        val screen = Class.forName("com.mudlej.mjgallery.feature.settings.WhatsNewScreenKt")
        val changes = screen.getDeclaredField("CurrentChanges")
            .apply { isAccessible = true }
            .get(null) as List<*>
        return changes.map { change ->
            val element = change ?: error("Whats New change entry is null")
            val type = element::class.java
            val title = type.getDeclaredField("title").apply { isAccessible = true }.getInt(element)
            val body = type.getDeclaredField("body").apply { isAccessible = true }.getInt(element)
            title to body
        }
    }
}
