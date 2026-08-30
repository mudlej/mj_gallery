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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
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
import com.mudlej.mjgallery.domain.navigation.AppearanceTarget
import com.mudlej.mjgallery.domain.preferences.AppLocale
import com.mudlej.mjgallery.domain.preferences.AppPalette
import com.mudlej.mjgallery.domain.preferences.AppTheme
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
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
    fun hubLandingSearchEmptyStateAndCallbacksFollowCanonicalCatalog() {
        val opened = CopyOnWriteArrayList<SettingsHubDestination>()
        compose.setContent {
            MjGalleryTheme {
                SettingsHubScreen(
                    callbacks = SettingsHubCallbacks(
                        onBack = {},
                        onOpenDestination = opened::add,
                    ),
                )
            }
        }

        val appearance = compose.onNodeWithText(compose.activity.getString(R.string.settings_appearance))
        val diagnostics = compose.onNodeWithText(compose.activity.getString(R.string.settings_diagnostics))
        val about = compose.onNodeWithText(compose.activity.getString(R.string.settings_about))
        val appearanceTop = appearance.fetchSemanticsNode().boundsInRoot.top
        val diagnosticsTop = diagnostics.fetchSemanticsNode().boundsInRoot.top
        val aboutTop = about.fetchSemanticsNode().boundsInRoot.top
        assertTrue(appearanceTop < diagnosticsTop)
        assertTrue(diagnosticsTop < aboutTop)

        appearance.performClick()
        diagnostics.performClick()
        about.performClick()
        assertEquals(
            listOf(
                SettingsHubDestination.Appearance(),
                SettingsHubDestination.Diagnostics,
                SettingsHubDestination.About,
            ),
            opened,
        )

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
        assertEquals(SettingsHubDestination.Appearance(AppearanceTarget.THEME), opened.last())
    }

    @Test
    fun appBarAndSystemBackClearQueryBeforeLeavingHub() {
        val backs = AtomicInteger()
        compose.setContent {
            MjGalleryTheme {
                BackHandler { backs.incrementAndGet() }
                SettingsHubScreen(
                    callbacks = SettingsHubCallbacks(
                        onBack = { backs.incrementAndGet() },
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
    fun targetlessAndEveryTargetedAppearanceRenderAndFocusExactCatalogItem() {
        var target by mutableStateOf<AppearanceTarget?>(null)
        compose.setContent {
            key(target) {
                MjGalleryTheme {
                    AppearanceScreen(
                        state = appearanceState(target),
                        callbacks = appearanceCallbacks(),
                    )
                }
            }
        }

        SettingsCatalog.appearanceItems.forEach { item ->
            compose.onNodeWithTag(tag(item.target)).assertExists()
        }
        AppearanceTarget.entries.forEach { expected ->
            compose.runOnIdle { target = expected }
            compose.waitUntil(timeoutMillis = 5_000) {
                runCatching {
                    compose.onNode(focusedTarget(expected)).assertExists()
                    true
                }.getOrDefault(false)
            }
        }
    }

    @Test
    fun consumedExpandedDeepLinkDoesNotReplayAfterStateRestoration() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            MjGalleryTheme {
                AppearanceScreen(
                    state = appearanceState(AppearanceTarget.EXPANDED_GRID),
                    callbacks = appearanceCallbacks(),
                    modifier = Modifier.height(300.dp),
                )
            }
        }
        compose.waitUntil(timeoutMillis = 5_000) {
            runCatching {
                compose.onNode(focusedTarget(AppearanceTarget.EXPANDED_GRID)).assertExists()
                true
            }.getOrDefault(false)
        }

        compose.onNode(hasScrollAction()).performScrollToNode(
            hasTestTag(tag(AppearanceTarget.APP_LANGUAGE)),
        )
        val before = compose.onNodeWithTag(tag(AppearanceTarget.APP_LANGUAGE))
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot.top
        restoration.emulateSavedInstanceStateRestore()
        val after = compose.onNodeWithTag(tag(AppearanceTarget.APP_LANGUAGE))
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot.top

        assertEquals(before, after, 1f)
        compose.onNode(focusedTarget(AppearanceTarget.EXPANDED_GRID)).assertDoesNotExist()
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

    private fun appearanceState(target: AppearanceTarget?): AppearanceState = AppearanceState(
        target = target,
        locale = AppLocale.SYSTEM,
        theme = AppTheme.SYSTEM,
        palette = AppPalette.DYNAMIC,
        compactTimelineGridColumns = TimelineGridColumnChoice.AUTOMATIC,
        expandedTimelineGridColumns = TimelineGridColumnChoice.AUTOMATIC,
    )

    private fun appearanceCallbacks(): AppearanceCallbacks = AppearanceCallbacks(
        onBack = {},
        onSelectLocale = {},
        onSelectTheme = {},
        onSelectPalette = {},
        onSelectTimelineGridColumns = { _, _ -> },
    )
    private fun focusedTarget(target: AppearanceTarget): SemanticsMatcher =
        isFocused().and(
            hasTestTag(tag(target)).or(hasAnyAncestor(hasTestTag(tag(target)))),
        )


    private companion object {
        fun tag(target: AppearanceTarget): String = "appearance-${target.name}"
    }
}
