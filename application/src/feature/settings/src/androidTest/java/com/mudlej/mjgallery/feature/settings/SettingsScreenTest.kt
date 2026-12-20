package com.mudlej.mjgallery.feature.settings

import android.content.Context
import android.content.res.Configuration
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.diagnostics.DiagnosticExportReview
import com.mudlej.mjgallery.domain.navigation.SettingTarget
import com.mudlej.mjgallery.domain.navigation.SettingsPage
import com.mudlej.mjgallery.preferences.AppLocale
import com.mudlej.mjgallery.preferences.AppPalette
import com.mudlej.mjgallery.preferences.AppTheme
import com.mudlej.mjgallery.preferences.CollectionLayout
import com.mudlej.mjgallery.preferences.GridSetting
import com.mudlej.mjgallery.preferences.MediaGridDensity
import com.mudlej.mjgallery.preferences.MediaGridSurface
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun catalogSearchUsesResourceBackedEnglishAndArabicTitlesAndKeywords() {
        listOf("en", "ar").forEach { languageTag ->
            val context = localizedContext(languageTag)
            val resolved = resolvedSearchItems(context)

            SettingsCatalog.searchItems.forEach { item ->
                val title = context.getString(item.titleResource)
                assertTrue(
                    filterSettingsCatalog(title, resolved)
                        .map { it.item.destination }
                        .contains(item.destination),
                )

                val keywords = context.getString(item.keywordsResource)
                val expected = SettingsCatalog.searchItems
                    .filter { it.keywordsResource == item.keywordsResource }
                    .map(SettingsSearchItem::destination)
                assertEquals(
                    expected,
                    filterSettingsCatalog(keywords, resolved).map { it.item.destination },
                )
            }
        }
    }

    @Test
    fun eachGridRowSavesItsNarrowAndWideColumnsAndAlbumsLayoutTogetherWhenTheDialogCloses() {
        val saved = CopyOnWriteArrayList<GridSetting>()
        compose.setContent {
            MjGalleryTheme {
                SettingsPageScreen(
                    state = pageState(SettingsPage.BROWSING).copy(
                        albumContentGridDensity = MediaGridDensity.THREE,
                        expandedAlbumContentGridDensity = MediaGridDensity.SEVEN,
                        folderMediaGridDensity = MediaGridDensity.FOUR,
                        expandedFolderMediaGridDensity = MediaGridDensity.EIGHT,
                    ),
                    callbacks = pageCallbacks().copy(onSetGrid = { saved += it }),
                )
            }
        }
        val narrow = compose.activity.getString(R.string.settings_grid_narrow)
        val wide = compose.activity.getString(R.string.settings_grid_wide)
        val done = compose.activity.getString(R.string.settings_done)
        listOf(
            SettingTarget.ALBUM_CONTENT_GRID to R.string.settings_grid_album_photos,
            SettingTarget.FOLDER_MEDIA_GRID to R.string.settings_grid_folder_photos,
        ).forEach { (target, title) ->
            compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag(tag(target)))
            compose.onNodeWithText(compose.activity.getString(title)).performClick()
            compose.onNode(hasContentDescription(narrow, substring = true))
                .performSemanticsAction(SemanticsActions.SetProgress) { it(1f) }
            compose.onNode(hasContentDescription(wide, substring = true))
                .performSemanticsAction(SemanticsActions.SetProgress) { it(0f) }
            compose.onNodeWithText(done).performClick()
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag(tag(SettingTarget.ALBUMS_GRID)))
        compose.onNodeWithText(compose.activity.getString(R.string.settings_grid_albums)).performClick()
        compose.onNodeWithText(compose.activity.getString(R.string.settings_layout_list)).performClick()
        compose.onNode(hasContentDescription(narrow, substring = true)).assertDoesNotExist()
        compose.onNodeWithText(done).performClick()

        assertEquals(
            listOf(
                GridSetting(MediaGridSurface.ALBUM_CONTENT, 2, null),
                GridSetting(MediaGridSurface.FOLDER_MEDIA, 2, null),
                GridSetting(MediaGridSurface.ALBUMS, null, null, CollectionLayout.LIST),
            ),
            saved,
        )
    }

    @Test
    fun retainedWorkflowFailuresAndCleanupChoicesShipInEnglishAndArabic() {
        val resources = listOf(
            R.string.settings_preference_update_failed,
            R.string.settings_preference_load_failed,
            R.string.settings_license_inventory_unavailable,
            R.string.settings_diagnostic_action_failed,
            R.string.settings_cleanup_failed,
            R.string.settings_retry_cleanup,
            R.string.settings_leave_anyway,
            R.string.settings_navigation_failed,
            R.string.settings_export_handed_off,
            R.string.settings_export_share_failed,
            R.string.settings_diagnostics_action_in_progress,
        )
        val english = localizedContext("en")
        val arabic = localizedContext("ar")

        resources.forEach { resource ->
            val englishValue = english.getString(resource, "diagnostic-id")
            val arabicValue = arabic.getString(resource, "diagnostic-id")
            assertTrue(englishValue.isNotBlank())
            assertTrue(arabicValue.isNotBlank())
            assertTrue("Resource $resource was not localized", englishValue != arabicValue)
        }
    }

    @Test
    fun hubLandingSearchEmptyStateAndCallbacksFollowCanonicalCatalog() {
        val opened = CopyOnWriteArrayList<SettingsHubDestination>()
        compose.setContent {
            var query by remember { mutableStateOf("") }
            MjGalleryTheme {
                SettingsHubScreen(
                    state = SettingsHubState(query),
                    callbacks = SettingsHubCallbacks(
                        onBack = {},
                        onQueryChanged = { query = it },
                        onClearQuery = { query = "" },
                        onOpenDestination = opened::add,
                    ),
                )
            }
        }

        val landing = listOf(
            R.string.settings_general to SettingsHubDestination.Page(SettingsPage.GENERAL),
            R.string.settings_appearance to SettingsHubDestination.Page(SettingsPage.APPEARANCE),
            R.string.settings_browsing to SettingsHubDestination.Page(SettingsPage.BROWSING),
            R.string.settings_viewer to SettingsHubDestination.Page(SettingsPage.VIEWER),
            R.string.settings_sharing to SettingsHubDestination.Page(SettingsPage.SHARING),
            R.string.settings_about to SettingsHubDestination.About,
        )
        val tops = landing.map { (title, _) ->
            compose.onNodeWithText(compose.activity.getString(title)).fetchSemanticsNode().boundsInRoot.top
        }
        assertEquals(tops.sorted(), tops)
        assertEquals(tops.size, tops.distinct().size)
        compose.onNodeWithText(compose.activity.getString(R.string.settings_diagnostics)).assertDoesNotExist()

        landing.forEach { (title, _) ->
            compose.onNodeWithText(compose.activity.getString(title)).performClick()
        }
        assertEquals(landing.map { it.second }, opened)

        val search = compose.onNode(hasSetTextAction())
        val themeResult = hasText(compose.activity.getString(R.string.settings_theme))
            .and(hasClickAction())
            .and(hasSetTextAction().not())
        search.performTextInput(compose.activity.getString(R.string.settings_theme))
        compose.onNode(themeResult).assertIsDisplayed()
        compose.onNodeWithText(compose.activity.getString(R.string.settings_about)).assertDoesNotExist()
        search.performTextReplacement("no-such-setting")
        compose.onNodeWithText(compose.activity.getString(R.string.settings_no_results)).assertIsDisplayed()
        search.performTextReplacement(compose.activity.getString(R.string.settings_theme))
        compose.onNode(themeResult).performClick()
        assertEquals(SettingsHubDestination.Page(SettingsPage.APPEARANCE, SettingTarget.THEME), opened.last())
        search.performTextReplacement(compose.activity.getString(R.string.settings_diagnostics))
        compose.onNode(
            hasText(compose.activity.getString(R.string.settings_diagnostics_summary)).and(hasClickAction()),
        ).performClick()
        assertEquals(SettingsHubDestination.Diagnostics, opened.last())
    }

    @Test
    fun appBarAndSystemBackClearQueryBeforeLeavingHub() {
        val backs = AtomicInteger()
        compose.setContent {
            var query by remember { mutableStateOf("") }
            MjGalleryTheme {
                BackHandler { backs.incrementAndGet() }
                SettingsHubScreen(
                    state = SettingsHubState(query),
                    callbacks = SettingsHubCallbacks(
                        onBack = {
                            if (query.isNotEmpty()) query = "" else backs.incrementAndGet()
                        },
                        onQueryChanged = { query = it },
                        onClearQuery = { query = "" },
                        onOpenDestination = {},
                    ),
                )
            }
        }

        val search = compose.onNode(hasSetTextAction())
        search.performTextInput("theme")
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.settings_back))
            .performClick()
        assertEquals(0, backs.get())
        compose.onNodeWithText(compose.activity.getString(R.string.settings_appearance)).assertIsDisplayed()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.settings_back))
            .performClick()
        assertEquals(1, backs.get())

        search.performTextInput("theme")
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(1, backs.get())
        compose.onNodeWithText(compose.activity.getString(R.string.settings_appearance)).assertIsDisplayed()
        compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }
        assertEquals(2, backs.get())
    }

    @Test
    fun diagnosticsReadyFailureOffersExplicitRefreshInsteadOfReplayingClear() {
        val retries = AtomicInteger()
        val clears = AtomicInteger()
        compose.setContent {
            MjGalleryTheme {
                DiagnosticsScreen(
                    state = DiagnosticsState(
                        DiagnosticsContent.Ready(
                            health = DiagnosticHealth.DEGRADED,
                            retainedPeriod = "none",
                            retainedSize = "0 bytes",
                            eventCounts = emptyList(),
                            lastExitCategory = null,
                            clearEnabled = true,
                            exportEnabled = true,
                            failureMessage = "clear failed",
                        ),
                    ),
                    callbacks = DiagnosticsCallbacks(
                        onBack = {},
                        onRetry = { retries.incrementAndGet() },
                        onClear = { clears.incrementAndGet() },
                        onReviewExport = {},
                    ),
                )
            }
        }

        compose.onNodeWithText(compose.activity.getString(R.string.settings_try_again)).performClick()

        assertEquals(1, retries.get())
        assertEquals(0, clears.get())
    }

    @Test
    fun everyPageRendersItsSettingsAndFocusesEachTargetedSetting() {
        var shown by mutableStateOf(SettingsPage.GENERAL to null as SettingTarget?)
        compose.setContent {
            key(shown) {
                MjGalleryTheme {
                    SettingsPageScreen(
                        state = pageState(shown.first, shown.second),
                        callbacks = pageCallbacks(),
                    )
                }
            }
        }

        SettingsPage.entries.forEach { page ->
            compose.runOnIdle { shown = page to null }
            val targets = SettingTarget.entries.filter { it.page == page }.map { it.row }.distinct()
            assertTrue(targets.isNotEmpty())
            targets.forEach { target ->
                compose.onNode(hasScrollToIndexAction()).performScrollToNode(hasTestTag(tag(target)))
                compose.onNodeWithTag(tag(target)).assertExists()
            }
            SettingTarget.entries.filterNot { it.page == page || it.row != it }.forEach { target ->
                compose.onNodeWithTag(tag(target)).assertDoesNotExist()
            }
        }
        SettingTarget.entries.forEach { expected ->
            compose.runOnIdle { shown = expected.page to expected }
            try {
                compose.waitUntil(timeoutMillis = 5_000) {
                    runCatching {
                        compose.onNode(focusedTarget(expected.row)).assertExists()
                        true
                    }.getOrDefault(false)
                }
            } catch (failure: androidx.compose.ui.test.ComposeTimeoutException) {
                throw AssertionError("No focus on $expected", failure)
            }
        }
    }

    @Test
    fun aboutRowsOpenTheirLinksAndPrivacyOpensInEnglishAndArabic() {
        var language by mutableStateOf("en")
        val links = CopyOnWriteArrayList<AboutLink>()
        val events = CopyOnWriteArrayList<String>()
        compose.setContent {
            val context = localizedContext(language)
            CompositionLocalProvider(
                LocalContext provides context,
                LocalConfiguration provides context.resources.configuration,
                LocalLayoutDirection provides if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                MjGalleryTheme {
                    AboutScreen(
                        state = AboutState("MJ Gallery", "1.2.3", "debug:test", linkFailure = AboutLink.WEBSITE),
                        callbacks = AboutCallbacks(
                            onBack = {},
                            onOpenLicenses = { events += "licenses" },
                            onOpenDiagnostics = { events += "diagnostics" },
                            onOpenLink = { links += it },
                            onCopyVersion = { events += "copy" },
                        ),
                    )
                }
            }
        }
        val rows = listOf(
            "about-gallery-page" to AboutLink.GALLERY_PAGE,
            "about-author" to AboutLink.AUTHOR,
            "about-license" to AboutLink.LICENSE,
            "about-issues" to AboutLink.ISSUES,
            "about-source" to AboutLink.SOURCE_CODE,
            "about-website" to AboutLink.WEBSITE,
            "about-email" to AboutLink.EMAIL,
            "about-gitlab" to AboutLink.GITLAB,
            "about-github" to AboutLink.GITHUB,
        )
        for (languageTag in listOf("en", "ar")) {
            compose.runOnIdle { language = languageTag }
            val context = localizedContext(languageTag)
            links.clear()
            events.clear()
            compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag("about-link-failure"))
            compose.onNodeWithTag("about-link-failure").assertIsDisplayed()
            compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag("about-version"))
            compose.onNodeWithTag("about-version").performClick()
            rows.forEach { (rowTag, _) ->
                compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag(rowTag))
                compose.onNodeWithTag(rowTag).performClick()
            }
            for (rowTag in listOf("about-libraries", "about-diagnostics")) {
                compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag(rowTag))
                compose.onNodeWithTag(rowTag).performClick()
            }
            compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag("about-whats-new"))
            compose.onNodeWithTag("about-whats-new").performClick()
            compose.onNodeWithTag("whats-new").assertIsDisplayed()
            val releases = hasText(context.getString(R.string.settings_whats_new_releases))
                .or(hasText(compose.activity.getString(R.string.settings_whats_new_releases)))
            compose.onNodeWithTag("whats-new-list").performScrollToNode(releases)
            compose.onNode(releases).performClick()
            compose.onNodeWithTag("whats-new").assertDoesNotExist()
            assertEquals(rows.map { it.second } + AboutLink.RELEASES, links.toList())
            assertEquals(listOf("copy", "licenses", "diagnostics"), events.toList())

            compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag("about-privacy"))
            compose.onNodeWithTag("about-privacy").performClick()
            compose.onNodeWithTag("about-privacy-text").assertIsDisplayed()
            compose.onNode(
                hasText(context.getString(R.string.settings_done))
                    .or(hasText(compose.activity.getString(R.string.settings_done))),
            ).performClick()
            compose.onNodeWithTag("about-privacy-text").assertDoesNotExist()
        }
    }

    @Test
    fun troubleshootingKeepsTechnicalDetailsCollapsedUntilAsked() {
        compose.setContent {
            MjGalleryTheme {
                DiagnosticsScreen(
                    state = DiagnosticsState(
                        DiagnosticsContent.Ready(
                            health = DiagnosticHealth.HEALTHY,
                            retainedPeriod = "period-value",
                            retainedSize = "12 kB",
                            eventCounts = listOf(DiagnosticCount("count-label", "7")),
                            lastExitCategory = null,
                            clearEnabled = true,
                            exportEnabled = true,
                        ),
                    ),
                    callbacks = DiagnosticsCallbacks(onBack = {}, onRetry = {}, onClear = {}, onReviewExport = {}),
                )
            }
        }
        val activity = compose.activity
        compose.onNodeWithText(activity.getString(R.string.settings_diagnostics_intro)).assertIsDisplayed()
        compose.onNodeWithText(activity.getString(R.string.settings_clear_diagnostics)).assertIsDisplayed()
        compose.onNodeWithText(activity.getString(R.string.settings_review_export)).assertIsDisplayed()
        compose.onNodeWithText("period-value").assertDoesNotExist()
        compose.onNodeWithText("count-label").assertDoesNotExist()

        compose.onNodeWithTag("diagnostics-details-toggle").performClick()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("count-label"))
        compose.onNodeWithText("period-value").assertExists()
        compose.onNodeWithText(activity.getString(R.string.settings_diagnostic_health)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.settings_no_exit)).assertExists()

        compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag("diagnostics-details-toggle"))
        compose.onNodeWithTag("diagnostics-details-toggle").performClick()
        compose.onNodeWithText("count-label").assertDoesNotExist()
    }

    @Test
    fun reportReviewExpandsTheNeverIncludedList() {
        compose.setContent {
            MjGalleryTheme {
                DiagnosticExportReviewScreen(
                    state = DiagnosticExportReviewState(DiagnosticExportReview, DiagnosticExportPhase.REVIEW),
                    callbacks = DiagnosticExportReviewCallbacks(
                        onCancel = {}, onCreateExport = {}, onRetry = {}, onLeaveAnyway = {}, onShare = {},
                    ),
                )
            }
        }
        val activity = compose.activity
        val total = DiagnosticExportReview.excludedCategories.size
        compose.onNode(hasScrollAction()).performScrollToNode(hasTestTag("diagnostic-export-excluded-toggle"))
        compose.onNodeWithText(activity.getString(R.string.settings_exclude_media_bytes)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.settings_exclude_hmac_keys)).assertDoesNotExist()
        compose.onNodeWithText(activity.getString(R.string.settings_show_all, total)).performClick()
        compose.onNode(hasScrollAction())
            .performScrollToNode(hasText(activity.getString(R.string.settings_exclude_hmac_keys)))
        compose.onNodeWithText(activity.getString(R.string.settings_exclude_hmac_keys)).assertExists()
        compose.onNodeWithText(activity.getString(R.string.settings_show_fewer)).assertExists()
    }

    @Test
    fun videoMetadataSwitchRendersBesideTheShareQuestionAndTogglesInEnglishAndArabic() {
        var language by mutableStateOf("en")
        var checked by mutableStateOf(false)
        val toggles = CopyOnWriteArrayList<Boolean>()
        compose.setContent {
            val context = localizedContext(language)
            CompositionLocalProvider(
                LocalContext provides context,
                LocalConfiguration provides context.resources.configuration,
                LocalLayoutDirection provides if (language == "ar") LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                MjGalleryTheme {
                    SettingsPageScreen(
                        state = pageState(SettingsPage.SHARING, SettingTarget.CLEAN_SHARED_VIDEOS)
                            .copy(cleanSharedVideos = checked),
                        callbacks = pageCallbacks().copy(onSetCleanSharedVideos = { toggles += it; checked = it }),
                    )
                }
            }
        }
        for (languageTag in listOf("en", "ar")) {
            compose.runOnIdle { language = languageTag }
            val context = localizedContext(languageTag)
            val switch = hasText(context.getString(R.string.settings_clean_videos))
                .and(hasText(context.getString(R.string.settings_clean_videos_summary)))
                .and(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            compose.onNode(hasScrollToIndexAction()).performScrollToNode(switch)
            compose.onNode(switch).assertIsDisplayed().assertIsOff().performClick()
            compose.onNode(switch).assertIsOn().performClick()
            compose.onNode(switch).assertIsOff()
            compose.onNode(hasText(context.getString(R.string.settings_ask_share))).assertExists()
        }
        assertEquals(listOf(true, false, true, false), toggles)
    }

    @Test
    fun consumedExpandedDeepLinkDoesNotReplayAfterStateRestoration() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MjGalleryTheme {
                SettingsPageScreen(
                    state = pageState(SettingsPage.BROWSING, SettingTarget.FOLDER_MEDIA_GRID),
                    callbacks = pageCallbacks(),
                    modifier = Modifier.height(300.dp),
                )
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                compose.onNode(focusedTarget(SettingTarget.FOLDER_MEDIA_GRID)).assertExists()
                true
            }.getOrDefault(false)
        }

        compose.onNode(hasScrollAction()).performScrollToNode(
            hasTestTag(tag(SettingTarget.COMPACT_GRID)),
        )
        val before = compose.onNodeWithTag(tag(SettingTarget.COMPACT_GRID))
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot.top
        restoration.emulateSavedInstanceStateRestore()
        val after = compose.onNodeWithTag(tag(SettingTarget.COMPACT_GRID))
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot.top

        assertEquals(before, after, 1f)
        compose.onNode(focusedTarget(SettingTarget.FOLDER_MEDIA_GRID)).assertDoesNotExist()
    }

    private fun resolvedSearchItems(context: Context): List<ResolvedSettingsSearchItem> =
        SettingsCatalog.searchItems.map { item ->
            ResolvedSettingsSearchItem(
                item = item,
                title = context.getString(item.titleResource),
                summary = context.getString(item.summaryResource),
                categoryTitle = context.getString(item.categoryTitleResource),
                keywords = context.getString(item.keywordsResource),
            )
        }

    private fun localizedContext(languageTag: String): Context {
        val configuration = Configuration(compose.activity.resources.configuration).apply {
            setLocale(Locale.forLanguageTag(languageTag))
        }
        return compose.activity.createConfigurationContext(configuration)
    }

    private fun pageState(page: SettingsPage, target: SettingTarget? = null): SettingsPageState = SettingsPageState(
        page = page,
        target = target,
        locale = AppLocale.SYSTEM,
        theme = AppTheme.SYSTEM,
        palette = AppPalette.DYNAMIC,
        compactTimelineGridColumns = TimelineGridColumnChoice.AUTOMATIC,
        expandedTimelineGridColumns = TimelineGridColumnChoice.AUTOMATIC,
    )

    private fun pageCallbacks(): SettingsPageCallbacks = SettingsPageCallbacks(
        onBack = {},
        onSelectLocale = {},
        onSelectTheme = {},
        onSelectPalette = {},
    )
    private fun focusedTarget(target: SettingTarget): SemanticsMatcher =
        isFocused().and(
            hasTestTag(tag(target)).or(hasAnyAncestor(hasTestTag(tag(target)))),
        )


    private companion object {
        fun tag(target: SettingTarget): String = "setting-${target.name}"
    }
}
