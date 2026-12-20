package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import java.text.DateFormat
import java.time.LocalDate
import java.util.Date
import java.util.TimeZone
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
            compose.onAllNodes(hasContentDescription("8, GIF, item 2 of 2", substring = true)).fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription("7, video, duration 01:05, item 1 of 2", substring = true))
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun photoTilesAnnounceNamePositionKindAndDateTime() {
        val fixture = TimelineScreenFixture(compose)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val day = LocalDate.of(2026, 8, 30)
        val favorite = fixture.item(9, 0, epochDay = day.toEpochDay(), startsDay = true)
        val plain = fixture.item(10, 1, epochDay = day.toEpochDay())
        val instant = favorite.media.timelineInstant
        fixture.setTimeline(fixture.content(itemCount = 2, epochDay = day.toEpochDay()), listOf(favorite, plain))
        val locale = context.resources.configuration.locales[0]
        val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, locale).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(instant))
        val favoriteDescription = detailed(context, context.getString(R.string.browse_timeline_item_position, "9", 1, 2), date)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription(favoriteDescription)).fetchSemanticsNodes().isNotEmpty()
        }
        val plainDescription = detailed(context, context.getString(R.string.browse_timeline_item_position, "10", 2, 2), date)
        compose.waitUntil(5_000) {
            compose.onAllNodes(hasContentDescription(plainDescription)).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun detailed(context: android.content.Context, positioned: String, date: String) =
        context.getString(R.string.browse_media_detail,
            context.getString(R.string.browse_media_detail, positioned, context.getString(R.string.browse_media_photo)), date)

    @Test fun lastViewedLabelIsNotASeparateTalkBackStop() {
        compose.setContent { MjGalleryTheme { Box { LastViewedLabel() } } }
        compose.onNodeWithTag("timeline-last-viewed", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("Last viewed", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Last viewed").assertDoesNotExist()
    }
}
