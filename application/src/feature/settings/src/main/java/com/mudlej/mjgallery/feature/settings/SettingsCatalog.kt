package com.mudlej.mjgallery.feature.settings

import androidx.annotation.StringRes
import com.mudlej.mjgallery.domain.navigation.SettingsCategory
import com.mudlej.mjgallery.domain.navigation.SettingsTarget
import java.util.Locale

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
    val landingItems = listOf(
        SettingsLandingItem(
            destination = SettingsHubDestination.Category(SettingsCategory.APPEARANCE),
            titleResource = R.string.settings_appearance,
            summaryResource = R.string.settings_appearance_summary,
        ),
        SettingsLandingItem(
            destination = SettingsHubDestination.Diagnostics,
            titleResource = R.string.settings_diagnostics,
            summaryResource = R.string.settings_diagnostics_summary,
        ),
        SettingsLandingItem(
            destination = SettingsHubDestination.About,
            titleResource = R.string.settings_about,
            summaryResource = R.string.settings_about_summary,
        ),
    )

    val searchItems = listOf(
        SettingsSearchItem(
            destination = SettingsHubDestination.Category(
                SettingsCategory.APPEARANCE,
                SettingsTarget.APP_LANGUAGE,
            ),
            titleResource = R.string.settings_language,
            summaryResource = R.string.settings_language_summary,
            categoryTitleResource = R.string.settings_appearance,
            keywordsResource = R.string.settings_keywords_language,
        ),
        SettingsSearchItem(
            destination = SettingsHubDestination.Category(
                SettingsCategory.APPEARANCE,
                SettingsTarget.THEME,
            ),
            titleResource = R.string.settings_theme,
            summaryResource = R.string.settings_theme_summary,
            categoryTitleResource = R.string.settings_appearance,
            keywordsResource = R.string.settings_keywords_theme,
        ),
        SettingsSearchItem(
            destination = SettingsHubDestination.Category(
                SettingsCategory.APPEARANCE,
                SettingsTarget.COLOR_PALETTE,
            ),
            titleResource = R.string.settings_palette,
            summaryResource = R.string.settings_palette_summary,
            categoryTitleResource = R.string.settings_appearance,
            keywordsResource = R.string.settings_keywords_palette,
        ),
        SettingsSearchItem(
            destination = SettingsHubDestination.Category(
                SettingsCategory.APPEARANCE,
                SettingsTarget.COMPACT_GRID,
            ),
            titleResource = R.string.settings_compact_grid,
            summaryResource = R.string.settings_compact_grid_summary,
            categoryTitleResource = R.string.settings_appearance,
            keywordsResource = R.string.settings_keywords_grid,
        ),
        SettingsSearchItem(
            destination = SettingsHubDestination.Category(
                SettingsCategory.APPEARANCE,
                SettingsTarget.EXPANDED_GRID,
            ),
            titleResource = R.string.settings_expanded_grid,
            summaryResource = R.string.settings_expanded_grid_summary,
            categoryTitleResource = R.string.settings_appearance,
            keywordsResource = R.string.settings_keywords_grid,
        ),
        SettingsSearchItem(
            destination = SettingsHubDestination.Diagnostics,
            titleResource = R.string.settings_diagnostics,
            summaryResource = R.string.settings_diagnostics_summary,
            categoryTitleResource = R.string.settings_diagnostics,
            keywordsResource = R.string.settings_keywords_diagnostics,
        ),
        SettingsSearchItem(
            destination = SettingsHubDestination.About,
            titleResource = R.string.settings_about,
            summaryResource = R.string.settings_about_summary,
            categoryTitleResource = R.string.settings_about,
            keywordsResource = R.string.settings_keywords_about,
        ),
    )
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

internal fun settingsTargetIndex(
    category: SettingsCategory,
    target: SettingsTarget,
): Int {
    require(target.category == category)
    return when (target) {
        SettingsTarget.APP_LANGUAGE -> 0
        SettingsTarget.THEME -> 1
        SettingsTarget.COLOR_PALETTE -> 2
        SettingsTarget.COMPACT_GRID -> 3
        SettingsTarget.EXPANDED_GRID -> 4
    }
}
