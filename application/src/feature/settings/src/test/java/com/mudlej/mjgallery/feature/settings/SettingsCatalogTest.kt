package com.mudlej.mjgallery.feature.settings

import com.mudlej.mjgallery.domain.navigation.SettingTarget
import com.mudlej.mjgallery.domain.navigation.SettingsPage
import com.mudlej.mjgallery.preferences.AppChoice
import com.mudlej.mjgallery.preferences.AppPalette
import com.mudlej.mjgallery.preferences.AppToggle
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class SettingsCatalogTest {
    @Test
    fun `landing lists the four pages then About and every setting sits on its own page`() {
        assertEquals(
            SettingsPage.entries.map { SettingsHubDestination.Page(it) } + SettingsHubDestination.About,
            SettingsCatalog.landingItems.map(SettingsLandingItem::destination),
        )
        assertEquals(
            SettingsCatalog.landingItems.map(SettingsLandingItem::destination) + SettingsHubDestination.Diagnostics,
            SettingsCatalog.sections.map(SettingsCatalogSection::destination),
        )
        val expected = mapOf(
            SettingsPage.GENERAL to listOf(SettingTarget.APP_LANGUAGE, SettingTarget.CONFIRM_TRASH),
            SettingsPage.APPEARANCE to listOf(
                SettingTarget.THEME,
                SettingTarget.COLOR_PALETTE,
                SettingTarget.NAVIGATION_ANIMATIONS,
            ),
            SettingsPage.BROWSING to listOf(
                SettingTarget.START_PAGE,
                SettingTarget.ROOT_SWIPE,
                SettingTarget.COMPACT_GRID,
                SettingTarget.EXPANDED_GRID,
                SettingTarget.ALBUMS_LAYOUT,
                SettingTarget.ALBUMS_GRID,
                SettingTarget.ALBUM_CONTENT_GRID,
                SettingTarget.FOLDER_MEDIA_GRID,
                SettingTarget.ALBUM_JUMP_BACK,
                SettingTarget.MEDIA_BADGES,
                SettingTarget.LAST_VIEWED_LABEL,
            ),
            SettingsPage.VIEWER to listOf(
                SettingTarget.VIDEO_START,
                SettingTarget.VIDEO_RESUME,
                SettingTarget.SEEK_STEP,
                SettingTarget.VIDEO_KEEP_SCREEN_ON,
                SettingTarget.DOUBLE_TAP_ZOOM,
                SettingTarget.ANIMATED_AUTOPLAY,
                SettingTarget.VIEWER_SYSTEM_BARS,
                SettingTarget.MEMORY_PHOTO_TIME,
                SettingTarget.MEMORY_VIDEOS_MUTED,
            ),
            SettingsPage.SHARING to listOf(SettingTarget.ASK_HOW_TO_SHARE, SettingTarget.CLEAN_SHARED_VIDEOS),
        )
        SettingsPage.entries.forEach { page ->
            assertEquals(expected.getValue(page), SettingsCatalog.page(page).items.map(SettingCatalogItem::target))
        }
        assertEquals(SettingTarget.entries.toSet(), expected.values.flatten().toSet())
    }

    @Test
    fun `search finds each setting on its page and the pages without settings by themselves`() {
        val destinations = SettingsCatalog.searchItems.map(SettingsSearchItem::destination)
        assertEquals(destinations.size, destinations.distinct().size)
        assertEquals(
            SettingsPage.entries.flatMap { page ->
                SettingsCatalog.page(page).items.map { SettingsHubDestination.Page(page, it.target) }
            } + listOf(SettingsHubDestination.About, SettingsHubDestination.Diagnostics),
            destinations,
        )
        SettingsPage.entries.forEach { page ->
            val section = SettingsCatalog.page(page)
            section.items.forEach { setting ->
                val search = SettingsCatalog.searchItems.single {
                    it.destination == SettingsHubDestination.Page(page, setting.target)
                }
                assertEquals(setting.titleResource, search.titleResource)
                assertEquals(setting.summaryResource, search.summaryResource)
                assertEquals(setting.keywordsResource, search.keywordsResource)
                assertEquals(section.titleResource, search.categoryTitleResource)
            }
        }
    }

    @Test
    fun `localized search uses title category keywords and multi-term AND matching`() {
        val items = listOf(
            resolved(
                target = SettingTarget.COMPACT_GRID,
                title = "Compact grid size",
                summary = "Used in narrow and folded windows.",
                category = "Timeline grid",
                keywords = "columns zoom pinch thumbnails phone tablet",
            ),
            resolved(
                target = SettingTarget.APP_LANGUAGE,
                title = "لغة التطبيق",
                summary = "اختر اللغة المستخدمة",
                category = "الإعدادات",
                keywords = "لغة محلية العربية",
            ),
        )

        assertEquals(
            SettingTarget.COMPACT_GRID,
            target(filterSettingsCatalog("grid folded", items).single()),
        )
        assertEquals(
            SettingTarget.COMPACT_GRID,
            target(filterSettingsCatalog("zoom phone", items).single()),
        )
        assertEquals(
            SettingTarget.APP_LANGUAGE,
            target(filterSettingsCatalog("لغة محلية", items).single()),
        )
        assertEquals(emptyList<ResolvedSettingsSearchItem>(), filterSettingsCatalog("grid locale", items))
        assertEquals(emptyList<ResolvedSettingsSearchItem>(), filterSettingsCatalog("   ", items))
    }

    @Test
    fun `share and metadata searches find the share question`() {
        val items = listOf(
            resolvedEntry(R.string.settings_confirm_trash, "Ask before moving to Trash", "trash bin delete remove confirm ask"),
            resolvedEntry(R.string.settings_ask_share, "Ask how to share", "share sharing metadata location privacy original copy"),
        )
        listOf("share", "metadata", "location").forEach { query ->
            assertEquals(R.string.settings_ask_share, filterSettingsCatalog(query, items).single().item.titleResource)
        }
        assertEquals(
            SettingsHubDestination.Page(SettingsPage.SHARING, SettingTarget.ASK_HOW_TO_SHARE),
            filterSettingsCatalog("metadata", items).single().item.destination,
        )
    }

    @Test
    fun `video searches find the video metadata switch on the Sharing page`() {
        val video = SettingsCatalog.searchItems.single { it.titleResource == R.string.settings_clean_videos }
        assertEquals(
            SettingsHubDestination.Page(SettingsPage.SHARING, SettingTarget.CLEAN_SHARED_VIDEOS),
            video.destination,
        )
        assertEquals(R.string.settings_clean_videos_summary, video.summaryResource)
        assertEquals(R.string.settings_keywords_clean_videos, video.keywordsResource)
        val items = listOf(
            resolvedEntry(R.string.settings_confirm_trash, "Ask before moving to Trash", "trash bin delete remove confirm ask"),
            resolvedEntry(R.string.settings_ask_share, "Ask how to share", "share sharing metadata location privacy original copy"),
            resolvedEntry(R.string.settings_clean_videos, "Remove metadata from videos",
                "video videos metadata location share sharing privacy clean remove original"),
        )
        listOf("video", "videos location", "metadata video").forEach { query ->
            assertEquals(R.string.settings_clean_videos, filterSettingsCatalog(query, items).single().item.titleResource)
        }
        assertEquals(
            listOf(R.string.settings_ask_share, R.string.settings_clean_videos),
            filterSettingsCatalog("share metadata", items).map { it.item.titleResource },
        )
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
        target: SettingTarget,
        title: String,
        summary: String,
        category: String,
        keywords: String,
    ): ResolvedSettingsSearchItem {
        val catalogItem = SettingsCatalog.searchItems.first {
            (it.destination as? SettingsHubDestination.Page)?.target == target
        }
        return ResolvedSettingsSearchItem(catalogItem, title, summary, category, keywords)
    }

    private fun resolvedEntry(titleResource: Int, title: String, keywords: String) = ResolvedSettingsSearchItem(
        SettingsCatalog.searchItems.single { it.titleResource == titleResource }, title, "", "Appearance", keywords,
    )

    private fun target(item: ResolvedSettingsSearchItem): SettingTarget =
        (item.item.destination as SettingsHubDestination.Page).target!!

    @Test
    fun `every toggle and choice has exactly one setting row and every choice option has a label`() {
        val toggles = SettingTarget.entries.mapNotNull { it.toggle }
        val choices = SettingTarget.entries.mapNotNull { it.choice }
        assertEquals(AppToggle.entries.toSet(), toggles.toSet())
        assertEquals(AppToggle.entries.size, toggles.size)
        assertEquals(AppChoice.entries.toSet(), choices.toSet())
        assertEquals(AppChoice.entries.size, choices.size)
        AppChoice.entries.forEach { choice ->
            val labels = choice.options.map(::choiceLabel)
            assertEquals(labels.size, labels.distinct().size)
        }
    }
}
