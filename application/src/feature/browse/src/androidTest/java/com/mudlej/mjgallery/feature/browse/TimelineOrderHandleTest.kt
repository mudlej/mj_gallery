package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.mudlej.mjgallery.domain.media.MediaSortField
import com.mudlej.mjgallery.domain.media.TimelineDirection
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineOrderHandleTest {
    @get:Rule val compose = createComposeRule()

    @Test fun theHandleReturnsWhenOnlyTheDirectionChangesAroundTheSameDayIndex() {
        val fixture = TimelineScreenFixture(compose)
        val values = (0 until 60).map { fixture.item(it + 1L, it) }
        val newest = fixture.content(itemCount = 600, generationId = 1)
        val state = mutableStateOf<TimelineScreenState>(newest)
        fixture.setTimeline(newest, values, observableState = state, modifier = Modifier.width(360.dp).height(500.dp),
            density = Density(1f))
        awaitHandle()

        val oldest = fixture.content(itemCount = 600, direction = TimelineDirection.OLDEST_FIRST, generationId = 2)
            .copy(navigationIndex = newest.navigationIndex)
        compose.runOnIdle { state.value = oldest }
        awaitHandle()

        val added = oldest.copy(generationIdentity = oldest.generationIdentity.copy(generationId = 3,
            query = oldest.generationIdentity.query.copy(field = MediaSortField.DATE_ADDED)))
        compose.runOnIdle { state.value = added }
        awaitHandle()

        compose.runOnIdle { state.value = newest.copy(generationIdentity = newest.generationIdentity.copy(generationId = 4)) }
        awaitHandle()
    }

    private fun awaitHandle() {
        compose.waitForIdle()
        compose.waitUntil(5_000) { compose.onAllNodesWithTag("timeline-scroll-handle").fetchSemanticsNodes().isNotEmpty() }
    }
}
