package com.mudlej.mjgallery.feature.browse

import androidx.paging.ItemSnapshotList
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDay
import com.mudlej.mjgallery.domain.media.TimelineIndex
import com.mudlej.mjgallery.domain.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.domain.preferences.TimelineGridProfile
import java.time.LocalDate
import java.time.ZoneId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TimelineGridResolverTest {
    @Test
    fun `safe edge equation admits exactly each fixed choice`() {
        (2..TimelineGridProfile.EXPANDED.maximumColumns).forEach { columns ->
            val profile = if (columns <= TimelineGridProfile.COMPACT.maximumColumns) {
                TimelineGridProfile.COMPACT
            } else {
                TimelineGridProfile.EXPANDED
            }
            val exactWidth =
                2f * TIMELINE_GRID_HORIZONTAL_PADDING_DP +
                    columns * TIMELINE_GRID_SAFE_EDGE_DP +
                    (columns - 1) * TIMELINE_GRID_ITEM_GAP_DP
            val choice = requireNotNull(TimelineGridColumnChoice.fixed(columns))

            assertEquals(columns, columns(exactWidth, profile, choice))
            assertEquals(columns - 1, columns(exactWidth - 0.01f, profile, choice))
        }
    }

    @Test
    fun `automatic columns preserve accepted compact and expanded results`() {
        assertEquals(3, columns(320f, TimelineGridProfile.COMPACT))
        assertEquals(3, columns(360f, TimelineGridProfile.COMPACT))
        assertEquals(5, columns(600f, TimelineGridProfile.COMPACT))
        assertEquals(8, columns(1000f, TimelineGridProfile.EXPANDED))
        assertEquals(10, columns(1600f, TimelineGridProfile.EXPANDED))
        assertEquals(2, columns(120f, TimelineGridProfile.EXPANDED))
        assertEquals(1, columns(60f, TimelineGridProfile.EXPANDED))
    }

    @Test
    fun `profile caps and pathological widths remain safe`() {
        assertEquals(5, columns(4000f, TimelineGridProfile.COMPACT))
        assertEquals(10, columns(4000f, TimelineGridProfile.EXPANDED))
        assertEquals(1, columns(0f, TimelineGridProfile.COMPACT))
        assertEquals(1, columns(1f, TimelineGridProfile.EXPANDED))
    }

    @Test
    fun `fixed choices remain exact when safe and reject the wrong profile`() {
        TimelineGridColumnChoice.entries
            .filter { it.columns != null && it.isValidFor(TimelineGridProfile.COMPACT) }
            .forEach { choice ->
                assertEquals(choice.columns, columns(1000f, TimelineGridProfile.COMPACT, choice))
            }
        TimelineGridColumnChoice.entries
            .filter { it.columns != null && it.isValidFor(TimelineGridProfile.EXPANDED) }
            .forEach { choice ->
                assertEquals(choice.columns, columns(2000f, TimelineGridProfile.EXPANDED, choice))
            }
        assertThrows(IllegalArgumentException::class.java) {
            TimelineGridConfiguration(
                TimelineGridProfile.COMPACT,
                TimelineGridColumnChoice.SIX,
            )
        }
    }
    @Test
    fun `replacement snapshot resolver counts full index day headers and stable keys`() {
        val firstDay = 1_700_006_400_000L
        val secondDay = firstDay - 86_400_000L
        val first = tile(1, firstDay)
        val inserted = tile(9, firstDay)
        val focal = tile(2, firstDay)
        val nextDay = tile(3, secondDay)
        val snapshot = ItemSnapshotList(
            placeholdersBefore = 0,
            placeholdersAfter = 0,
            items = listOf(first, inserted, focal, nextDay),
        )
        val timelineIndex = TimelineIndex(
            itemCount = 4,
            days = listOf(
                TimelineDay(startIndex = 0, itemCount = 3, timelineInstant = firstDay),
                TimelineDay(startIndex = 3, itemCount = 1, timelineInstant = secondDay),
            ),
        )

        assertEquals(
            3,
            resolveTimelineReplacementLazyIndex(
                snapshot = snapshot,
                timelineIndex = timelineIndex,
                start = 0,
                end = snapshot.size,
                key = timelineTileSaveableKey(focal),
            ),
        )
        assertEquals(
            1,
            resolveTimelineReplacementLazyIndex(
                snapshot = snapshot,
                timelineIndex = timelineIndex,
                start = 3,
                end = snapshot.size,
                key = timelineTileSaveableKey(nextDay),
            ),
        )
        assertEquals(
            null,
            resolveTimelineReplacementLazyIndex(
                snapshot = snapshot,
                timelineIndex = timelineIndex,
                start = 0,
                end = snapshot.size,
                key = timelineTileSaveableKey(tile(99, firstDay)),
            ),
        )
    }

    @Test
    fun `scroll steps preserve full index day boundaries and exact lazy indices`() {
        val firstDay = 1_700_006_400_000L
        val secondDay = firstDay - 86_400_000L
        val thirdDay = secondDay - 86_400_000L
        val timelineIndex = TimelineIndex(
            itemCount = 5,
            days = listOf(
                TimelineDay(startIndex = 0, itemCount = 2, timelineInstant = firstDay),
                TimelineDay(startIndex = 2, itemCount = 1, timelineInstant = secondDay),
                TimelineDay(startIndex = 3, itemCount = 2, timelineInstant = thirdDay),
            ),
        )

        assertEquals(
            listOf(
                TimelineScrollStep(itemIndex = 0, lazyIndex = 0, timestamp = firstDay),
                TimelineScrollStep(itemIndex = 2, lazyIndex = 3, timestamp = secondDay),
                TimelineScrollStep(itemIndex = 3, lazyIndex = 5, timestamp = thirdDay),
            ),
            resolveTimelineScrollSteps(timelineIndex, start = 0, end = 5),
        )
        assertEquals(
            listOf(
                TimelineScrollStep(itemIndex = 1, lazyIndex = 0, timestamp = firstDay),
                TimelineScrollStep(itemIndex = 2, lazyIndex = 1, timestamp = secondDay),
                TimelineScrollStep(itemIndex = 3, lazyIndex = 3, timestamp = thirdDay),
            ),
            resolveTimelineScrollSteps(timelineIndex, start = 1, end = 5),
        )
    }

    @Test
    fun `full index scroll model maps nearby fractions to nearby content offsets`() {
        val firstDay = 1_700_006_400_000L
        val secondDay = firstDay - 86_400_000L
        val timelineIndex = TimelineIndex(
            itemCount = 8,
            days = listOf(
                TimelineDay(startIndex = 0, itemCount = 4, timelineInstant = firstDay),
                TimelineDay(startIndex = 4, itemCount = 4, timelineInstant = secondDay),
            ),
        )
        val model = resolveTimelineScrollModel(
            timelineIndex = timelineIndex,
            start = 0,
            end = timelineIndex.itemCount,
            columns = 2,
            tileEdgePx = 100f,
            viewportHeightPx = 200f,
            topPaddingPx = 4f,
            bottomPaddingPx = 4f,
            headerHeightPx = 40f,
            gapPx = 4f,
        )

        val first = resolveTimelineScrollTarget(model, fraction = 0.35f)
        val second = resolveTimelineScrollTarget(model, fraction = 0.36f)
        assertTrue(first != second)
        assertEquals(
            0.36f,
            resolveTimelineScrollFraction(
                model = model,
                firstVisibleLazyIndex = second.lazyIndex,
                firstVisibleScrollOffset = second.scrollOffset,
            ),
            0.01f,
        )
    }

    @Test
    fun `day detent adds a short plateau without removing continuous travel`() {
        val stepFractions = listOf(0f, 0.5f, 1f)

        val before = resolveTimelineDetentedContentFraction(
            handleFraction = 0.40f,
            stepFractions = stepFractions,
            trackLengthPx = 100f,
            requestedDetentPx = 12f,
        )
        val plateauStart = resolveTimelineDetentedContentFraction(
            handleFraction = 0.45f,
            stepFractions = stepFractions,
            trackLengthPx = 100f,
            requestedDetentPx = 12f,
        )
        val plateauEnd = resolveTimelineDetentedContentFraction(
            handleFraction = 0.55f,
            stepFractions = stepFractions,
            trackLengthPx = 100f,
            requestedDetentPx = 12f,
        )
        val after = resolveTimelineDetentedContentFraction(
            handleFraction = 0.60f,
            stepFractions = stepFractions,
            trackLengthPx = 100f,
            requestedDetentPx = 12f,
        )

        assertTrue(before.contentFraction < 0.5f)
        assertEquals(0.5f, plateauStart.contentFraction, 0.0001f)
        assertEquals(0.5f, plateauEnd.contentFraction, 0.0001f)
        assertEquals(1, plateauStart.stepIndex)
        assertEquals(1, plateauEnd.stepIndex)
        assertTrue(after.contentFraction > 0.5f)
        assertEquals(
            0.5f,
            resolveTimelineHandleFractionForContent(
                contentFraction = 0.5f,
                stepFractions = stepFractions,
                trackLengthPx = 100f,
                requestedDetentPx = 12f,
            ),
            0.0001f,
        )
    }

    @Test
    fun `date hierarchy moves only the selected precision level`() {
        val zoneId = ZoneId.of("UTC")
        val dates = listOf(
            LocalDate.of(2026, 12, 31),
            LocalDate.of(2026, 11, 30),
            LocalDate.of(2026, 11, 29),
            LocalDate.of(2025, 12, 30),
            LocalDate.of(2025, 2, 28),
        )
        val hierarchy = TimelineDateWheelHierarchy.create(
            steps = dates.mapIndexed { index, date ->
                TimelineScrollStep(
                    itemIndex = index,
                    lazyIndex = index,
                    timestamp = date.atStartOfDay(zoneId).toInstant().toEpochMilli(),
                )
            },
            zoneId = zoneId,
        )

        assertEquals(
            TimelineDateWheelSelection(listOf(2026, 2025), selectedIndex = 0),
            hierarchy.selection(TimelineScrollInteractionMode.YEAR, selectedStepIndex = 0),
        )
        assertEquals(
            TimelineDateWheelMove(stepIndex = 3, appliedStopDelta = 1),
            hierarchy.move(TimelineScrollInteractionMode.YEAR, 0, 1),
        )
        assertEquals(
            TimelineDateWheelMove(stepIndex = 1, appliedStopDelta = 1),
            hierarchy.move(TimelineScrollInteractionMode.MONTH, 0, 1),
        )
        assertEquals(
            TimelineDateWheelMove(stepIndex = 2, appliedStopDelta = 1),
            hierarchy.move(TimelineScrollInteractionMode.DAY, 1, 1),
        )
        assertEquals(
            TimelineDateWheelMove(stepIndex = 4, appliedStopDelta = 1),
            hierarchy.move(TimelineScrollInteractionMode.MONTH, 3, 1),
        )
        assertEquals(
            TimelineDateWheelMove(stepIndex = 2, appliedStopDelta = 0),
            hierarchy.move(TimelineScrollInteractionMode.DAY, 2, 1),
        )
        assertEquals(
            TimelineDateWheelMove(stepIndex = 3, appliedStopDelta = 1),
            hierarchy.moveChronologically(
                TimelineScrollInteractionMode.YEAR,
                selectedStepIndex = 0,
                direction = TimelineDateDirection.EARLIER,
            ),
        )
        assertEquals(
            TimelineDateWheelMove(stepIndex = 0, appliedStopDelta = -1),
            hierarchy.moveChronologically(
                TimelineScrollInteractionMode.YEAR,
                selectedStepIndex = 3,
                direction = TimelineDateDirection.LATER,
            ),
        )
    }

    @Test
    fun `date precision lanes require hysteresis but allow direct selection`() {
        val yearStart = 16f
        val monthStart = 84f
        val dayStart = 168f
        val hysteresis = 6f

        assertEquals(
            TimelineScrollInteractionMode.HANDLE,
            resolveTimelineScrollInteractionMode(
                TimelineScrollInteractionMode.HANDLE,
                21f,
                yearStart,
                monthStart,
                dayStart,
                hysteresis,
            ),
        )
        assertEquals(
            TimelineScrollInteractionMode.YEAR,
            resolveTimelineScrollInteractionMode(
                TimelineScrollInteractionMode.HANDLE,
                22f,
                yearStart,
                monthStart,
                dayStart,
                hysteresis,
            ),
        )
        assertEquals(
            TimelineScrollInteractionMode.YEAR,
            resolveTimelineScrollInteractionMode(
                TimelineScrollInteractionMode.YEAR,
                89f,
                yearStart,
                monthStart,
                dayStart,
                hysteresis,
            ),
        )
        assertEquals(
            TimelineScrollInteractionMode.MONTH,
            resolveTimelineScrollInteractionMode(
                TimelineScrollInteractionMode.YEAR,
                90f,
                yearStart,
                monthStart,
                dayStart,
                hysteresis,
            ),
        )
        assertEquals(
            TimelineScrollInteractionMode.DAY,
            resolveTimelineScrollInteractionMode(
                TimelineScrollInteractionMode.HANDLE,
                174f,
                yearStart,
                monthStart,
                dayStart,
                hysteresis,
            ),
        )
        assertEquals(
            TimelineScrollInteractionMode.HANDLE,
            resolveTimelineScrollInteractionMode(
                TimelineScrollInteractionMode.DAY,
                10f,
                yearStart,
                monthStart,
                dayStart,
                hysteresis,
            ),
        )
    }

    private fun tile(id: Long, timelineInstant: Long): MediaTile {
        val key = requireNotNull(
            MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull(),
        )
        return MediaTile(
            key,
            id.toString(),
            "image/jpeg",
            10,
            10,
            0,
            timelineInstant,
            1,
            1,
            1,
        )
    }


    private fun columns(
        widthDp: Float,
        profile: TimelineGridProfile,
        choice: TimelineGridColumnChoice = TimelineGridColumnChoice.AUTOMATIC,
    ): Int = resolveTimelineColumnCount(
        availableWidthDp = widthDp,
        configuration = TimelineGridConfiguration(profile, choice),
    )
}
