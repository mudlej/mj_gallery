package com.mudlej.mjgallery.feature.settings

import com.mudlej.mjgallery.domain.navigation.SettingsCategory
import com.mudlej.mjgallery.domain.navigation.SettingsTarget
import com.mudlej.mjgallery.domain.preferences.AppPalette
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SettingsCatalogTest {
    @Test
    fun `landing catalog has stable professional category order`() {
        assertEquals(
            listOf(
                SettingsHubDestination.Category(SettingsCategory.APPEARANCE),
                SettingsHubDestination.Diagnostics,
                SettingsHubDestination.About,
            ),
            SettingsCatalog.landingItems.map(SettingsLandingItem::destination),
        )
    }

    @Test
    fun `search catalog destinations and category targets are unique and valid`() {
        val destinations = SettingsCatalog.searchItems.map(SettingsSearchItem::destination)
        assertEquals(destinations.size, destinations.distinct().size)
        destinations.filterIsInstance<SettingsHubDestination.Category>().forEach { destination ->
            assertEquals(destination.category, destination.target?.category)
        }
    }

    @Test
    fun `localized search uses title category keywords and multi-term AND matching`() {
        val items = listOf(
            resolved(
                target = SettingsTarget.COMPACT_GRID,
                title = "Compact grid size",
                summary = "Used in narrow and folded windows.",
                category = "Timeline grid",
                keywords = "columns zoom pinch thumbnails phone tablet",
            ),
            resolved(
                target = SettingsTarget.APP_LANGUAGE,
                title = "لغة التطبيق",
                summary = "اختر اللغة المستخدمة",
                category = "الإعدادات",
                keywords = "لغة محلية العربية",
            ),
        )

        assertEquals(SettingsTarget.COMPACT_GRID, target(filterSettingsCatalog("grid folded", items).single()))
        assertEquals(SettingsTarget.COMPACT_GRID, target(filterSettingsCatalog("zoom phone", items).single()))
        assertEquals(SettingsTarget.APP_LANGUAGE, target(filterSettingsCatalog("لغة محلية", items).single()))
        assertEquals(emptyList<ResolvedSettingsSearchItem>(), filterSettingsCatalog("grid locale", items))
        assertEquals(emptyList<ResolvedSettingsSearchItem>(), filterSettingsCatalog("   ", items))
    }

    @Test
    fun `target indexes match canonical category controls`() {
        assertEquals(0, settingsTargetIndex(SettingsCategory.APPEARANCE, SettingsTarget.APP_LANGUAGE))
        assertEquals(1, settingsTargetIndex(SettingsCategory.APPEARANCE, SettingsTarget.THEME))
        assertEquals(2, settingsTargetIndex(SettingsCategory.APPEARANCE, SettingsTarget.COLOR_PALETTE))
        assertEquals(3, settingsTargetIndex(SettingsCategory.APPEARANCE, SettingsTarget.COMPACT_GRID))
        assertEquals(4, settingsTargetIndex(SettingsCategory.APPEARANCE, SettingsTarget.EXPANDED_GRID))
    }

    @Test
    fun `eleven named palettes expose distinct seed circles while Dynamic has no seed circle`() {
        assertNull(palettePreviewArgb(AppPalette.DYNAMIC))
        val namedSwatches = AppPalette.entries
            .filterNot { it == AppPalette.DYNAMIC }
            .mapNotNull(::palettePreviewArgb)

        assertEquals(11, namedSwatches.size)
        assertEquals(11, namedSwatches.distinct().size)
    }

    @Test
    fun `palette grid uses stable adaptive column counts`() {
        assertEquals(3, paletteColumnCount(0f))
        assertEquals(3, paletteColumnCount(279.99f))
        assertEquals(4, paletteColumnCount(280f))
        assertEquals(5, paletteColumnCount(480f))
        assertEquals(6, paletteColumnCount(720f))
    }

    private fun resolved(
        target: SettingsTarget,
        title: String,
        summary: String,
        category: String,
        keywords: String,
    ): ResolvedSettingsSearchItem {
        val catalogItem = SettingsCatalog.searchItems.single {
            (it.destination as? SettingsHubDestination.Category)?.target == target
        }
        return ResolvedSettingsSearchItem(catalogItem, title, summary, category, keywords)
    }

    private fun target(item: ResolvedSettingsSearchItem): SettingsTarget =
        (item.item.destination as SettingsHubDestination.Category).target!!
}
