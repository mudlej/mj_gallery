package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollToKey
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.design.MjLayoutBounds
import com.mudlej.mjgallery.design.MjRootLayoutRegion
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineRound2RegressionTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun partiallyOffscreenMediaCapturesNegativeActualPixelOffset() {
        val captured = AtomicReference<TimelineViewportAnchor>()
        setTimeline(
            values = (0 until 40).map(::item),
            callbacks = callbacks(anchor = captured::set),
            modifier = Modifier,
            widthDp = 240,
            heightDp = 500,
        )
        val grid = compose.onNodeWithTag("timeline-grid")
        grid.performScrollToKey("${DAY.toEpochDay()}:10")
        grid.performTouchInput {
            down(center)
            moveBy(Offset(0f, -31f), delayMillis = 500)
            up()
        }
        compose.waitForIdle()

        assertTrue(
            "A media item above the viewport origin must retain its signed negative offset",
            requireNotNull(captured.get()).pixelOffset < 0,
        )
    }

    @Test
    fun separatingVerticalHingeUsesBothSafeRegionsWithoutCrossingTheGutter() {
        setTimeline(
            values = (0 until 60).map(::item),
            callbacks = callbacks(),
            modifier = Modifier,
            widthDp = 600,
            heightDp = 700,
            regions = listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 290f, 700f), 0f),
                MjRootLayoutRegion(MjLayoutBounds(310f, 0f, 600f, 700f), 0f),
            ),
        )

        val mediaBounds = compose.onAllNodes(MEDIA_NODE).fetchSemanticsNodes()
            .map { node -> node.boundsInRoot }
        assertTrue(mediaBounds.isNotEmpty())
        assertTrue(
            "Timeline content must flow through the safe region before the hinge",
            mediaBounds.any { bounds -> bounds.center.x < 290f },
        )
        assertTrue(
            "Timeline content must continue through the safe region after the hinge",
            mediaBounds.any { bounds -> bounds.center.x > 310f },
        )
        assertTrue(
            "No Timeline tile may cross the separating hinge",
            mediaBounds.all { bounds -> bounds.right <= 290f || bounds.left >= 310f },
        )
    }

    @Test
    fun hingeRowsReadFromTheStartRegionAcrossTheGutterInLtr() = assertHingeReadingOrder(LayoutDirection.Ltr)

    @Test
    fun hingeRowsReadFromTheStartRegionAcrossTheGutterInRtl() = assertHingeReadingOrder(LayoutDirection.Rtl)

    private fun assertHingeReadingOrder(layoutDirection: LayoutDirection) {
        setTimeline(
            values = (0 until 60).map(::item),
            callbacks = callbacks(),
            modifier = Modifier,
            widthDp = 600,
            heightDp = 700,
            regions = listOf(
                MjRootLayoutRegion(MjLayoutBounds(0f, 0f, 290f, 700f), 0f),
                MjRootLayoutRegion(MjLayoutBounds(310f, 0f, 600f, 700f), 0f),
            ),
            layoutDirection = layoutDirection,
        )
        val bounds = compose.onAllNodes(MEDIA_NODE).fetchSemanticsNodes().associate { node ->
            node.config[SemanticsProperties.ContentDescription].first().substringBefore(',') to node.boundsInRoot
        }
        val inStart: (androidx.compose.ui.geometry.Rect) -> Boolean =
            if (layoutDirection == LayoutDirection.Ltr) { it -> it.right <= 290f } else { it -> it.left >= 310f }
        assertTrue(inStart(requireNotNull(bounds["media-0"])))
        assertTrue(inStart(requireNotNull(bounds["media-1"])))
        assertTrue(!inStart(requireNotNull(bounds["media-2"])))
        assertTrue(inStart(requireNotNull(bounds["media-3"])))
        assertTrue(bounds.values.all { it.right <= 290f || it.left >= 310f })
        val header = compose.onNodeWithTag("timeline-day:${DAY.toEpochDay()}").fetchSemanticsNode().boundsInRoot
        assertTrue("A day header may not cross the hinge", inStart(header))
        val handle = compose.onNodeWithTag("timeline-scroll-handle").fetchSemanticsNode().boundsInRoot
        assertTrue("The scroll handle stays in the end region", !inStart(handle) && (handle.right <= 290f || handle.left >= 310f))
    }

    @Test
    fun rtlMirrorsEachGridRowWithoutReversingChronology() {
        setTimeline(
            values = (0 until 6).map(::item),
            callbacks = callbacks(),
            modifier = Modifier,
            widthDp = 360,
            heightDp = 500,
            layoutDirection = LayoutDirection.Rtl,
        )

        val bounds = compose.onAllNodes(MEDIA_NODE).fetchSemanticsNodes()
            .associate { node ->
                val description = requireNotNull(
                    node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
                        .firstOrNull(),
                )
                description.substringBefore(',') to node.boundsInRoot
            }
        assertTrue(requireNotNull(bounds["media-0"]).left > requireNotNull(bounds["media-1"]).left)
        assertTrue(requireNotNull(bounds["media-1"]).left > requireNotNull(bounds["media-2"]).left)
        assertTrue(requireNotNull(bounds["media-3"]).left > requireNotNull(bounds["media-4"]).left)
        assertTrue(requireNotNull(bounds["media-4"]).left > requireNotNull(bounds["media-5"]).left)
    }

    private fun setTimeline(
        values: List<TimelinePageItem>,
        callbacks: TimelineCallbacks,
        modifier: Modifier,
        widthDp: Int,
        heightDp: Int,
        regions: List<MjRootLayoutRegion> = emptyList(),
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) {
        compose.setContent {
            val pagingItems = remember(values) {
                flowOf(
                    PagingData.from(values.map { item -> TimelinePagingItem(GENERATION, item) }),
                )
            }
                .collectAsLazyPagingItems()
            CompositionLocalProvider(
                LocalDensity provides Density(1f),
                LocalLayoutDirection provides layoutDirection,
            ) {
                MjGalleryTheme {
                    TimelineScreen(
                        state = TimelineScreenState.Content(
                            scope = FULL,
                            itemCount = 100_000,
                            presentationRevision = REVISION,
                            generationIdentity = GENERATION,
                            navigationIndex = TimelineDayIndex.Builder(REVISION, "UTC").apply {
                                append(DAY.toEpochDay(), 50_000)
                                append(DAY.toEpochDay() + 1, 50_000)
                            }.build(),
                            settledPlacement = null,
                        ),
                        items = pagingItems,
                        pagingGenerationIdentity = GENERATION,
                        gridConfiguration = GRID,
                        callbacks = callbacks,
                        preview = EMPTY_PREVIEW,
                        previewPrefetchLifecycle = EMPTY_PREVIEW_PREFETCH,
                        modifier = modifier.width(widthDp.dp).height(heightDp.dp),
                        layoutRegions = regions,
                    )
                }
            }
        }
        compose.onNodeWithTag("timeline-grid").fetchSemanticsNode()
    }

    private fun callbacks(
        anchor: (TimelineViewportAnchor) -> Unit = {},
    ) = TimelineCallbacks(
        onRequestAccess = {},
        onChangeAccess = {},
        onRetry = {},
        onOpenSettings = {},
        onGridColumnsChanged = { _, _ -> TimelineGridPreferenceWriteResult.SAVED },
        onNavigationRequested = { it },
        onReflowRequested = { false },
        onViewportAnchorChanged = anchor,
        onPlacementAcknowledged = { _, _ -> },
        onPlacementRejected = {},
    )

    private fun item(ordinal: Int): TimelinePageItem {
        val key = requireNotNull(
            MediaKey.create("external_primary", MediaKind.IMAGE, ordinal.toLong() + 1).getOrNull(),
        )
        val tile = MediaTile(
            key = key,
            displayName = "media-$ordinal",
            mimeType = "image/jpeg",
            width = 10,
            height = 10,
            durationMillis = 0,
            timelineInstant = DAY_START + 100_000L - ordinal,
            dateAdded = 100_000L - ordinal,
            generationModified = 1,
            size = 1,
        )
        return TimelinePageItem(
            media = tile,
            position = TimelinePosition(tile.timelineInstant, tile.dateAdded, key),
            globalOrdinal = 50_000 + ordinal,
            presentationRevision = REVISION,
            epochDay = DAY.toEpochDay(),
            startsEpochDay = ordinal == 0,
        )
    }

    private companion object {
        const val REVISION = 11L
        val DAY: LocalDate = LocalDate.of(2026, 8, 31)
        val DAY_START: Long = DAY.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val FULL = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val GRID = TimelineGridConfiguration(
            TimelineGridProfile.COMPACT,
            TimelineGridColumnChoice.THREE,
        )
        val GENERATION = TimelineGenerationIdentity(
            1L,
            TimelineQuery(TimelineDirection.NEWEST_FIRST, "UTC"),
        )
        val EMPTY_PREVIEW = TimelinePreview { _, _, _, _, modifier -> Box(modifier) }
        val MEDIA_NODE = SemanticsMatcher("Timeline media node") { node ->
            node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() }
                .any { description -> description.startsWith("media-") }
        }
    }
}
