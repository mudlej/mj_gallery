package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineViewerReturnGeometryTest {
    @get:Rule val compose = createComposeRule()

    @Test fun completingTheDateIndexAfterViewerReturnKeepsThePlacedViewport() = checkReturn(LayoutDirection.Ltr)
    @Test fun completingTheDateIndexAfterViewerReturnKeepsThePlacedViewportInRtl() = checkReturn(LayoutDirection.Rtl)

    private fun checkReturn(direction: LayoutDirection) {
        val fixture = TimelineScreenFixture(compose)
        val values = (120 until 180).map { ordinal ->
            fixture.item(ordinal + 1L, ordinal, epochDay = DEFAULT_DAY - ordinal / 6,
                startsDay = ordinal % 6 == 0)
        }
        val origin = values[12]
        val exited = values[15]
        val placement = TimelineSettledPlacement(1,
            TimelinePlacementTarget(exited.position, exited.globalOrdinal, REVISION), 0,
            viewerReturn = true,
            previousViewport = TimelineViewportAnchor(origin.position, REVISION, -17, GENERATION, origin.globalOrdinal))
        val state = mutableStateOf(fixture.content(itemCount = 600, placement = placement).copy(navigationIndex = null))
        fixture.setTimeline(state.value, values,
            callbacks = fixture.callbacks(acknowledged = { state.value = state.value.copy(settledPlacement = null) }),
            observableState = state, modifier = Modifier.width(360.dp).height(500.dp), density = Density(1f),
            layoutDirection = direction)
        compose.waitUntil(5000) { state.value.settledPlacement == null }
        val tile = compose.onNodeWithContentDescription("136, item 136 of 600", substring = true)
        tile.assertIsDisplayed()
        val before = tile.fetchSemanticsNode().boundsInRoot.top
        compose.runOnIdle {
            state.value = state.value.copy(navigationIndex = TimelineDayIndex.Builder(REVISION, "UTC").apply {
                for (day in 99 downTo 0) append(DEFAULT_DAY - day, 6)
            }.build())
        }
        compose.waitUntil(5000) { compose.onAllNodesWithTag("timeline-scroll-handle").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        tile.assertIsDisplayed()
        assertEquals("Preparing the full date index must not move the returned image", before,
            tile.fetchSemanticsNode().boundsInRoot.top, 1f)
    }
}
