package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlinx.coroutines.flow.flowOf

@RunWith(AndroidJUnit4::class)
class TimelineTopViewerReturnTest {
    @get:Rule val compose = createComposeRule()

    @Test fun returningAfterALibraryChangeKeepsTheTopDayHeaderInPlace() {
        val fixture = TimelineScreenFixture(compose)
        fun values(revision: Long) = (0 until 60).map { ordinal ->
            fixture.item(ordinal + 1L, ordinal, revision, DEFAULT_DAY - ordinal / 6, ordinal % 6 == 0)
        }
        fun index(revision: Long) = TimelineDayIndex.Builder(revision, "UTC").apply {
            for (day in 9 downTo 0) append(DEFAULT_DAY - day, 6)
        }.build()
        val state = mutableStateOf(fixture.content(itemCount = 60).copy(navigationIndex = index(REVISION)))
        val callbacks = fixture.callbacks(acknowledged = { state.value = state.value.copy(settledPlacement = null) })
        compose.setContent {
            val current = state.value
            val items = remember(current.presentationRevision, current.generationIdentity) {
                flowOf(PagingData.from(values(current.presentationRevision).map { TimelinePagingItem(current.generationIdentity, it) }))
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(current, items, current.generationIdentity, GRID, callbacks, EMPTY_PREVIEW, EMPTY_PREFETCH,
                        Modifier.width(360.dp).height(500.dp))
                }
            }
        }
        compose.waitUntil(5000) { compose.onAllNodesWithTag("timeline-scroll-handle").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        val first = compose.onNodeWithContentDescription("1, item 1 of 60", substring = true)
        first.assertIsDisplayed()
        val before = first.fetchSemanticsNode().boundsInRoot.top

        val changed = REVISION + 1
        val opened = values(changed)[5]
        compose.runOnIdle {
            state.value = state.value.copy(
                presentationRevision = changed,
                generationIdentity = GENERATION.copy(generationId = 2),
                navigationIndex = index(changed),
                settledPlacement = TimelineSettledPlacement(1,
                    TimelinePlacementTarget(opened.position, opened.globalOrdinal, changed), 0, viewerReturn = true),
            )
        }
        compose.waitUntil(5000) { state.value.settledPlacement == null }
        compose.waitForIdle()
        first.assertIsDisplayed()
        assertEquals("Back after a library change must not scroll past the top day header", before,
            first.fetchSemanticsNode().boundsInRoot.top, 1f)
    }
}
