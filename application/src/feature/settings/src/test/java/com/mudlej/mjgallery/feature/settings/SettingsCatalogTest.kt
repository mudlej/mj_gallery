package com.mudlej.mjgallery.feature.settings

import com.mudlej.mjgallery.domain.navigation.AppearanceTarget
import com.mudlej.mjgallery.preferences.AppPalette
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SettingsCatalogTest {
    @Test
    fun `catalog sections and appearance controls have one canonical order`() {
        assertEquals(
            listOf(
                SettingsHubDestination.Appearance(),
                SettingsHubDestination.Diagnostics,
                SettingsHubDestination.About,
            ),
            SettingsCatalog.sections.map(SettingsCatalogSection::destination),
        )
        assertEquals(
            listOf(
                AppearanceTarget.APP_LANGUAGE,
                AppearanceTarget.THEME,
                AppearanceTarget.COLOR_PALETTE,
                AppearanceTarget.COMPACT_GRID,
                AppearanceTarget.EXPANDED_GRID,
                AppearanceTarget.COMPACT_ALBUMS_GRID,
                AppearanceTarget.EXPANDED_ALBUMS_GRID,
                AppearanceTarget.COMPACT_ALBUM_CONTENT_GRID,
                AppearanceTarget.EXPANDED_ALBUM_CONTENT_GRID,
            ),
            SettingsCatalog.appearanceItems.map(AppearanceCatalogItem::target),
        )
        assertEquals(
            SettingsCatalog.sections.map(SettingsCatalogSection::destination),
            SettingsCatalog.landingItems.map(SettingsLandingItem::destination),
        )
    }

    @Test
    fun `search projections derive unique destinations from canonical sections`() {
        val destinations = SettingsCatalog.searchItems.map(SettingsSearchItem::destination)
        assertEquals(destinations.size, destinations.distinct().size)
        assertEquals(
            SettingsCatalog.appearanceItems.map {
                SettingsHubDestination.Appearance(it.target)
            } + listOf(
                SettingsHubDestination.Diagnostics,
                SettingsHubDestination.About,
            ),
            destinations,
        )
        SettingsCatalog.appearanceItems.forEach { appearance ->
            val search = SettingsCatalog.searchItems.single {
                it.destination == SettingsHubDestination.Appearance(appearance.target)
            }
            assertEquals(appearance.titleResource, search.titleResource)
            assertEquals(appearance.summaryResource, search.summaryResource)
            assertEquals(appearance.keywordsResource, search.keywordsResource)
            assertEquals(SettingsCatalog.sections.first().titleResource, search.categoryTitleResource)
        }
    }

    @Test
    fun `localized search uses title category keywords and multi-term AND matching`() {
        val items = listOf(
            resolved(
                target = AppearanceTarget.COMPACT_GRID,
                title = "Compact grid size",
                summary = "Used in narrow and folded windows.",
                category = "Timeline grid",
                keywords = "columns zoom pinch thumbnails phone tablet",
            ),
            resolved(
                target = AppearanceTarget.APP_LANGUAGE,
                title = "لغة التطبيق",
                summary = "اختر اللغة المستخدمة",
                category = "الإعدادات",
                keywords = "لغة محلية العربية",
            ),
        )

        assertEquals(
            AppearanceTarget.COMPACT_GRID,
            target(filterSettingsCatalog("grid folded", items).single()),
        )
        assertEquals(
            AppearanceTarget.COMPACT_GRID,
            target(filterSettingsCatalog("zoom phone", items).single()),
        )
        assertEquals(
            AppearanceTarget.APP_LANGUAGE,
            target(filterSettingsCatalog("لغة محلية", items).single()),
        )
        assertEquals(emptyList<ResolvedSettingsSearchItem>(), filterSettingsCatalog("grid locale", items))
        assertEquals(emptyList<ResolvedSettingsSearchItem>(), filterSettingsCatalog("   ", items))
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
        target: AppearanceTarget,
        title: String,
        summary: String,
        category: String,
        keywords: String,
    ): ResolvedSettingsSearchItem {
        val catalogItem = SettingsCatalog.searchItems.single {
            (it.destination as? SettingsHubDestination.Appearance)?.target == target
        }
        return ResolvedSettingsSearchItem(catalogItem, title, summary, category, keywords)
    }

    private fun target(item: ResolvedSettingsSearchItem): AppearanceTarget =
        (item.item.destination as SettingsHubDestination.Appearance).target!!
}
