package com.mudlej.mjgallery.feature.settings

import androidx.annotation.StringRes
import com.mudlej.mjgallery.domain.navigation.AppearanceTarget
import java.util.Locale

internal data class SettingsCatalogSection(
    val destination: SettingsHubDestination,
    @param:StringRes val titleResource: Int,
    @param:StringRes val summaryResource: Int,
    @param:StringRes val keywordsResource: Int?,
    val appearanceItems: List<AppearanceCatalogItem> = emptyList(),
    val appearanceSearchOnly: List<AppearanceCatalogItem> = emptyList(),
)

internal data class AppearanceCatalogItem(
    val target: AppearanceTarget,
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
    val appearanceItems = listOf(
        AppearanceCatalogItem(
            target = AppearanceTarget.APP_LANGUAGE,
            titleResource = R.string.settings_language,
            summaryResource = R.string.settings_language_summary,
            keywordsResource = R.string.settings_keywords_language,
        ),
        AppearanceCatalogItem(
            target = AppearanceTarget.THEME,
            titleResource = R.string.settings_theme,
            summaryResource = R.string.settings_theme_summary,
            keywordsResource = R.string.settings_keywords_theme,
        ),
        AppearanceCatalogItem(
            target = AppearanceTarget.COLOR_PALETTE,
            titleResource = R.string.settings_palette,
            summaryResource = R.string.settings_palette_summary,
            keywordsResource = R.string.settings_keywords_palette,
        ),
        AppearanceCatalogItem(
            target = AppearanceTarget.NAVIGATION_ANIMATIONS,
            titleResource = R.string.settings_navigation_animations,
            summaryResource = R.string.settings_navigation_animations_summary,
            keywordsResource = R.string.settings_keywords_navigation_animations,
        ),
        AppearanceCatalogItem(
            target = AppearanceTarget.CONFIRM_TRASH,
            titleResource = R.string.settings_confirm_trash,
            summaryResource = R.string.settings_confirm_trash_summary,
            keywordsResource = R.string.settings_keywords_confirm_trash,
        ),
        AppearanceCatalogItem(
            target = AppearanceTarget.COMPACT_GRID,
            titleResource = R.string.settings_compact_grid,
            summaryResource = R.string.settings_compact_grid_summary,
            keywordsResource = R.string.settings_keywords_grid,
        ),
        AppearanceCatalogItem(
            target = AppearanceTarget.EXPANDED_GRID,
            titleResource = R.string.settings_expanded_grid,
            summaryResource = R.string.settings_expanded_grid_summary,
            keywordsResource = R.string.settings_keywords_grid,
        ),
        AppearanceCatalogItem(
            target = AppearanceTarget.ALBUM_CONTENT_GRID,
            titleResource = R.string.settings_album_content_grid,
            summaryResource = R.string.settings_media_grid_summary,
            keywordsResource = R.string.settings_keywords_grid,
        ),
        AppearanceCatalogItem(
            target = AppearanceTarget.FOLDER_MEDIA_GRID,
            titleResource = R.string.settings_folder_media_grid,
            summaryResource = R.string.settings_media_grid_summary,
            keywordsResource = R.string.settings_keywords_grid,
        ),
    )

    private val askHowToShare = AppearanceCatalogItem(
        target = AppearanceTarget.CONFIRM_TRASH,
        titleResource = R.string.settings_ask_share,
        summaryResource = R.string.settings_ask_share_summary,
        keywordsResource = R.string.settings_keywords_ask_share,
    )

    private val cleanSharedVideos = AppearanceCatalogItem(
        target = AppearanceTarget.CONFIRM_TRASH,
        titleResource = R.string.settings_clean_videos,
        summaryResource = R.string.settings_clean_videos_summary,
        keywordsResource = R.string.settings_keywords_clean_videos,
    )

    val sections = listOf(
        SettingsCatalogSection(
            destination = SettingsHubDestination.Appearance(),
            titleResource = R.string.settings_appearance,
            summaryResource = R.string.settings_appearance_summary,
            keywordsResource = null,
            appearanceItems = appearanceItems,
            appearanceSearchOnly = listOf(askHowToShare, cleanSharedVideos),
        ),
        SettingsCatalogSection(
            destination = SettingsHubDestination.Diagnostics,
            titleResource = R.string.settings_diagnostics,
            summaryResource = R.string.settings_diagnostics_summary,
            keywordsResource = R.string.settings_keywords_diagnostics,
        ),
        SettingsCatalogSection(
            destination = SettingsHubDestination.About,
            titleResource = R.string.settings_about,
            summaryResource = R.string.settings_about_summary,
            keywordsResource = R.string.settings_keywords_about,
        ),
    )

    val landingItems = sections.map { section ->
        SettingsLandingItem(
            destination = section.destination,
            titleResource = section.titleResource,
            summaryResource = section.summaryResource,
        )
    }

    val searchItems = sections.flatMap { section ->
        if (section.appearanceItems.isNotEmpty()) {
            (section.appearanceItems + section.appearanceSearchOnly).map { item ->
                SettingsSearchItem(
                    destination = SettingsHubDestination.Appearance(item.target),
                    titleResource = item.titleResource,
                    summaryResource = item.summaryResource,
                    categoryTitleResource = section.titleResource,
                    keywordsResource = item.keywordsResource,
                )
            }
        } else {
            listOf(
                SettingsSearchItem(
                    destination = section.destination,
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
