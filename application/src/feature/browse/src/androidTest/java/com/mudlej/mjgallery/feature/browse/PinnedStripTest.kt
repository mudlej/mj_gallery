package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MJ_LARGE_HEADER_TAG
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PinnedStripTest {
    @get:Rule val compose = createComposeRule()

    @Test fun collapsedSectionComposesOnlyThreeRowsAndExpandsInline() {
        val pins = pins(200)
        compose.setContent { Strip { PinnedStrip(pins, EMPTY_PREVIEW, null) } }
        compose.waitForIdle()
        assertEquals(9, composedTiles())

        compose.onNodeWithText("Show all (200)").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(200, composedTiles())

        compose.onNodeWithText("Show less").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(9, composedTiles())
    }

    @Test fun fewPinsShowNoToggle() {
        compose.setContent { Strip { PinnedStrip(pins(9), EMPTY_PREVIEW, null) } }
        compose.waitForIdle()
        assertEquals(9, composedTiles())
        assertEquals(0, compose.onAllNodesWithTag("pinned-strip-toggle").fetchSemanticsNodes().size)
    }

    @Test fun expansionSurvivesRecreation() {
        val pins = pins(40)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { Strip { PinnedStrip(pins, EMPTY_PREVIEW, null) } }
        compose.onNodeWithText("Show all (40)").performScrollTo().performClick()
        compose.waitForIdle()
        assertEquals(40, composedTiles())

        restoration.emulateSavedInstanceStateRestore()
        compose.waitForIdle()
        assertEquals(40, composedTiles())
        compose.onNodeWithText("Show less").assertExists()
    }

    @Test fun returnToATileBeyondTheCollapsedRowsExpandsTheSection() {
        val pins = pins(200)
        val expanded = mutableStateOf(false)
        val target = PinnedReturnTarget("return", pins[150].key)
        compose.setContent { Strip { PinnedStrip(pins, EMPTY_PREVIEW, null, expanded = expanded, returnTarget = target) } }
        compose.waitUntil(5_000) { target.tile != null }
        assertTrue(expanded.value)
        compose.onNodeWithTag("pinned-tile:151", useUnmergedTree = true).assertExists()
    }

    @Test fun returnExpandsTheHeaderAndBringsTheTileIntoViewFromDeepInTheGrid() {
        val target = mutableStateOf<PinnedReturnTarget?>(null)
        val pins = pins(6)
        showTimeline(pins, target)
        repeat(4) { compose.onNodeWithTag(SCREEN_TAG).performTouchInput { swipeUp(startY = bottom * 0.95f, endY = bottom * 0.05f) } }
        compose.waitForIdle()
        assertFalse(within(compose.onNodeWithTag("pinned-tile:1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot))

        val pending = PinnedReturnTarget("return", pins[0].key)
        compose.runOnIdle { target.value = pending }
        compose.waitUntil(5_000) { pending.placed }
        compose.waitForIdle()
        assertTrue(within(compose.onNodeWithTag("pinned-tile:1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot))
        assertTrue(within(compose.onNodeWithTag(MJ_LARGE_HEADER_TAG, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot))
        val screen = compose.onNodeWithTag(SCREEN_TAG).fetchSemanticsNode().boundsInRoot
        val firstGridTile = compose.onNodeWithContentDescription("1, item 1 of 60", substring = true).fetchSemanticsNode().boundsInRoot
        assertTrue(firstGridTile.top >= screen.top && firstGridTile.top < screen.bottom)
    }

    @Test fun returnToALateTileExpandsTheSectionAndScrollsTheHeaderToIt() {
        val target = mutableStateOf<PinnedReturnTarget?>(null)
        val pins = pins(40)
        showTimeline(pins, target)
        repeat(4) { compose.onNodeWithTag(SCREEN_TAG).performTouchInput { swipeUp(startY = bottom * 0.95f, endY = bottom * 0.05f) } }
        compose.waitForIdle()

        val pending = PinnedReturnTarget("return", pins[38].key)
        compose.runOnIdle { target.value = pending }
        compose.waitUntil(5_000) { pending.placed }
        compose.waitForIdle()
        assertTrue(within(compose.onNodeWithTag("pinned-tile:39", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot))
        compose.onNodeWithText("Show less").assertExists()
    }

    @Test fun expandedStripTallerThanTheScreenScrollsByDraggingItAndReachesTheGrid() {
        val expanded = mutableStateOf(false)
        showTimeline(pins(40), mutableStateOf(null), expanded)
        assertTrue(within(compose.onNodeWithTag("pinned-tile:1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot))
        compose.runOnIdle { expanded.value = true }
        compose.waitForIdle()
        assertTrue(within(compose.onNodeWithTag("pinned-tile:1", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot))
        assertFalse(within(compose.onNodeWithText("Show less").fetchSemanticsNode().boundsInRoot))
        assertTrue(dragUntil { within(compose.onNodeWithText("Show less").fetchSemanticsNode().boundsInRoot) })
        assertTrue(dragUntil { within(compose.onNodeWithContentDescription("1, item 1 of 60", substring = true).fetchSemanticsNode().boundsInRoot) })
    }

    private fun dragUntil(done: () -> Boolean): Boolean {
        repeat(20) {
            if (done()) return true
            compose.onNodeWithTag(SCREEN_TAG).performTouchInput {
                swipeUp(startY = bottom * 0.8f, endY = bottom * 0.4f, durationMillis = 800)
            }
            compose.waitForIdle()
        }
        return done()
    }

    private fun showTimeline(pins: List<MediaTile>, target: androidx.compose.runtime.State<PinnedReturnTarget?>,
        expanded: androidx.compose.runtime.MutableState<Boolean> = mutableStateOf(false)) {
        val fixture = TimelineScreenFixture(compose)
        val values = (0 until 60).map { fixture.item(it + 1L, it, startsDay = it == 0) }
        val state = fixture.content(itemCount = 60)
        compose.setContent {
            val items = remember { flowOf(PagingData.from(values.map { TimelinePagingItem(state.generationIdentity, it) })) }
                .collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(state, items, state.generationIdentity, GRID, fixture.callbacks(), EMPTY_PREVIEW, EMPTY_PREFETCH,
                        Modifier.width(360.dp).height(SCREEN_HEIGHT.dp).testTag(SCREEN_TAG),
                        pinnedStrip = { PinnedStrip(pins, EMPTY_PREVIEW, null, expanded = expanded,
                            returnTarget = target.value) },
                        pinnedReturn = target.value)
                }
            }
        }
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("timeline-scroll-handle").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private fun within(bounds: Rect): Boolean {
        val screen = compose.onNodeWithTag(SCREEN_TAG).fetchSemanticsNode().boundsInRoot
        return !bounds.isEmpty && bounds.top >= screen.top - 1f && bounds.bottom <= screen.bottom + 1f
    }

    private fun composedTiles(): Int = compose.onAllNodes(PINNED_TILE, useUnmergedTree = true).fetchSemanticsNodes().size

    private fun pins(count: Int): List<MediaTile> = (1..count).map { id ->
        val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, id.toLong()).getOrNull())
        MediaTile(key, "$id.jpg", "image/jpeg", 10, 10, 0, 0, id.toLong(), 1, 1)
    }

    @Composable
    private fun Strip(content: @Composable () -> Unit) {
        CompositionLocalProvider(LocalDensity provides Density(1f)) {
            MjGalleryTheme { Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) { content() } }
        }
    }

    private companion object {
        const val SCREEN_TAG = "pinned-return-screen"
        const val SCREEN_HEIGHT = 500
        val PINNED_TILE = SemanticsMatcher("pinned tile") {
            it.config.getOrNull(SemanticsProperties.TestTag)?.startsWith("pinned-tile:") == true
        }
    }
}
