package com.mudlej.mjgallery.feature.browse

import android.content.res.Configuration
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@OptIn(ExperimentalComposeUiApi::class)
class TimelineProductInteractionTest {
    private val fixture = TimelineProductInteractionFixture()

    @Test
    fun newestFirstDownwardOlderDayRollsUpWithNewestLabelAboveOlderLabels() =
        fixture.withTimeline("newest-first-wheel", fixture.DAYS) { library ->
            val handle = node(HANDLE).bounds
            val thumb = thumbBounds()
            down(thumb.exactCenterX(), thumb.exactCenterY())
            move(handle.left - 194f, thumb.exactCenterY())
            awaitDescription(LABELS, "Day")
            val before = dayRows()
            val frozenThumb = thumbBounds().top
            capture("before")

            move(handle.left - 194f, thumb.exactCenterY() + 24f)
            val samples = mutableListOf<Map<String, Float>>()
            val until = SystemClock.uptimeMillis() + 350
            do {
                samples += dayRows()
                SystemClock.sleep(8)
            } while (SystemClock.uptimeMillis() < until)
            val selected = node("timeline-day-wheel").state
            val settled = dayRows()
            capture("held")

            assertEquals(listOf(LocalDate.parse("2026-08-28")), library.dateTargets.toList())
            assertEquals("Wheel selection must not move the thumb", frozenThumb, thumbBounds().top)
            assertTrue(
                "NEWEST_FIRST downward 24dp must roll UP, with 31 above 28 above 23. " +
                    "Before=$before; samples=$samples; settled=$settled; selected=$selected",
                selected == "28" && before.keys.toList() == listOf("31", "28", "23") &&
                    samples.any { rows ->
                        val newest = rows["31"]
                        val selectedRow = rows["28"]
                        newest != null && selectedRow != null &&
                            newest < before.getValue("31") - 1f &&
                            selectedRow > settled.getValue("28") + 1f
                    },
            )
            up()
            library.releasePages()
            library.awaitPlacement()
            awaitLeadingDate("2026-08-28")
        }

    @Test
    fun rapidFourStopManualDragDoesNotTreatTheDateWindowEdgeAsLibraryEnd() =
        fixture.withTimeline("four-stop-drag", fixture.DAYS) { library ->
            val handle = node(HANDLE).bounds
            val thumb = thumbBounds()
            down(thumb.exactCenterX(), thumb.exactCenterY())
            move(handle.left - 194f, thumb.exactCenterY())
            awaitDescription(LABELS, "Day")
            repeat(4) { step -> move(handle.left - 194f, thumb.exactCenterY() + (step + 1) * 24f) }
            library.awaitDelayedLoad()
            capture("held")
            up()
            library.releasePages()
            library.awaitPlacement()
            awaitLeadingDate("2026-08-12")
            assertEquals(LocalDate.parse("2026-08-12"), library.dateTargets.last())
        }

    @Test
    fun finalReleaseKeepsThumbAtRequestedPositionUntilDelayedTargetIsVisible() =
        fixture.withTimeline("release-snapback", fixture.DAYS) { library ->
            val handle = node(HANDLE).bounds
            val thumb = thumbBounds()
            val requestedTop = handle.top + (handle.height() - thumb.height()) * 0.75f
            down(thumb.exactCenterX(), thumb.exactCenterY())
            move(thumb.exactCenterX(), requestedTop + thumb.height() / 2f, intervalMillis = 32)
            library.awaitDelayedLoad()
            await("Held thumb reaches the requested 75% position") {
                kotlin.math.abs(thumbBounds().top - requestedTop) <= 1f
            }
            up()
            await("Release hides date wheels") { nodes().none { it.tag == LABELS } }
            val pendingThumb = thumbBounds().top
            awaitLeadingDate("2026-08-31")
            assertFalse(
                "The delayed target must not already be visible",
                nodes().any { it.description.contains("parity-2026-08-12-06") },
            )
            val pendingTops = mutableListOf(pendingThumb)
            val until = SystemClock.uptimeMillis() + 500
            do {
                pendingTops += thumbBounds().top
                SystemClock.sleep(16)
            } while (SystemClock.uptimeMillis() < until)
            capture("pending")
            library.releasePages()
            library.awaitPlacement()
            awaitLeadingDate("2026-08-12")
            val placedTop = thumbBounds().top
            capture("placed")
            assertTrue(
                "Release snapped the thumb back while the target page was blocked. " +
                    "RequestedTop=$requestedTop; pendingTops=$pendingTops; placedTop=$placedTop",
                pendingTops.all { kotlin.math.abs(it - requestedTop) <= 1f },
            )
            assertEquals("Target placement must not return to the old thumb position", requestedTop, placedTop.toFloat(), 6f)
        }

    @Test
    fun heldFullLGestureKeepsOnePointerThroughYearMonthDayAndBackToHandle() =
        fixture.withTimeline("full-l-gesture", fixture.L_DATES) { library ->
            val handle = node(HANDLE).bounds
            val thumb = thumbBounds()
            val y = thumb.exactCenterY()
            down(thumb.exactCenterX(), y)
            awaitDescription(LABELS, "Handle")
            val modes = mutableListOf(node(LABELS).state)
            val dates = mutableListOf<String>()
            val frozenThumb = thumbBounds().top
            move(handle.left - 50f, y)
            awaitDescription(LABELS, "Year")
            modes += node(LABELS).state
            move(handle.left - 50f, y + 24f)
            library.awaitDelayedLoad()
            awaitFrames()
            dates += node(HANDLE).state
            move(handle.left - 126f, y + 24f)
            awaitDescription(LABELS, "Month")
            modes += node(LABELS).state
            move(handle.left - 126f, y + 48f)
            awaitFrames()
            dates += node(HANDLE).state
            move(handle.left - 194f, y + 48f)
            awaitDescription(LABELS, "Day")
            modes += node(LABELS).state
            move(handle.left - 194f, y + 72f)
            awaitFrames()
            dates += node(HANDLE).state
            assertEquals("Precision lanes must freeze thumb position", frozenThumb, thumbBounds().top)
            capture("precision-held")
            library.releasePages()
            library.awaitPlacement()
            val leading = leadingDate(nodes())
            assertEquals("Day", node(LABELS).state)
            move(thumb.exactCenterX(), y)
            awaitDescription(LABELS, "Handle")
            awaitDescription(HANDLE, "Dec 31, 2026")
            assertEquals(
                "Returning at the frozen thumb Y must reselect that position",
                LocalDate.parse("2026-12-31"),
                library.dateTargets.last(),
            )
            move(thumb.exactCenterX(), y + 120f)
            awaitDescription(LABELS, "Handle")
            modes += node(LABELS).state
            assertTrue("Returning to Handle must resume this pointer's thumb", thumbBounds().top > frozenThumb)
            capture("returned-to-handle")
            up()
            await("Release hides date wheels") { nodes().none { it.tag == LABELS } }
            assertEquals(listOf("Handle", "Year", "Month", "Day", "Handle"), modes)
            assertEquals(
                "One held pointer must refine the date even while the year page is loading",
                listOf("Dec 30, 2025", "Feb 28, 2025", "Feb 27, 2025"),
                dates,
            )
            assertEquals("2025-02-27", leading)
        }

    @Test
    fun yearSelectionUsesAbsoluteNearestDateToTheRetainedMonthAndDay() =
        fixture.withTimeline("year-nearest-date", fixture.PERIODS) { library ->
            val handle = node(HANDLE).bounds
            val thumb = thumbBounds()
            down(thumb.exactCenterX(), thumb.exactCenterY())
            move(handle.left - 50f, thumb.exactCenterY())
            awaitDescription(LABELS, "Year")
            move(handle.left - 50f, thumb.exactCenterY() + 24f)
            library.awaitDelayedLoad()
            up()
            library.releasePages()
            library.awaitPlacement()
            awaitLeadingDate("2025-07-31")
            assertEquals(listOf(LocalDate.parse("2025-07-31")), library.dateTargets.toList())
        }

    @Test
    fun arabicRtlLargeTextKeepsSixActionsAndMirrorsOnlyThePrecisionLanes() =
        fixture.withTimeline(
            "arabic-rtl-large",
            fixture.DAYS,
            locale = Locale.forLanguageTag("ar"),
            layoutDirection = LayoutDirection.Rtl,
            fontScale = 2f,
        ) { library ->
            val resources = instrumentation.targetContext.createConfigurationContext(Configuration().apply {
                setLocale(Locale.forLanguageTag("ar"))
            }).resources
            val dayName = resources.getString(R.string.browse_timeline_scroll_mode_day)
            val handle = node(HANDLE).bounds
            assertEquals(6, node(HANDLE).actions.size)
            val thumb = thumbBounds()
            down(thumb.exactCenterX(), thumb.exactCenterY())
            move(handle.right + 194f, thumb.exactCenterY())
            awaitDescription(LABELS, dayName)
            assertEquals(resources.getString(R.string.browse_timeline_scroll_mode_year), node("timeline-year-wheel").description)
            assertEquals(resources.getString(R.string.browse_timeline_scroll_mode_month), node("timeline-month-wheel").description)
            assertEquals(dayName, node("timeline-day-wheel").description)
            move(handle.right + 194f, thumb.exactCenterY() + 24f)
            await("Arabic movement retains newest-first chronology") {
                library.dateTargets.lastOrNull() == LocalDate.parse("2026-08-28")
            }
            capture("held")
            up()
            library.releasePages()
            library.awaitPlacement()
            awaitLeadingDate("2026-08-28")
        }

    @Test
    fun shrinkingGenerationAfterLocalIndex85NeverReadsOrDisplaysTheOldIndexAsTheNewKey() {
        val dates = List(20) { LocalDate.of(2026, 8, 31).minusDays(it.toLong()).toString() }
        fixture.withTimeline("index-85-swap", dates, initialWindow = 120) { library ->
            val progress = Bundle().apply {
                putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, 0.4f)
            }
            fun info(tag: String): AccessibilityNodeInfo? {
                fun visit(node: AccessibilityNodeInfo): AccessibilityNodeInfo? {
                    if (node.viewIdResourceName == tag) return node
                    repeat(node.childCount) { index -> node.getChild(index)?.let(::visit)?.let { return it } }
                    return null
                }
                automation.clearCache()
                return automation.rootInActiveWindow?.let(::visit)
            }
            assertTrue(
                requireNotNull(info(HANDLE)).performAction(
                    AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS.id,
                    progress,
                ),
            )
            await("Old window is positioned beyond local index 85") {
                nodes().filter { it.description.startsWith("parity-") }.minByOrNull { it.bounds.top }
                    ?.description?.substringAfter("item ")?.substringBefore(" of")?.toIntOrNull()
                    ?.let { it > 85 } == true
            }
            val thumb = thumbBounds()
            val handle = node(HANDLE).bounds
            down(thumb.exactCenterX(), thumb.exactCenterY())
            move(handle.left - 194f, thumb.exactCenterY())
            awaitDescription(LABELS, "Day")
            instrumentation.runOnMainSync { library.replaceWindow(130) }
            library.awaitDelayedLoad()
            library.releasePages()
            library.awaitPlacement()
            awaitLeadingDate(dates[130 / 12])
            assertEquals("Day", node(LABELS).state)
            assertFalse(nodes().any { it.description.contains("parity-${dates[7]}-") })
            capture("held-replaced")
            move(handle.left - 194f, thumb.exactCenterY() + 24f)
            await("Same pointer can still move after shrinking replacement") { library.dateTargets.size >= 2 }
            up()
        }
    }

    @Test
    fun emptyErrorAndMissingKeyTargetPagesReleasePendingAndPermitTheNextRequest() {
        for (failure in PageFailure.entries) {
            fixture.withTimeline("page-${failure.name.lowercase()}", fixture.DAYS, failure) { library ->
                fun selectNextDay() {
                    val handle = node(HANDLE).bounds
                    val thumb = thumbBounds()
                    down(thumb.exactCenterX(), thumb.exactCenterY())
                    move(handle.left - 194f, thumb.exactCenterY())
                    awaitDescription(LABELS, "Day")
                    move(handle.left - 194f, thumb.exactCenterY() + 24f)
                    up()
                }
                selectNextDay()
                library.awaitDelayedLoad()
                library.releasePages()
                await("Failed page clears pending placement and exposes failure") {
                    var released = false
                    instrumentation.runOnMainSync {
                        released = library.state.value.settledPlacement == null &&
                            library.state.value.navigationRequest?.status == TimelineNavigationStatus.FAILED &&
                            library.state.value.navigationFailed
                    }
                    released
                }
                capture("rejected")
                selectNextDay()
                library.awaitPlacement()
                awaitLeadingDate(library.dateTargets.last().toString())
            }
        }
    }

    @Test
    fun monthSelectionUsesAbsoluteNearestDayToTheRetainedDayOfMonth() =
        fixture.withTimeline("month-nearest-date", fixture.PERIODS) { library ->
            val handle = node(HANDLE).bounds
            val thumb = thumbBounds()
            down(thumb.exactCenterX(), thumb.exactCenterY())
            move(handle.left - 126f, thumb.exactCenterY())
            awaitDescription(LABELS, "Month")
            move(handle.left - 126f, thumb.exactCenterY() + 24f)
            library.awaitDelayedLoad()
            up()
            library.releasePages()
            library.awaitPlacement()
            awaitLeadingDate("2026-06-14")
            assertEquals(listOf(LocalDate.parse("2026-06-14")), library.dateTargets.toList())
        }
}
