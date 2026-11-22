package com.mudlej.mjgallery.feature.memories

import android.content.res.Configuration
import android.icu.text.NumberFormat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit
import com.mudlej.mjgallery.library.MemoryCard
import com.mudlej.mjgallery.library.MemoryResume
import com.mudlej.mjgallery.media.PreviewRenderer
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class)
class MemoriesScreenTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun readyCardsAreSingleButtonsThatAnnounceTheirStateAndOpenTheirCohort() {
        val opened = mutableListOf<Pair<MemoryCohort, LocalDate>>()
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        compose.setContent {
            Localized("en-US", LayoutDirection.Ltr) { Screen(MemoriesScreenState.Ready(DAY, CARDS), onOpenMemory = { card, today -> opened += card.cohort to today }) }
        }

        compose.onNodeWithText("On this day · Monday, November 16").assertIsDisplayed().assert(isHeading())
        val unfinished = compose.onNodeWithContentDescription("3 months ago, Sunday, August 16, 2026, 9 items, Continue, item 4 of 9")
        val seen = compose.onNodeWithContentDescription("1 year ago, Sunday, November 16, 2025, 1 item, Seen")
        val fresh = compose.onNodeWithContentDescription("2 years ago, Saturday, November 16, 2024, 2 items")
        val grid = compose.onNodeWithTag(MEMORIES_GRID_TEST_TAG)
        listOf("2 years ago", "1 year ago", "3 months ago").forEach { grid.performScrollToNode(hasContentDescription(it, substring = true)) }
        listOf(fresh, seen, unfinished).forEach {
            it.performScrollTo().assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)).assert(hasClickAction())
        }
        compose.onAllNodes(hasAnyAncestor(hasClickAction() and hasAnyAncestor(hasTestTag(MEMORIES_GRID_TEST_TAG))))
            .assertCountEquals(0)
        listOf("9 items", "3 months ago", "Continue · 4 of 9", "Seen").forEach { compose.onNodeWithText(it).assertDoesNotExist() }
        assertEquals(
            "Play memory",
            unfinished.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )

        unfinished.performClick()
        compose.runOnIdle { assertEquals(listOf(CARDS[0].cohort to TODAY), opened) }

        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        compose.waitUntil(5_000) {
            unfinished.performSemanticsAction(SemanticsActions.RequestFocus)
            unfinished.fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false }
        }
        unfinished.assertIsFocused().performKeyInput { pressKey(Key.Enter) }
        unfinished.performKeyInput { pressKey(Key.Spacebar) }
        compose.runOnIdle { assertEquals(List(3) { CARDS[0].cohort to TODAY }, opened) }
    }

    @Test
    fun emptyDayExplainsTheAlbumsAndOffersToChooseThem() {
        var choosing = 0
        compose.setContent { Localized("en-US", LayoutDirection.Ltr) { Screen(MemoriesScreenState.Empty, onChooseAlbums = { choosing++ }) } }

        compose.onNodeWithText("Memories").assertIsDisplayed()
        compose.onNodeWithText("No milestones today").assertIsDisplayed()
        compose.onNodeWithText("albums in Memories", substring = true).assertIsDisplayed()
        compose.onAllNodes(hasTestTag(MEMORIES_GRID_TEST_TAG)).assertCountEquals(0)
        compose.onNode(hasText("Choose albums") and hasClickAction()).performClick()
        compose.runOnIdle { assertEquals(1, choosing) }
    }

    @Test
    fun theOverflowMenuOpensTheAlbumChooser() {
        var choosing = 0
        compose.setContent {
            Localized("en-US", LayoutDirection.Ltr) { Screen(MemoriesScreenState.Ready(DAY, CARDS), onChooseAlbums = { choosing++ }) }
        }

        compose.onNodeWithContentDescription("Settings").assertIsDisplayed()
        compose.onNodeWithContentDescription("More options").performClick()
        compose.onNodeWithText("Choose albums").performClick()
        compose.runOnIdle { assertEquals(1, choosing) }
    }

    @Test
    fun aPhoneShowsTwoCompactPortraitCardsPerRow() {
        compose.setContent {
            Localized("en-US", LayoutDirection.Ltr) {
                Screen(
                    MemoriesScreenState.Ready(DAY, CARDS),
                    modifier = Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(360.dp, 800.dp),
                )
            }
        }

        val first = compose.onNodeWithContentDescription("3 months ago", substring = true).getUnclippedBoundsInRoot()
        val second = compose.onNodeWithContentDescription("1 year ago", substring = true).getUnclippedBoundsInRoot()
        assertEquals(first.top, second.top)
        assertTrue(second.left > first.right)
        assertEquals(158f, first.width.value, 1f)
        assertEquals(158f * 4f / 3f, first.height.value, 1f)
    }

    @Test
    fun arabicCardsUseArabicPluralsDatesAndRightToLeftLayout() {
        val arabic = Locale.forLanguageTag("ar")
        val numbers = NumberFormat.getIntegerInstance(arabic)
        compose.setContent { Localized("ar", LayoutDirection.Rtl) { Screen(MemoriesScreenState.Ready(DAY, CARDS)) } }

        compose.onNodeWithText("الذكريات").assertIsDisplayed()
        compose.onNodeWithText("في مثل هذا اليوم", substring = true).assertIsDisplayed()
        compose.onNodeWithContentDescription("قبل ${numbers.format(3)} أشهر", substring = true)
            .assert(descriptionContains("${numbers.format(9)} عناصر"))
            .assert(descriptionContains("متابعة، العنصر ${numbers.format(4)} من ${numbers.format(9)}"))
            .assert(descriptionContains("أغسطس"))
        val grid = compose.onNodeWithTag(MEMORIES_GRID_TEST_TAG)
        grid.performScrollToNode(hasContentDescription("قبل سنة واحدة", substring = true))
        compose.onNodeWithContentDescription("قبل سنة واحدة", substring = true)
            .assert(descriptionContains("عنصر واحد"))
            .assert(descriptionContains("تمت المشاهدة"))
        grid.performScrollToNode(hasContentDescription("قبل سنتين", substring = true))
        compose.onNodeWithContentDescription("قبل سنتين", substring = true).assert(descriptionContains("عنصران"))
        val title = compose.onNodeWithText("الذكريات").getUnclippedBoundsInRoot()
        val settings = compose.onNodeWithContentDescription("الإعدادات").getUnclippedBoundsInRoot()
        assertTrue(settings.right <= title.left)
    }

    @Test
    fun halfYearCardsSitBetweenTheYearsAndSayHowLongAgoInBothLanguages() {
        val cards = listOf(
            card(MemoryMilestoneUnit.YEARS, 1, TODAY.minusYears(1), count = 1),
            card(MemoryMilestoneUnit.HALF_YEARS, 1, TODAY.minusMonths(18), count = 1),
            card(MemoryMilestoneUnit.YEARS, 2, TODAY.minusYears(2), count = 1),
            card(MemoryMilestoneUnit.HALF_YEARS, 2, TODAY.minusMonths(30), count = 1),
            card(MemoryMilestoneUnit.HALF_YEARS, 3, TODAY.minusMonths(42), count = 1),
            card(MemoryMilestoneUnit.HALF_YEARS, 11, TODAY.minusMonths(138), count = 1),
        )
        var english by mutableStateOf(true)
        compose.setContent {
            if (english) Localized("en-US", LayoutDirection.Ltr) { Screen(MemoriesScreenState.Ready(DAY, cards)) }
            else Localized("ar", LayoutDirection.Rtl) { Screen(MemoriesScreenState.Ready(DAY, cards)) }
        }

        val grid = compose.onNodeWithTag(MEMORIES_GRID_TEST_TAG)
        val year = compose.onNodeWithContentDescription("1 year ago, ", substring = true).getUnclippedBoundsInRoot()
        val half = compose.onNodeWithContentDescription("1.5 years ago, Friday, May 16, 2025", substring = true)
            .getUnclippedBoundsInRoot()
        assertEquals(year.top, half.top)
        assertTrue(half.left > year.right)
        listOf(
            "2.5 years ago, Thursday, May 16, 2024",
            "3.5 years ago, Tuesday, May 16, 2023",
            "11.5 years ago, Saturday, May 16, 2015",
        ).forEach { grid.performScrollToNode(hasContentDescription(it, substring = true)) }

        english = false
        val numbers = NumberFormat.getIntegerInstance(Locale.forLanguageTag("ar"))
        listOf(
            "قبل سنة ونصف، ",
            "قبل سنتين ونصف، ",
            "قبل ${numbers.format(3)} سنوات ونصف، ",
            "قبل ${numbers.format(11)} سنة ونصف، ",
        ).forEach {
            grid.performScrollToNode(hasContentDescription(it, substring = true))
            compose.onNodeWithContentDescription(it, substring = true).assertExists()
        }
    }

    @Test
    fun verticalHingeFlowsCardsThroughBothSafeRegions() {
        compose.setContent {
            Localized("en-US", LayoutDirection.Ltr) {
                Screen(
                    MemoriesScreenState.Ready(DAY, CARDS),
                    modifier = Modifier.wrapContentSize(Alignment.TopStart, unbounded = true).requiredSize(700.dp, 800.dp),
                    layoutRegions = listOf(
                        MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 340f, 800f), 152f),
                        MjRootLayoutRegion(MjLayoutBounds(360f, 0f, 700f, 800f), 0f),
                    ),
                )
            }
        }

        val first = compose.onNodeWithContentDescription("3 months ago", substring = true).getUnclippedBoundsInRoot()
        val second = compose.onNodeWithContentDescription("1 year ago", substring = true).getUnclippedBoundsInRoot()
        assertTrue(first.left >= 0.dp && first.right <= 340.dp)
        assertTrue(second.left >= 360.dp && second.right <= 700.dp)
        compose.onAllNodes(hasTestTag(MEMORIES_GRID_TEST_TAG)).assertCountEquals(2)
    }

    @Composable
    private fun Screen(
        state: MemoriesScreenState,
        modifier: Modifier = Modifier,
        layoutRegions: List<MjRootLayoutRegion> = emptyList(),
        onOpenMemory: (MemoryCard, LocalDate) -> Unit = { _, _ -> },
        onChooseAlbums: () -> Unit = {},
    ) {
        MjGalleryTheme {
            MemoriesScreen(
                state = state,
                previewRenderer = PreviewRenderer { _, tileModifier -> Box(tileModifier) },
                onOpenMemory = onOpenMemory,
                onRequestAccess = {},
                onRetry = {},
                onOpenSettings = {},
                modifier = modifier,
                layoutRegions = layoutRegions,
                onChooseAlbums = onChooseAlbums,
            )
        }
    }

    @Composable
    private fun Localized(languageTag: String, direction: LayoutDirection, content: @Composable () -> Unit) {
        val configuration = Configuration(LocalConfiguration.current).apply { setLocale(Locale.forLanguageTag(languageTag)) }
        val context = LocalContext.current.createConfigurationContext(configuration)
        CompositionLocalProvider(
            LocalContext provides context,
            LocalConfiguration provides configuration,
            LocalLayoutDirection provides direction,
            content = content,
        )
    }

    private fun descriptionContains(part: String) = SemanticsMatcher("description contains $part") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { part in it }
    }

    private companion object {
        val ZONE: ZoneId = ZoneId.of("America/Los_Angeles")
        val TODAY: LocalDate = LocalDate.of(2026, 11, 16)
        val DAY = MemoryDay(TODAY, ZONE)
        val CARDS = listOf(
            card(MemoryMilestoneUnit.MONTHS, 3, TODAY.minusMonths(3), count = 9, seen = true, resumeOrdinal = 3),
            card(MemoryMilestoneUnit.YEARS, 1, TODAY.minusYears(1), count = 1, seen = true),
            card(MemoryMilestoneUnit.YEARS, 2, TODAY.minusYears(2), count = 2),
        )

        fun card(
            unit: MemoryMilestoneUnit,
            amount: Int,
            date: LocalDate,
            count: Int,
            seen: Boolean = false,
            resumeOrdinal: Int? = null,
        ): MemoryCard {
            val tiles = List(minOf(count, 2)) { tile(amount * 100L + it + unit.ordinal * 10_000L) }
            return MemoryCard(
                cohort = MemoryCohort(MemoryMilestone(unit, amount), date.toEpochDay(), ZONE.id),
                count = count,
                cover = tiles.last(),
                start = tiles.first(),
                seen = seen,
                resume = resumeOrdinal?.let { MemoryResume(tiles.first().key, it, 0L, tiles.first()) },
            )
        }

        fun tile(id: Long) = MediaTile(
            requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull()),
            "$id.jpg", "image/jpeg", 4000, 3000, 0, 0, 0, 1, 1,
        )
    }
}
