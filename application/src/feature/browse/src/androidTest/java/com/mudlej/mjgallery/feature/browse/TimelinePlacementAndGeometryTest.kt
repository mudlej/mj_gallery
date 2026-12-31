package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelinePlacementAndGeometryTest {
    @get:Rule val compose = createComposeRule()
    private val fixture by lazy { TimelineScreenFixture(compose) }

    @Test
    fun visiblePixelGeometryDrivesGlobalProgressAtOneHundredThousandItems() = with(fixture) {
        setTimeline(
            content(itemCount = 100_000),
            listOf(item(1, 75_000)),
            modifier = Modifier.width(360.dp).height(500.dp),
            density = Density(1f),
        )

        val range = compose.onNodeWithTag("timeline-scroll-handle")
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        val index = TimelineDayIndex.Builder(REVISION, "UTC").apply {
            append(DEFAULT_DAY, 100_000)
        }.build()
        val model = TimelineNavigation(
            index,
            TimelineDirection.NEWEST_FIRST,
            3,
            116f,
            436f,
            2f,
            2f,
            44f,
            2f,
        )
        assertEquals(model.viewportFraction(75_000, false, 0f), range.current, 0.000001f)
    }

    @Test
    fun deepScrubPlacesGlobalRowsThroughOneAdmittedNavigationRequest() = with(fixture) {
        val selected = AtomicReference<TimelineNavigationRequest>()
        setTimeline(
            content(itemCount = 100_000),
            listOf(item(1, 10, startsDay = true)),
            callbacks = callbacks(navigation = selected::set),
            modifier = Modifier.width(360.dp).height(500.dp),
            density = Density(1f),
        )

        compose.onNodeWithTag("timeline-scroll-handle")
            .performSemanticsAction(SemanticsActions.SetProgress) { action -> action(0.875f) }

        val index = TimelineDayIndex.Builder(REVISION, "UTC").apply {
            append(DEFAULT_DAY, 100_000)
        }.build()
        val model = TimelineNavigation(
            index,
            TimelineDirection.NEWEST_FIRST,
            3,
            116f,
            436f,
            2f,
            2f,
            44f,
            2f,
        )
        val target = model.target(0.875f)
        compose.onNodeWithTag("timeline-row:${target.globalOrdinal}").assertIsDisplayed()
        assertEquals(target, selected.get().position)
        assertEquals(0.875f, selected.get().contentFraction)
    }

    @Test
    fun rejectedHandleRequestCannotScrollThePresentedWindow() = with(fixture) {
        val rejected = AtomicReference<TimelineNavigationRequest>()
        setTimeline(
            content(itemCount = 100_000),
            listOf(item(1, 10, startsDay = true)),
            callbacks = callbacks().copy(
                onNavigationRequested = {
                    rejected.set(it)
                    null
                },
            ),
            modifier = Modifier.width(360.dp).height(500.dp),
            density = Density(1f),
        )

        compose.onNodeWithTag("timeline-scroll-handle")
            .performSemanticsAction(SemanticsActions.SetProgress) { action -> action(0.875f) }

        assertNotNull(rejected.get())
        assertEquals(0.875f, rejected.get().contentFraction)
        compose.onNodeWithContentDescription("1, item 11 of 100000", substring = true).assertIsDisplayed()
        Unit
    }

    @Test
    fun remountedGridStartsAfterTheRetainedAcceptedRequestCursor() = with(fixture) {
        val selected = AtomicReference<TimelineNavigationRequest>()
        setTimeline(
            content(itemCount = 100_000).copy(acceptedRequestCursor = 70),
            listOf(item(1, 10, startsDay = true)),
            callbacks = callbacks(navigation = selected::set),
            modifier = Modifier.width(360.dp).height(500.dp),
            density = Density(1f),
        )

        compose.onNodeWithTag("timeline-scroll-handle")
            .performSemanticsAction(SemanticsActions.SetProgress) { action ->
                assertTrue(action(0.875f))
            }

        assertEquals(71L, selected.get().requestId)
        val range = compose.onNodeWithTag("timeline-scroll-handle")
            .fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo]
        assertEquals(0.875f, range.current, 0.000001f)
    }

    @Test
    fun sameKeyDensityChangeUsesSemanticMediaAnchor() = with(fixture) {
        val restored = AtomicReference<TimelineViewportAnchor>()
        val screenState = mutableStateOf(content(itemCount = 30))
        val densityCallbacks = callbacks(restore = restored::set).copy(
            onReflowRequested = { reflow ->
                restored.set(reflow.anchor)
                screenState.value = screenState.value.copy(
                    settledPlacement = TimelineSettledPlacement(
                        placementId = 10,
                        position = TimelinePlacementTarget(
                            reflow.anchor.position,
                            reflow.globalOrdinal,
                            reflow.anchor.presentationRevision,
                        ),
                        pixelOffset = reflow.anchor.pixelOffset,
                    ),
                )
                true
            },
            onPlacementAcknowledged = { _, _ ->
                screenState.value = screenState.value.copy(settledPlacement = null)
            },
        )
        setTimeline(
            screenState.value,
            (1L..30L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) },
            callbacks = densityCallbacks,
            modifier = Modifier.width(360.dp).height(700.dp),
            density = Density(1f),
            observableState = screenState,
        )
        val tile = compose.onNodeWithContentDescription("7, video", substring = true)
        val gridBounds = compose.onNodeWithTag("timeline-grid").fetchSemanticsNode().boundsInRoot
        val beforeTop = tile.fetchSemanticsNode().boundsInRoot.top
        val focal = tile.fetchSemanticsNode().boundsInRoot.center - gridBounds.topLeft

        compose.onNodeWithTag("timeline-grid").performTouchInput {
            down(0, focal + Offset(-20f, 0f))
            down(1, focal + Offset(20f, 0f))
            moveTo(0, focal + Offset(-30f, 0f))
            moveTo(1, focal + Offset(30f, 0f))
            up(0)
            up(1)
        }

        assertEquals(7L, restored.get().position.key.mediaStoreId)
        assertEquals(REVISION, restored.get().presentationRevision)
        assertEquals(7L, restored.get().position.dateAdded)
        assertEquals(beforeTop, tile.fetchSemanticsNode().boundsInRoot.top, 1f)
    }

    @Test
    fun pinchingGoesPastFiveColumnsInAnAlbumButNotOnTheTimeline() = with(fixture) {
        val phone = TimelineGridProfile.COMPACT
        val five = TimelineGridColumnChoice.FIVE
        for ((configuration, expected) in listOf(
            albumContentGridConfiguration(phone, five) to TimelineGridColumnChoice.SIX,
            TimelineGridConfiguration(phone, five) to null,
        )) {
            val saved = AtomicReference<TimelineGridColumnChoice>()
            setTimeline(
                content(itemCount = 30),
                (1L..30L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) },
                callbacks = callbacks().copy(onGridColumnsChanged = { _, choice ->
                    saved.set(choice)
                    TimelineGridPreferenceWriteResult.SAVED
                }),
                gridConfiguration = configuration,
                modifier = Modifier.width(360.dp).height(700.dp),
                density = Density(1f),
            )
            compose.onNodeWithTag("timeline-grid").performTouchInput {
                down(0, center - Offset(40f, 0f))
                down(1, center + Offset(40f, 0f))
                moveTo(0, center - Offset(32f, 0f))
                moveTo(1, center + Offset(32f, 0f))
                up(0)
                up(1)
            }
            compose.waitForIdle()
            assertEquals(expected, saved.get())
        }
    }

    @Test
    fun settledSuccessorIsPositionedBeforePlacementAcknowledgement() = with(fixture) {
        val values = List(60) { offset ->
            item(id = 8L + offset, ordinal = 50_000 + offset, startsDay = offset == 0)
        }
        val value = values.first()
        val acknowledged = AtomicLong()
        val anchor = AtomicReference<TimelineViewportAnchor>()
        val settled = TimelinePlacementTarget(
            value.position,
            value.globalOrdinal,
            value.presentationRevision,
        )
        setTimeline(
            content(
                itemCount = 100_000,
                placement = TimelineSettledPlacement(4, settled, pixelOffset = -12),
            ),
            values,
            callbacks = callbacks(anchor = anchor::set, acknowledged = acknowledged::set),
        )

        compose.waitUntil(5_000) { acknowledged.get() == 4L }
        compose.onNodeWithContentDescription("8, item 50001 of 100000", substring = true).assertIsDisplayed()
        assertEquals(value.position.key, anchor.get().position.key)
        assertEquals(-12, anchor.get().pixelOffset)
    }

    @Test
    fun disjointRegionsKeepOneGridOneScrubberAndOneFocusOrder() = with(fixture) {
        setTimeline(
            content(itemCount = 10),
            (1L..10L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) },
            modifier = Modifier.width(360.dp).height(700.dp),
            density = Density(1f),
            layoutRegions = listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 174f, 700f), 0f),
                MjRootLayoutRegion(MjLayoutBounds(186f, 0f, 360f, 700f), 0f),
            ),
        )

        assertEquals(1, compose.onAllNodesWithTag("timeline-grid").fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithTag("timeline-scroll-handle").fetchSemanticsNodes().size)
        assertEquals(
            1,
            compose.onAllNodes(
                SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading),
            ).fetchSemanticsNodes().size,
        )
    }

    @Test
    fun settledTileSizeReachesPreviewWithoutASecondLayoutComposition() = with(fixture) {
        val requestedEdge = AtomicInteger()
        setTimeline(
            content(itemCount = 6),
            (1L..6L).mapIndexed { index, id -> item(id, index, startsDay = index == 0) },
            modifier = Modifier.width(360.dp).height(700.dp),
            density = Density(1f),
            preview = TimelinePreview { _, _, _, edgePx, modifier ->
                requestedEdge.compareAndSet(0, edgePx)
                Box(modifier)
            },
        )

        compose.waitUntil(5_000) { requestedEdge.get() > 0 }
        assertEquals(116, requestedEdge.get())
    }
}
