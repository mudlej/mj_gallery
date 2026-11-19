package com.mudlej.mjgallery.feature.browse

import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.time.LocalDate
import java.time.format.DateTimeFormatter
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
    fun newestFirstUpwardOlderDayRollsUpWithNewestLabelAboveOlderLabels() =
        fixture.withTimeline("newest-first-wheel", fixture.DAYS) { library ->
            val pinnedPanel = pinWheels()
            awaitDescription(LABELS, "Day")
            withPlatformAnimations {
            val before = dayRows()
            val day = beginWheelGesture("timeline-day-wheel")
            capture("before")

            moveWheelStops(day, 1)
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
            assertEquals("Wheel selection must not move the pinned panel", pinnedPanel, node(LABELS).bounds)
            assertTrue(
                "NEWEST_FIRST upward 24dp must roll UP, with 31 above 28 above 23. " +
                    "Before=$before; samples=$samples; settled=$settled; selected=$selected",
                selected == "28" && before.keys.toList() == listOf("31", "28", "23") &&
                    samples.any { rows ->
                        val newest = rows["31"]
                        val selectedRow = rows["28"]
                        newest != null && selectedRow != null &&
                            newest < before.getValue("31") &&
                            selectedRow > settled.getValue("28")
                    },
            )
            up()
            library.releasePages()
            library.awaitPlacement()
            awaitLeadingDate("2026-08-28")
        } }

    @Test
    fun rapidFourStopManualDragDoesNotTreatTheDateWindowEdgeAsLibraryEnd() =
        fixture.withTimeline("four-stop-drag", fixture.DAYS) { library ->
            val pinnedPanel = pinWheels()
            awaitDescription(LABELS, "Day")
            val day = beginWheelGesture("timeline-day-wheel")
            repeat(4) { step -> moveWheelStops(day, step + 1) }
            library.awaitDelayedLoad()
            capture("held")
            up()
            assertEquals(pinnedPanel, node(LABELS).bounds)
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
            await("The grid follows the handle to placeholders while the target page is blocked") {
                nodes().let { tree -> tree.any { it.tag == "timeline-grid" } && leadingDate(tree) == null }
            }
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
    fun pinnedPanelAcceptsIndependentYearMonthDayGesturesUntilExplicitDismiss() =
        fixture.withTimeline("full-l-gesture", fixture.L_DATES) { library ->
            val originalThumb = thumbBounds()
            val pinnedPanel = pinWheels("timeline-year-wheel")
            val modes = mutableListOf(node(LABELS).state)
            val dates = mutableListOf<String>()
            dragWheel("timeline-year-wheel", 1)
            library.awaitDelayedLoad()
            awaitFrames()
            dates += node(LABELS).description
            val month = beginWheelGesture("timeline-month-wheel")
            awaitDescription(LABELS, "Month")
            modes += node(LABELS).state
            moveWheelStops(month, 1)
            up()
            awaitFrames()
            dates += node(LABELS).description
            val day = beginWheelGesture("timeline-day-wheel")
            awaitDescription(LABELS, "Day")
            modes += node(LABELS).state
            moveWheelStops(day, 1)
            up()
            awaitFrames()
            dates += node(LABELS).description
            assertEquals("Selections must not move the pinned panel", pinnedPanel, node(LABELS).bounds)
            capture("precision-held")
            library.releasePages()
            library.awaitPlacement()
            val leading = leadingDate(nodes())
            assertEquals("Day", node(LABELS).state)
            assertEquals(pinnedPanel, node(LABELS).bounds)
            capture("returned-to-handle")
            val targetCount = library.dateTargets.size
            dismissWheels()
            awaitDescription(HANDLE, "Feb 27, 2025")
            assertEquals(targetCount, library.dateTargets.size)
            assertTrue("Dismiss must restore the handle at the selected date", thumbBounds().top > originalThumb.top)
            assertEquals(listOf("Year", "Month", "Day"), modes)
            assertEquals(
                "One held pointer must refine the date even while the year page is loading",
                listOf("Dec 30, 2025", "Feb 28, 2025", "Feb 27, 2025"),
                dates,
            )
            assertEquals("2025-02-27", leading)
        }

    @Test
    fun manualGridDragWhilePinnedMovesPanelAndDismissedHandleToTheViewportDate() =
        fixture.withTimeline("pinned-grid-drag", fixture.DAYS, initialWindow = 84) { library ->
            pinWheels()
            dragWheel("timeline-day-wheel", 1)
            awaitLeadingDate("2026-08-28")

            dragGridUp()
            await("Direct grid input moves beyond the selected pinned date") {
                leadingDate(nodes())?.let { it != "2026-08-28" && it != "2026-08-31" } == true
            }
            var settledViewport: List<Pair<String, Rect>>? = null
            var settledSince = 0L
            var expectedLabel = ""
            await("Pinned wheels follow the manually owned viewport date once the grid settles") {
                val tree = nodes()
                val leading = leadingDate(tree)
                val viewport = tree.filter { it.description.contains("parity-") }.map { it.description to it.bounds }
                if (viewport != settledViewport) settledSince = android.os.SystemClock.uptimeMillis()
                settledViewport = viewport
                val settled = leading != null && android.os.SystemClock.uptimeMillis() - settledSince >= 400
                expectedLabel = leading?.let { LocalDate.parse(it).format(DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)) }.orEmpty()
                settled && tree.singleOrNull { it.tag == LABELS }?.description == expectedLabel
            }

            dismissWheels()
            awaitDescription(HANDLE, expectedLabel)
        }

    @Test
    fun failedHandleTargetPinnedBeforeADetentRemainsTheCurrentDismissDate() =
        fixture.withTimeline("pinned-handle-failure", fixture.DAYS, PageFailure.ERROR) { library ->
            val handle = node(HANDLE).bounds
            val thumb = thumbBounds()
            val requestedY = handle.top + (handle.height() - thumb.height()) * 0.75f + thumb.height() / 2f
            down(thumb.exactCenterX(), thumb.exactCenterY())
            move(thumb.exactCenterX(), requestedY)
            library.awaitDelayedLoad()
            val requestedDate = node(LABELS).description
            val day = node("timeline-day-wheel").bounds
            move(day.exactCenterX(), day.exactCenterY())
            await("Handle target pins before a date-wheel detent") { nodes().none { it.tag == HANDLE } }
            up()
            library.releasePages()
            await("The delayed target fails") {
                library.state.value.navigationRequest?.status == TimelineNavigationStatus.FAILED
            }

            assertEquals(requestedDate, node(LABELS).description)
            dismissWheels()
            awaitDescription(HANDLE, requestedDate)
        }

    @Test
    fun yearSelectionUsesAbsoluteNearestDateToTheRetainedMonthAndDay() =
        fixture.withTimeline("year-nearest-date", fixture.PERIODS) { library ->
            pinWheels("timeline-year-wheel")
            awaitDescription(LABELS, "Year")
            dragWheel("timeline-year-wheel", 1)
            library.awaitDelayedLoad()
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
            assertEquals(6, node(HANDLE).actions.size)
            val panel = pinWheels()
            awaitDescription(LABELS, dayName)
            assertEquals(resources.getString(R.string.browse_timeline_scroll_mode_year), node("timeline-year-wheel").description)
            assertEquals(resources.getString(R.string.browse_timeline_scroll_mode_month), node("timeline-month-wheel").description)
            assertEquals(dayName, node("timeline-day-wheel").description)
            assertEquals(2, node("timeline-year-wheel").actions.size)
            assertEquals(2, node("timeline-month-wheel").actions.size)
            assertEquals(2, node("timeline-day-wheel").actions.size)
            val dismissDescription = resources.getString(R.string.browse_timeline_dismiss_date_wheels)
            val dismiss = node("timeline-date-wheel-dismiss")
            assertTrue("The dismiss button carries the Arabic label",
                nodes().any { it.bounds == dismiss.bounds && it.description == dismissDescription })
            assertTrue(dismiss.bounds.width() >= 48 && dismiss.bounds.height() >= 48)
            dragWheel("timeline-day-wheel", 1)
            await("Arabic movement retains newest-first chronology") {
                library.dateTargets.lastOrNull() == LocalDate.parse("2026-08-28")
            }
            assertEquals(panel, node(LABELS).bounds)
            capture("held")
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
            pinWheels()
            awaitDescription(LABELS, "Day")
            val day = beginWheelGesture("timeline-day-wheel")
            instrumentation.runOnMainSync { library.replaceWindow(130) }
            library.awaitDelayedLoad()
            library.releasePages()
            library.awaitPlacement()
            awaitLeadingDate(dates[130 / 12])
            assertEquals("Day", node(LABELS).state)
            assertFalse(nodes().any { it.description.contains("parity-${dates[7]}-") })
            capture("held-replaced")
            moveWheelStops(day, 1)
            await("Same pointer can still move after shrinking replacement") { library.dateTargets.size >= 2 }
            up()
        }
    }

    @Test
    fun emptyErrorAndMissingKeyTargetPagesReleasePendingAndPermitTheNextRequest() {
        for (failure in PageFailure.entries) {
            fixture.withTimeline("page-${failure.name.lowercase()}", fixture.DAYS, failure) { library ->
                fun selectNextDay() {
                    if (nodes().none { it.tag == LABELS }) pinWheels()
                    dragWheel("timeline-day-wheel", 1)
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
            pinWheels("timeline-month-wheel")
            awaitDescription(LABELS, "Month")
            dragWheel("timeline-month-wheel", 1)
            library.awaitDelayedLoad()
            library.releasePages()
            library.awaitPlacement()
            awaitLeadingDate("2026-06-14")
            assertEquals(listOf(LocalDate.parse("2026-06-14")), library.dateTargets.toList())
        }

    private fun withPlatformAnimations(test: () -> Unit) {
        val previous = shell("settings get global animator_duration_scale").trim()
        val scale = Class.forName("androidx.compose.ui.platform.WindowRecomposer_androidKt")
            .getMethod("access\$getAnimationScaleFlowFor", android.content.Context::class.java)
            .invoke(null, fixture.instrumentation.targetContext.applicationContext) as kotlinx.coroutines.flow.StateFlow<*>
        val observer = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Default)
        observer.launch { scale.collect {} }
        try {
            setAnimatorScale(scale, "1")
            test()
        } finally {
            setAnimatorScale(scale, previous.takeUnless { it == "null" || it.isEmpty() } ?: "1")
            observer.cancel()
        }
    }

    private fun setAnimatorScale(scale: kotlinx.coroutines.flow.StateFlow<*>, value: String) {
        SystemClock.sleep(200)
        shell("settings put global animator_duration_scale $value")
        fixture.await("Animator scale $value reaches Compose") { scale.value == value.toFloat() }
        fixture.awaitFrames()
    }

    private fun shell(command: String): String =
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(command)
            .let { descriptor -> android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).bufferedReader().use { it.readText() } }
}
