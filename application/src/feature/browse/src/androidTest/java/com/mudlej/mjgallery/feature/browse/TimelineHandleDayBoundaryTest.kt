package com.mudlej.mjgallery.feature.browse

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineHandleDayBoundaryTest {
    @get:Rule val compose = createComposeRule()
    private val fixture by lazy { TimelineScreenFixture(compose) }
    private val older = LocalDate.of(2026, 8, 29).toEpochDay()
    private val newer = older + 1

    @Test
    fun oldestFirstLtr() = assertBoundary(TimelineDirection.OLDEST_FIRST, LayoutDirection.Ltr)

    @Test
    fun oldestFirstRtl() = assertBoundary(TimelineDirection.OLDEST_FIRST, LayoutDirection.Rtl)

    @Test
    fun newestFirstLtr() = assertBoundary(TimelineDirection.NEWEST_FIRST, LayoutDirection.Ltr)

    @Test
    fun newestFirstRtl() = assertBoundary(TimelineDirection.NEWEST_FIRST, LayoutDirection.Rtl)

    private fun assertBoundary(direction: TimelineDirection, layoutDirection: LayoutDirection) = with(fixture) {
        val boundaryDay = if (direction == TimelineDirection.OLDEST_FIRST) newer else older
        val otherDay = if (boundaryDay == newer) older else newer
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val towardOther = context.getString(
            if (direction == TimelineDirection.OLDEST_FIRST) R.string.browse_timeline_earlier_day
            else R.string.browse_timeline_later_day,
        )
        val expected = TimelineDateFormatter(Locale.getDefault()).format(LocalDate.ofEpochDay(boundaryDay), "MMM d yyyy")
        for (heightDp in 560..760 step 8) {
            val selected = AtomicReference<TimelineDateTarget>()
            setTimeline(
                content(itemCount = 100_000, direction = direction).copy(
                    navigationIndex = TimelineDayIndex.Builder(REVISION, "UTC").apply {
                        append(older, 50_000)
                        append(newer, 50_000)
                    }.build(),
                ),
                listOf(item(1, 50_000, epochDay = boundaryDay, startsDay = true)),
                callbacks = callbacks(date = selected::set),
                modifier = Modifier.fillMaxWidth().height(heightDp.dp),
                layoutDirection = layoutDirection,
            )
            compose.onNodeWithTag("timeline-day:$boundaryDay").assertExists()
            val handle = compose.onNodeWithTag("timeline-scroll-handle").fetchSemanticsNode().config
            assertEquals("Viewport $heightDp dp", expected, handle[SemanticsProperties.StateDescription])
            val action = handle[SemanticsActions.CustomActions].single { it.label == towardOther }
            compose.runOnIdle { assertTrue("Viewport $heightDp dp", action.action()) }
            assertEquals("Viewport $heightDp dp", TimelineDateTarget(otherDay), selected.get())
        }
    }
}
