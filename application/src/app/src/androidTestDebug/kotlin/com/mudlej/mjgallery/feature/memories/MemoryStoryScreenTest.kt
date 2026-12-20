package com.mudlej.mjgallery.feature.memories

import android.content.res.Configuration
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.Either
import arrow.core.left
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjPalette
import com.mudlej.mjgallery.design.MjThemeMode
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.memories.MemoryCohort
import com.mudlej.mjgallery.domain.memories.MemoryMilestone
import com.mudlej.mjgallery.domain.memories.MemoryMilestoneUnit
import com.mudlej.mjgallery.media.PreviewLoader
import com.mudlej.mjgallery.media.StoryZoomRenderer
import com.mudlej.mjgallery.media.ViewerFrame
import com.mudlej.mjgallery.media.ViewerMediaFailure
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
class MemoryStoryScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private val calls = mutableListOf<String>()
    private val actions = MemoryStoryActions(
        next = { calls += "next" },
        previous = { calls += "previous" },
        togglePlay = { calls += "play" },
        holdStarted = { calls += "hold" },
        holdEnded = { calls += "release" },
        dragStarted = {},
        dragEnded = {},
        toggleMute = { calls += "mute" },
        close = { calls += "close" },
        share = { calls += "share ${it.key.mediaStoreId}" },
        openInViewer = { calls += "viewer ${it.key.mediaStoreId}" },
        previousDay = { calls += "previous day" },
        nextDay = { calls += "next day" },
        zoomChanged = { key, zoomed -> calls += "zoom ${key.mediaStoreId} $zoomed" },
    )

    @Test
    fun theEndScreenOffersTheDaysAroundItAndCloseWithFocusOnTheFirst() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        show(state(PHOTO, 8, 9).copy(ended = true, earlierDay = LocalDate.of(2026, 8, 9), laterDay = LocalDate.of(2026, 9, 2)))

        compose.onNodeWithText("End of this memory").assertIsDisplayed()
        compose.onNodeWithText("Sunday, August 16, 2026", substring = true).assertIsDisplayed()
        val previous = compose.onNodeWithContentDescription("Previous day, Sunday, August 9, 2026")
        val next = compose.onNodeWithContentDescription("Next day, Wednesday, September 2, 2026")
        compose.waitUntil(5_000) { previous.fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false } }
        previous.assertIsFocused()
        listOf("Pause", "Share", "Open in Viewer").forEach { compose.onNodeWithContentDescription(it).assertDoesNotExist() }
        compose.onNodeWithTag(MEMORY_STORY_MEDIA_TEST_TAG).assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        compose.onNodeWithTag(MEMORY_STORY_MEDIA_TEST_TAG).assert(SemanticsMatcher.keyNotDefined(SemanticsActions.RequestFocus))
        listOf(previous, next).forEach { it.assertHeightIsAtLeast(48.dp).assertHasClickAction() }
        val close = compose.onNode(hasText("Close") and hasClickAction()).assertHeightIsAtLeast(48.dp)
        assertTrue(previous.fetchSemanticsNode().boundsInRoot.right <= next.fetchSemanticsNode().boundsInRoot.left)

        compose.onNodeWithTag(MEMORY_STORY_END_TEST_TAG).performTouchInput {
            click(Offset(width * 0.1f, height * 0.1f))
            click(Offset(width * 0.9f, height * 0.1f))
        }
        compose.runOnIdle { assertTrue(calls.isEmpty()) }
        previous.performClick()
        next.performClick()
        close.performClick()
        previous.performKeyInput { pressKey(Key.Escape) }
        compose.runOnIdle { assertEquals(listOf("previous day", "next day", "close", "close"), calls) }
    }

    @Test
    fun theEndScreenButtonsWorkWhenTheFingerMovesDuringTheTap() {
        show(state(PHOTO, 8, 9).copy(ended = true, earlierDay = LocalDate.of(2026, 8, 9), laterDay = LocalDate.of(2026, 9, 2)))

        val previous = compose.onNodeWithContentDescription("Previous day, Sunday, August 9, 2026")
        val next = compose.onNodeWithContentDescription("Next day, Wednesday, September 2, 2026")
        val close = compose.onNode(hasText("Close") and hasClickAction())
        listOf(previous, next, close).forEach { node ->
            node.performTouchInput {
                down(center)
                moveBy(Offset(6f, 0f))
                moveBy(Offset(6f, 0f))
                up()
            }
        }
        compose.runOnIdle { assertEquals(listOf("previous day", "next day", "close"), calls) }
    }

    @Test
    fun aDayThatDoesNotExistHasNoButtonAndAPlainDayIsTitledByItsDate() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        show(state(PHOTO, 0, 9).copy(plainDay = true, ended = true, laterDay = LocalDate.of(2026, 9, 2)))

        compose.onNodeWithText("End of this day").assertIsDisplayed()
        compose.onAllNodes(hasContentDescription("Previous day", substring = true)).assertCountEquals(0)
        val next = compose.onNodeWithContentDescription("Next day, Wednesday, September 2, 2026")
        compose.waitUntil(5_000) { next.fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false } }
        next.performClick()
        compose.runOnIdle { assertEquals(listOf("next day"), calls) }
    }

    @Test
    fun aPlainDayStoryIsTitledByItsDate() {
        show(state(PHOTO, 3, 9).copy(plainDay = true))
        compose.onNodeWithText("Sunday, August 16, 2026").assertIsDisplayed()
        compose.onNodeWithText("3 months ago").assertDoesNotExist()
    }

    @Test
    fun anEndWithoutOtherDaysOffersOnlyClose() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        show(state(PHOTO, 8, 9).copy(ended = true))

        compose.onAllNodes(hasContentDescription(" day, ", substring = true)).assertCountEquals(0)
        val close = compose.onNode(hasText("Close") and hasClickAction())
        compose.waitForIdle()
        compose.waitUntil(5_000) { close.fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false } }
        close.performClick()
        compose.runOnIdle { assertEquals(listOf("close"), calls) }
    }

    @Test
    fun arabicMirrorsTheDayButtonsAndLocalizesTheEndScreen() {
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        compose.setContent {
            Localized("ar-EG", LayoutDirection.Rtl) {
                Story(state(PHOTO, 8, 9).copy(ended = true, earlierDay = LocalDate.of(2026, 8, 9), laterDay = LocalDate.of(2026, 9, 2)))
            }
        }

        compose.onNodeWithText("نهاية هذه الذكرى").assertIsDisplayed()
        val previous = compose.onNodeWithContentDescription("اليوم السابق، ", substring = true)
        val next = compose.onNodeWithContentDescription("اليوم التالي، ", substring = true)
        previous.assert(descriptionContains("أغسطس"))
        next.assert(descriptionContains("سبتمبر"))
        compose.onNode(hasText("إغلاق") and hasClickAction()).assertHasClickAction()
        compose.waitUntil(5_000) { previous.fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false } }
        assertTrue(previous.fetchSemanticsNode().boundsInRoot.left >= next.fetchSemanticsNode().boundsInRoot.right)
        next.performClick()
        previous.performClick()
        compose.runOnIdle { assertEquals(listOf("next day", "previous day"), calls) }
    }

    @Test
    fun everyActionHasALabelledButtonAndTheStoryDescribesItsItemAndPosition() {
        show(state(PHOTO, ordinal = 3, count = 9))

        compose.onNodeWithTag(MEMORY_STORY_PROGRESS_TEST_TAG).assertContentDescriptionEquals("Item 4 of 9")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ProgressBarRangeInfo, ProgressBarRangeInfo(4f, 1f..9f)))
        compose.onNodeWithTag(MEMORY_STORY_COUNTER_TEST_TAG).assertTextEquals("4 / 9")
        compose.onNodeWithText("3 months ago").assertIsDisplayed()
        compose.onNodeWithTag(MEMORY_STORY_MEDIA_TEST_TAG)
            .assert(descriptionStartsWith("Photo, August 16, 2026 · "))
            .assert(SemanticsMatcher.keyNotDefined(androidx.compose.ui.semantics.SemanticsActions.OnClick))
        compose.onNodeWithContentDescription("Mute").assertDoesNotExist()
        compose.onNodeWithContentDescription("Unmute").assertDoesNotExist()
        listOf("Previous", "Pause", "Next", "Share", "Open in Viewer", "Close").forEach {
            compose.onNodeWithContentDescription(it).assertHasClickAction().performClick()
        }
        compose.runOnIdle {
            assertEquals(listOf("previous", "play", "next", "share 7", "viewer 7", "close"), calls)
        }
    }

    @Test
    fun aVideoOffersMuteAndAPausedStoryOffersPlay() {
        show(state(VIDEO, ordinal = 0, count = 2, kind = StoryMediaKind.VIDEO, playing = false, muted = true))

        compose.onNodeWithTag(MEMORY_STORY_MEDIA_TEST_TAG).assert(descriptionStartsWith("Video, August 16, 2026 · "))
        compose.onNodeWithContentDescription("Pause").assertDoesNotExist()
        compose.onNodeWithContentDescription("Play").performClick()
        compose.onNodeWithContentDescription("Unmute").performClick()
        compose.runOnIdle { assertEquals(listOf("play", "mute"), calls) }
    }

    @Test
    fun tapsOnTheStartThirdGoBackAndElsewhereGoForward() {
        show(state(PHOTO, 3, 9))

        val media = compose.onNodeWithTag(MEMORY_STORY_MEDIA_TEST_TAG)
        media.performTouchInput { click(Offset(width * 0.2f, height * 0.5f)) }
        media.performTouchInput { click(Offset(width * 0.5f, height * 0.5f)) }
        media.performTouchInput { click(Offset(width * 0.8f, height * 0.5f)) }
        compose.runOnIdle { assertEquals(listOf("previous", "next", "next"), calls) }
    }

    @Test
    fun arabicMirrorsTheTapZonesAndLocalizesEveryLabel() {
        compose.setContent { Localized("ar-EG", LayoutDirection.Rtl) { Story(state(PHOTO, 3, 9)) } }

        val media = compose.onNodeWithTag(MEMORY_STORY_MEDIA_TEST_TAG)
        media.performTouchInput { click(Offset(width * 0.8f, height * 0.5f)) }
        media.performTouchInput { click(Offset(width * 0.5f, height * 0.5f)) }
        media.performTouchInput { click(Offset(width * 0.2f, height * 0.5f)) }
        compose.runOnIdle { assertEquals(listOf("previous", "next", "next"), calls) }
        listOf("السابق", "إيقاف مؤقت", "التالي", "مشاركة", "فتح في العارض", "إغلاق").forEach {
            compose.onNodeWithContentDescription(it).assertHasClickAction()
        }
        compose.onNodeWithTag(MEMORY_STORY_PROGRESS_TEST_TAG).assert(descriptionStartsWith("العنصر "))
        compose.onNodeWithTag(MEMORY_STORY_MEDIA_TEST_TAG).assert(descriptionStartsWith("صورة، "))
        val previous = compose.onNodeWithContentDescription("السابق").fetchSemanticsNode().boundsInRoot
        val next = compose.onNodeWithContentDescription("التالي").fetchSemanticsNode().boundsInRoot
        assertTrue(previous.left > next.right)
    }

    @Test
    fun keysStepToggleAndClose() {
        show(state(PHOTO, 3, 9))

        val media = compose.onNodeWithTag(MEMORY_STORY_MEDIA_TEST_TAG)
        media.performKeyInput {
            pressKey(Key.DirectionRight)
            pressKey(Key.DirectionLeft)
            pressKey(Key.Spacebar)
            pressKey(Key.MediaPlayPause)
            pressKey(Key.Escape)
        }
        compose.runOnIdle { assertEquals(listOf("next", "previous", "play", "play", "close"), calls) }
    }

    @Test
    fun anUnavailableItemSaysSoAndOffersOnlyStepping() {
        show(state(PHOTO, 3, 9, frame = false, unavailable = true, playing = false))

        compose.onAllNodes(hasText("This item is no longer available")).assertCountEquals(0)
        compose.onAllNodes(hasContentDescription("This item is no longer available")).assertCountEquals(1)
        compose.onNodeWithTag(MEMORY_STORY_MEDIA_TEST_TAG).assertContentDescriptionEquals("This item is no longer available")
        compose.onNodeWithTag(MEMORY_STORY_PROGRESS_TEST_TAG).assertContentDescriptionEquals("Item 4 of 9")
        listOf("Play", "Share", "Open in Viewer").forEach { compose.onNodeWithContentDescription(it).assertIsNotEnabled() }
        compose.onNodeWithContentDescription("Next").performClick()
        compose.onNodeWithContentDescription("Previous").performClick()
        compose.runOnIdle { assertEquals(listOf("next", "previous"), calls) }
    }

    @Test
    fun anItemThatLeftTheStoryShowsNothingOfItsOwn() {
        show(state(PHOTO, 3, 9, frame = false, unavailable = true, removed = true, playing = false))

        compose.onNodeWithTag(MEMORY_STORY_MEDIA_TEST_TAG).assertContentDescriptionEquals("This item is no longer available")
        compose.onAllNodes(hasText("August 16", substring = true)).assertCountEquals(0)
        compose.onAllNodes(hasContentDescription("August 16", substring = true)).assertCountEquals(0)
        listOf("Share", "Open in Viewer").forEach { compose.onNodeWithContentDescription(it).assertIsNotEnabled() }
        compose.onNodeWithText("3 months ago").assertIsDisplayed()
    }

    @Test
    fun aLargeMemoryKeepsTheExactPositionOnOneContinuousBar() {
        show(state(PHOTO, ordinal = 15, count = 31))

        compose.onNodeWithTag(MEMORY_STORY_PROGRESS_TEST_TAG).assertContentDescriptionEquals("Item 16 of 31")
        compose.onNodeWithTag(MEMORY_STORY_COUNTER_TEST_TAG).assertTextEquals("16 / 31")
    }

    @Test
    fun zoomingAStillHidesChromeAndIgnoresStoryGesturesUntilItFitsAgain() {
        val zoom = FakeZoomRenderer()
        show(state(PHOTO, 3, 9), zoom)
        compose.waitUntil(5_000) { zoom.onZoomed != null }
        compose.onNodeWithTag(ZOOM_TEST_TAG).assertIsDisplayed()
        val report = requireNotNull(zoom.onZoomed)
        compose.runOnIdle { report(true) }
        compose.waitForIdle()
        listOf("Previous", "Pause", "Next", "Share", "Open in Viewer", "Close").forEach {
            compose.onNodeWithContentDescription(it).assertDoesNotExist()
        }
        val media = compose.onNodeWithTag(MEMORY_STORY_MEDIA_TEST_TAG)
        media.performTouchInput { click(Offset(width * 0.2f, height * 0.5f)) }
        media.performTouchInput { click(Offset(width * 0.8f, height * 0.5f)) }
        media.performTouchInput { swipeDown() }
        compose.runOnIdle { assertEquals(listOf("zoom 7 true"), calls) }
        compose.runOnIdle { report(false) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Pause").assertIsDisplayed()
        media.performTouchInput { click(Offset(width * 0.5f, height * 0.5f)) }
        compose.runOnIdle { assertEquals(listOf("zoom 7 true", "zoom 7 false", "next"), calls) }
    }

    @Test
    fun aTwoFingerTouchAtRestNeitherStepsNorHolds() {
        val zoom = FakeZoomRenderer()
        show(state(PHOTO, 3, 9), zoom)
        compose.waitUntil(5_000) { zoom.onZoomed != null }
        val media = compose.onNodeWithTag(MEMORY_STORY_MEDIA_TEST_TAG)
        media.performTouchInput {
            down(0, Offset(width * 0.2f, height * 0.5f))
            down(1, Offset(width * 0.8f, height * 0.5f))
            up(0)
            up(1)
        }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(calls.isEmpty()) }
    }

    @Test
    fun aVideoNeverShowsTheZoomable() {
        val zoom = FakeZoomRenderer()
        show(state(VIDEO, 0, 2, kind = StoryMediaKind.VIDEO), zoom)
        compose.waitForIdle()
        compose.onNodeWithTag(ZOOM_TEST_TAG).assertDoesNotExist()
    }

    @Test
    fun theMenuButtonOffersTheItemActionsInOrderAndReportsTheChoice() {
        val picked = mutableListOf<String>()
        show(state(PHOTO, 3, 9), favorite = false, onMenuAction = { action, item -> picked += "$action ${item.key.mediaStoreId}" })

        compose.onNodeWithTag(MEMORY_STORY_MENU_TEST_TAG).assertIsDisplayed().performClick()
        val labels = listOf("Add to favorites", "Details", "Set as wallpaper", "Hide", "Move to Trash", "Open in album")
        labels.forEach { compose.onNodeWithText(it).assertIsDisplayed() }
        val tops = labels.map { compose.onNodeWithText(it).fetchSemanticsNode().boundsInRoot.top }
        assertEquals(tops.sorted(), tops)
        compose.onNodeWithText("Details").performClick()
        compose.waitForIdle()
        compose.runOnIdle { assertEquals(listOf("DETAILS 7"), picked) }
    }

    private fun show(
        state: MemoryStoryState,
        zoom: StoryZoomRenderer? = null,
        favorite: Boolean? = null,
        onMenuAction: (MemoryStoryMenuAction, MediaTile) -> Unit = { _, _ -> },
    ) = compose.setContent { Localized("en-US", LayoutDirection.Ltr) { Story(state, zoom, favorite, onMenuAction) } }

    @Composable
    private fun Story(
        state: MemoryStoryState,
        zoom: StoryZoomRenderer? = null,
        favorite: Boolean? = null,
        onMenuAction: (MemoryStoryMenuAction, MediaTile) -> Unit = { _, _ -> },
    ) {
        MjGalleryTheme(themeMode = MjThemeMode.DARK, palette = MjPalette.VIOLET) {
            MaterialTheme(colorScheme = darkColorScheme(), typography = MaterialTheme.typography) {
                MemoryStoryScreen(
                    state = state,
                    progress = { 0.4f },
                    actions = actions,
                    images = FakeImages,
                    video = null,
                    gif = null,
                    zoom = zoom,
                    onExited = {},
                    favorite = favorite,
                    onMenuAction = onMenuAction,
                    touchExploration = false,
                )
            }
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

    private fun descriptionStartsWith(prefix: String) = SemanticsMatcher("description starts with $prefix") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().any { it.startsWith(prefix) }
    }

    private class FakeFrame(override val source: MediaTile) : ViewerFrame {
        override fun fits(width: Int, height: Int) = true
    }

    private class FakeZoomRenderer : StoryZoomRenderer {
        @Volatile
        var onZoomed: ((Boolean) -> Unit)? = null

        @Composable
        override fun StoryStill(frame: ViewerFrame, modifier: Modifier, onZoomed: (Boolean) -> Unit) {
            this.onZoomed = onZoomed
            Box(modifier.background(Color(0xFF35506B)).testTag(ZOOM_TEST_TAG))
        }
    }

    private object FakeImages : PreviewLoader {
        override fun offerOpening(frame: ViewerFrame): String = ""
        override fun takeOpening(id: String?, source: MediaTile): ViewerFrame? = null
        override fun discardOpening(id: String?) = Unit
        override fun cached(source: MediaTile, width: Int, height: Int): ViewerFrame? = null
        override suspend fun prepare(source: MediaTile, width: Int, height: Int): Either<ViewerMediaFailure, ViewerFrame> =
            ViewerMediaFailure.UNAVAILABLE.left()

        @Composable
        override fun Fit(frame: ViewerFrame, modifier: Modifier) = Box(modifier.background(Color(0xFF35506B)))
    }

    private companion object {
        const val ZOOM_TEST_TAG = "story-zoom"
        val ZONE: ZoneId = ZoneId.of("America/Los_Angeles")
        val TARGET: LocalDate = LocalDate.of(2026, 8, 16)
        val COHORT = MemoryCohort(MemoryMilestone(MemoryMilestoneUnit.MONTHS, 3), TARGET.toEpochDay(), ZONE.id)
        val PHOTO = tile(7, MediaKind.IMAGE, "image/jpeg")
        val VIDEO = tile(8, MediaKind.VIDEO, "video/mp4")

        fun tile(id: Long, kind: MediaKind, mime: String) = MediaTile(
            requireNotNull(MediaKey.create("external_primary", kind, id).getOrNull()),
            "$id", mime, 4000, 3000, 0, TARGET.atTime(10, 14).atZone(ZONE).toInstant().toEpochMilli(), 0, 1, 1,
        )

        fun state(
            item: MediaTile,
            ordinal: Int,
            count: Int,
            kind: StoryMediaKind = StoryMediaKind.STILL,
            frame: Boolean = true,
            unavailable: Boolean = false,
            removed: Boolean = false,
            playing: Boolean = true,
            muted: Boolean = true,
        ) = MemoryStoryState(
            cohort = COHORT,
            item = item,
            kind = kind,
            ordinal = ordinal,
            count = count,
            frame = if (frame) FakeFrame(item) else null,
            unavailable = unavailable,
            removed = removed,
            playing = playing,
            muted = muted,
        )
    }
}
