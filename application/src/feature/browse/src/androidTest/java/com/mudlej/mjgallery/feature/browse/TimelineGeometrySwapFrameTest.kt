package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineGeometrySwapFrameTest {
    @get:Rule val compose = createComposeRule()

    private val fixture by lazy { TimelineScreenFixture(compose) }
    private val dropped = CopyOnWriteArrayList<MediaKey>()
    private val tracked = (6_040 until 6_043).map { key(it) }

    @Test fun theFullDayIndexArrivingDeepInTheTimelineKeepsTheShownRows() {
        val state = mutableStateOf(fixture.content(itemCount = DAYS * PER_DAY).copy(navigationIndex = index(REVISION),
            settledPlacement = placement(REVISION)))
        show(state) { 6_000 until 6_120 }
        awaitFullLayout()
        assertEquals(emptyList<MediaKey>(), dropped.toList())
    }

    @Test fun aNewRevisionDeepInTheTimelineKeepsTheShownRows() {
        val state = mutableStateOf(fixture.content(itemCount = DAYS * PER_DAY).copy(navigationIndex = index(REVISION),
            settledPlacement = placement(REVISION)))
        show(state) { if (it == REVISION) 6_000 until 6_120 else 5_990 until 6_130 }
        awaitFullLayout()
        dropped.clear()

        val changed = REVISION + 1
        compose.runOnIdle { state.value = state.value.copy(contentOutdated = true, settledPlacement = null) }
        compose.runOnIdle {
            state.value = state.value.copy(presentationRevision = changed, generationIdentity = GENERATION.copy(generationId = 2),
                navigationIndex = null, contentOutdated = false, settledPlacement = placement(changed),
                initialItems = (6_010 until 6_070).map { TimelinePagingItem(GENERATION.copy(generationId = 2), value(it, changed)) })
        }
        compose.waitForIdle()
        compose.runOnIdle { state.value = state.value.copy(navigationIndex = index(changed)) }
        compose.waitForIdle()
        assertEquals(emptyList<MediaKey>(), dropped.toList())
    }

    private fun show(state: androidx.compose.runtime.MutableState<TimelineScreenState.Content>, window: (Long) -> IntRange) {
        val callbacks = fixture.callbacks(acknowledged = { state.value = state.value.copy(settledPlacement = null) })
        val preview = TimelinePreview { tile, _, _, _, modifier ->
            DisposableEffect(tile.key) { onDispose { if (tile.key in tracked) dropped += tile.key } }
            Box(modifier)
        }
        compose.setContent {
            val current = state.value
            val items = remember(current.presentationRevision, current.generationIdentity) {
                flowOf(PagingData.from(window(current.presentationRevision).map {
                    TimelinePagingItem(current.generationIdentity, value(it, current.presentationRevision))
                }))
            }.collectAsLazyPagingItems()
            CompositionLocalProvider(LocalDensity provides Density(1f)) {
                MjGalleryTheme {
                    TimelineScreen(current, items, current.generationIdentity, GRID, callbacks, preview, EMPTY_PREFETCH,
                        Modifier.width(360.dp).height(500.dp))
                }
            }
        }
    }

    private fun awaitFullLayout() {
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("timeline-scroll-handle").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    private fun value(ordinal: Int, revision: Long) =
        fixture.item(ordinal + 1L, ordinal, revision, DEFAULT_DAY - ordinal / PER_DAY, ordinal % PER_DAY == 0)

    private fun key(ordinal: Int) = value(ordinal, REVISION).media.key

    private fun placement(revision: Long) = value(6_040, revision).let {
        TimelineSettledPlacement(revision + 1, TimelinePlacementTarget(it.position, it.globalOrdinal, revision), 0, header = true)
    }

    private fun index(revision: Long) = TimelineDayIndex.Builder(revision, "UTC").apply {
        for (day in DAYS - 1 downTo 0) append(DEFAULT_DAY - day, PER_DAY)
    }.build()

    private companion object {
        const val DAYS = 3_000
        const val PER_DAY = 4
    }
}
