package com.mudlej.mjgallery.feature.settings

import androidx.annotation.StringRes
import com.mudlej.mjgallery.domain.navigation.SettingTarget
import com.mudlej.mjgallery.domain.navigation.SettingsPage
import java.util.Locale

internal data class SettingsCatalogSection(
    val destination: SettingsHubDestination,
    @param:StringRes val titleResource: Int,
    @param:StringRes val summaryResource: Int,
    @param:StringRes val keywordsResource: Int? = null,
    val items: List<SettingCatalogItem> = emptyList(),
    val onLanding: Boolean = true,
)

internal data class SettingCatalogItem(
    val target: SettingTarget,
    @param:StringRes val titleResource: Int,
    @param:StringRes val summaryResource: Int,
    @param:StringRes val keywordsResource: Int,
)

internal data class SettingsLandingItem(
    val destination: SettingsHubDestination,
    @param:StringRes val titleResource: Int,
    @param:StringRes val summaryResource: Int,
)

internal data class SettingsSearchItem(
    val destination: SettingsHubDestination,
    @param:StringRes val titleResource: Int,
    @param:StringRes val summaryResource: Int,
    @param:StringRes val categoryTitleResource: Int,
    @param:StringRes val keywordsResource: Int,
)

internal data class ResolvedSettingsSearchItem(
    val item: SettingsSearchItem,
    val title: String,
    val summary: String,
    val categoryTitle: String,
    val keywords: String,
)

internal object SettingsCatalog {
    private val settings = listOf(
        SettingCatalogItem(
            target = SettingTarget.APP_LANGUAGE,
            titleResource = R.string.settings_language,
            summaryResource = R.string.settings_language_summary,
            keywordsResource = R.string.settings_keywords_language,
        ),
        SettingCatalogItem(
            target = SettingTarget.CONFIRM_TRASH,
            titleResource = R.string.settings_confirm_trash,
            summaryResource = R.string.settings_confirm_trash_summary,
            keywordsResource = R.string.settings_keywords_confirm_trash,
        ),
        SettingCatalogItem(
            target = SettingTarget.THEME,
            titleResource = R.string.settings_theme,
            summaryResource = R.string.settings_theme_summary,
            keywordsResource = R.string.settings_keywords_theme,
        ),
        SettingCatalogItem(
            target = SettingTarget.COLOR_PALETTE,
            titleResource = R.string.settings_palette,
            summaryResource = R.string.settings_palette_summary,
            keywordsResource = R.string.settings_keywords_palette,
        ),
        SettingCatalogItem(
            target = SettingTarget.NAVIGATION_ANIMATIONS,
            titleResource = R.string.settings_navigation_animations,
            summaryResource = R.string.settings_navigation_animations_summary,
            keywordsResource = R.string.settings_keywords_navigation_animations,
        ),
        SettingCatalogItem(
            target = SettingTarget.COMPACT_GRID,
            titleResource = R.string.settings_compact_grid,
            summaryResource = R.string.settings_compact_grid_summary,
            keywordsResource = R.string.settings_keywords_grid,
        ),
        SettingCatalogItem(
            target = SettingTarget.EXPANDED_GRID,
            titleResource = R.string.settings_expanded_grid,
            summaryResource = R.string.settings_expanded_grid_summary,
            keywordsResource = R.string.settings_keywords_grid,
        ),
        SettingCatalogItem(
            target = SettingTarget.ALBUM_CONTENT_GRID,
            titleResource = R.string.settings_album_content_grid,
            summaryResource = R.string.settings_media_grid_summary,
            keywordsResource = R.string.settings_keywords_grid,
        ),
        SettingCatalogItem(
            target = SettingTarget.FOLDER_MEDIA_GRID,
            titleResource = R.string.settings_folder_media_grid,
            summaryResource = R.string.settings_media_grid_summary,
            keywordsResource = R.string.settings_keywords_grid,
        ),
        SettingCatalogItem(
            target = SettingTarget.ASK_HOW_TO_SHARE,
            titleResource = R.string.settings_ask_share,
            summaryResource = R.string.settings_ask_share_summary,
            keywordsResource = R.string.settings_keywords_ask_share,
        ),
        SettingCatalogItem(
            target = SettingTarget.CLEAN_SHARED_VIDEOS,
            titleResource = R.string.settings_clean_videos,
            summaryResource = R.string.settings_clean_videos_summary,
            keywordsResource = R.string.settings_keywords_clean_videos,
        ),
        SettingCatalogItem(
            target = SettingTarget.START_PAGE,
            titleResource = R.string.settings_start_page,
            summaryResource = R.string.settings_start_page_summary,
            keywordsResource = R.string.settings_keywords_browsing_extras,
        ),
        SettingCatalogItem(
            target = SettingTarget.ROOT_SWIPE,
            titleResource = R.string.settings_root_swipe,
            summaryResource = R.string.settings_root_swipe_summary,
            keywordsResource = R.string.settings_keywords_browsing_extras,
        ),
        SettingCatalogItem(
            target = SettingTarget.ALBUMS_LAYOUT,
            titleResource = R.string.settings_albums_layout,
            summaryResource = R.string.settings_albums_layout_summary,
            keywordsResource = R.string.settings_keywords_grid,
        ),
        SettingCatalogItem(
            target = SettingTarget.ALBUMS_GRID,
            titleResource = R.string.settings_albums_grid,
            summaryResource = R.string.settings_albums_grid_summary,
            keywordsResource = R.string.settings_keywords_grid,
        ),
        SettingCatalogItem(
            target = SettingTarget.MEDIA_BADGES,
            titleResource = R.string.settings_media_badges,
            summaryResource = R.string.settings_media_badges_summary,
            keywordsResource = R.string.settings_keywords_browsing_extras,
        ),
        SettingCatalogItem(
            target = SettingTarget.LAST_VIEWED_LABEL,
            titleResource = R.string.settings_last_viewed_label,
            summaryResource = R.string.settings_last_viewed_label_summary,
            keywordsResource = R.string.settings_keywords_browsing_extras,
        ),
        SettingCatalogItem(
            target = SettingTarget.ALBUM_JUMP_BACK,
            titleResource = R.string.settings_album_jump_back,
            summaryResource = R.string.settings_album_jump_back_summary,
            keywordsResource = R.string.settings_keywords_browsing_extras,
        ),
        SettingCatalogItem(
            target = SettingTarget.VIDEO_START,
            titleResource = R.string.settings_video_start,
            summaryResource = R.string.settings_video_start_summary,
            keywordsResource = R.string.settings_keywords_video,
        ),
        SettingCatalogItem(
            target = SettingTarget.VIDEO_RESUME,
            titleResource = R.string.settings_video_resume,
            summaryResource = R.string.settings_video_resume_summary,
            keywordsResource = R.string.settings_keywords_video,
        ),
        SettingCatalogItem(
            target = SettingTarget.SEEK_STEP,
            titleResource = R.string.settings_seek_step,
            summaryResource = R.string.settings_seek_step_summary,
            keywordsResource = R.string.settings_keywords_video,
        ),
        SettingCatalogItem(
            target = SettingTarget.VIDEO_KEEP_SCREEN_ON,
            titleResource = R.string.settings_video_keep_screen_on,
            summaryResource = R.string.settings_video_keep_screen_on_summary,
            keywordsResource = R.string.settings_keywords_video,
        ),
        SettingCatalogItem(
            target = SettingTarget.ANIMATED_AUTOPLAY,
            titleResource = R.string.settings_animated_autoplay,
            summaryResource = R.string.settings_animated_autoplay_summary,
            keywordsResource = R.string.settings_keywords_viewer,
        ),
        SettingCatalogItem(
            target = SettingTarget.DOUBLE_TAP_ZOOM,
            titleResource = R.string.settings_double_tap_zoom,
            summaryResource = R.string.settings_double_tap_zoom_summary,
            keywordsResource = R.string.settings_keywords_viewer,
        ),
        SettingCatalogItem(
            target = SettingTarget.VIEWER_SYSTEM_BARS,
            titleResource = R.string.settings_viewer_system_bars,
            summaryResource = R.string.settings_viewer_system_bars_summary,
            keywordsResource = R.string.settings_keywords_viewer,
        ),
        SettingCatalogItem(
            target = SettingTarget.MEMORY_PHOTO_TIME,
            titleResource = R.string.settings_memory_photo_time,
            summaryResource = R.string.settings_memory_photo_time_summary,
            keywordsResource = R.string.settings_keywords_memories,
        ),
        SettingCatalogItem(
            target = SettingTarget.MEMORY_VIDEOS_MUTED,
            titleResource = R.string.settings_memory_videos_muted,
            summaryResource = R.string.settings_memory_videos_muted_summary,
            keywordsResource = R.string.settings_keywords_memories,
        ),
    )

    private val pageOrder = mapOf(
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

    private fun pageSection(
        page: SettingsPage,
        @StringRes titleResource: Int,
        @StringRes summaryResource: Int,
    ) = SettingsCatalogSection(
        destination = SettingsHubDestination.Page(page),
        titleResource = titleResource,
        summaryResource = summaryResource,
        items = pageOrder.getValue(page).map { target -> settings.first { it.target == target } },
    )

    val sections = listOf(
        pageSection(SettingsPage.GENERAL, R.string.settings_general, R.string.settings_general_summary),
        pageSection(SettingsPage.APPEARANCE, R.string.settings_appearance, R.string.settings_appearance_summary),
        pageSection(SettingsPage.BROWSING, R.string.settings_browsing, R.string.settings_browsing_summary),
        pageSection(SettingsPage.VIEWER, R.string.settings_viewer, R.string.settings_viewer_summary),
        pageSection(SettingsPage.SHARING, R.string.settings_sharing, R.string.settings_sharing_summary),
        SettingsCatalogSection(
            destination = SettingsHubDestination.About,
            titleResource = R.string.settings_about,
            summaryResource = R.string.settings_about_summary,
            keywordsResource = R.string.settings_keywords_about,
        ),
        SettingsCatalogSection(
            destination = SettingsHubDestination.Diagnostics,
            titleResource = R.string.settings_diagnostics,
            summaryResource = R.string.settings_diagnostics_summary,
            keywordsResource = R.string.settings_keywords_diagnostics,
            onLanding = false,
        ),
    )

    fun page(page: SettingsPage): SettingsCatalogSection =
        sections.first { (it.destination as? SettingsHubDestination.Page)?.page == page }

    val landingItems = sections.filter(SettingsCatalogSection::onLanding).map { section ->
        SettingsLandingItem(
            destination = section.destination,
            titleResource = section.titleResource,
            summaryResource = section.summaryResource,
        )
    }

    val searchItems = sections.flatMap { section ->
        val destination = section.destination
        if (destination is SettingsHubDestination.Page) {
            section.items.map { item ->
                SettingsSearchItem(
                    destination = SettingsHubDestination.Page(destination.page, item.target),
                    titleResource = item.titleResource,
                    summaryResource = item.summaryResource,
                    categoryTitleResource = section.titleResource,
                    keywordsResource = item.keywordsResource,
                )
            }
        } else {
            listOf(
                SettingsSearchItem(
                    destination = destination,
                    titleResource = section.titleResource,
                    summaryResource = section.summaryResource,
                    categoryTitleResource = section.titleResource,
                    keywordsResource = requireNotNull(section.keywordsResource),
                ),
            )
        }
    }
}

internal fun filterSettingsCatalog(
    query: String,
    items: List<ResolvedSettingsSearchItem>,
): List<ResolvedSettingsSearchItem> {
    val terms = query.trim()
        .lowercase(Locale.ROOT)
        .split(Regex("\\s+"))
        .filter(String::isNotEmpty)
    if (terms.isEmpty()) return emptyList()
    return items.filter { item ->
        val searchable = listOf(
            item.title,
            item.summary,
            item.categoryTitle,
            item.keywords,
        ).joinToString(separator = " ").lowercase(Locale.ROOT)
        terms.all(searchable::contains)
    }
}
