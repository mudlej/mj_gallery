package com.mudlej.mjgallery.feature.browse

import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineTileDescriptionTest {
    @get:Rule val compose = createComposeRule()

    @Test fun videoAndGifTilesAnnounceDurationAndType() {
        val fixture = TimelineScreenFixture(compose)
        val video = fixture.item(7, 0, startsDay = true)
        val gif = fixture.item(8, 1).let { it.copy(media = it.media.copy(mimeType = "image/gif")) }
        fixture.setTimeline(fixture.content(itemCount = 2), listOf(video, gif))

        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("video, duration 01:05", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("8, GIF", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
    }
}
