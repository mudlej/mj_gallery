package com.mudlej.mjgallery.integration

import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.mudlej.mjgallery.MjGalleryApplication
import com.mudlej.mjgallery.library.LibraryState
import java.time.LocalDate
import java.util.UUID
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineDecodedPhotoInteractionTest {
    @Test
    fun pinnedYearMonthDayGesturesShowDecodedPhotosThenDismissScrollAndSourceReturnStayCorrect() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val prefix = "mj-decoded-${UUID.randomUUID()}-"
        val evidence = DecodedPhotoEvidenceFixture(prefix)
        val corpus = DecodedPhotoCorpusFixture(context, prefix, evidence)
        val interaction = DecodedPhotoInteractionFixture(corpus, evidence)
        var failure: Throwable? = null
        try {
            interaction.preparePreferencesAndPermissions()
            val year = LocalDate.now().year + 10
            val dates = buildList {
                listOf(31, 28, 23, 17, 12, 6, 2).forEach { add(LocalDate.of(year, 12, it)) }
                add(LocalDate.of(year - 1, 12, 30))
                listOf(10, 8).forEach { add(LocalDate.of(year - 1, it, 28)) }
                listOf(28, 25, 21, 16, 11, 7, 2).forEach { add(LocalDate.of(year - 1, 6, it)) }
                listOf(4, 2, 1).forEach { add(LocalDate.of(year - 1, it, 28)) }
                (2..6).forEach { add(LocalDate.of(year - it, 12, 30)) }
            }
            corpus.assertNoForeignDatesInFixtureRange(dates.last())
            corpus.seed(dates)
            corpus.verifyProviderPhotos()
            interaction.launch()
            interaction.await("Production coordinator and persisted Room projection contain every dated JPEG") {
                val state = (context.applicationContext as MjGalleryApplication).libraryCoordinator.state.value
                state is LibraryState.Ready && !state.refreshFailed && corpus.roomPhotosMatch()
            }
            interaction.await("Date handle is available after indexing") {
                interaction.nodes().any { it.description == interaction.handleDescription }
            }
            interaction.setNewest()
            interaction.awaitDecoded(dates.first(), "initial")
            val handle = interaction.node(interaction.handleDescription).bounds
            val handleX = if (interaction.rtl) {
                handle.left + 8 * interaction.density
            } else {
                handle.right - 8 * interaction.density
            }
            val startY = handle.top + 22 * interaction.density
            interaction.establishThumbColor(handle, startY)
            interaction.pointer(MotionEvent.ACTION_DOWN, handleX, startY)
            interaction.await("Handle press shows the day wheel") {
                interaction.nodes().any { it.description == interaction.dayDescription }
            }
            val firstDayWheel = interaction.node(interaction.dayDescription).bounds
            val firstDayX = firstDayWheel.exactCenterX()
            val firstDayY = firstDayWheel.exactCenterY()
            interaction.pointer(MotionEvent.ACTION_MOVE, firstDayX, firstDayY)
            interaction.awaitMode(interaction.dayDescription)
            interaction.await("Pinning hides the Timeline handle") {
                interaction.nodes().none { it.description == interaction.handleDescription }
            }
            val initialRows = interaction.wheelRows(interaction.dayDescription)
            val pinnedWheelBounds = interaction.node(interaction.dayDescription).bounds
            interaction.assertRollOrder(
                initialRows,
                listOf(31, 28, 23).map { interaction.dateLabel(LocalDate.of(year, 12, it), "d") },
            )
            listOf(28, 23, 17, 12).forEachIndexed { index, day ->
                interaction.pointer(
                    MotionEvent.ACTION_MOVE,
                    firstDayX,
                    firstDayY - (index + 1) * 24 * interaction.density,
                )
                val date = LocalDate.of(year, 12, day)
                interaction.awaitDecoded(date, "day-held-$day", held = true)
                assertEquals(
                    "Precision selection must not move the pinned panel",
                    pinnedWheelBounds,
                    interaction.node(interaction.dayDescription).bounds,
                )
                if (index == 0) {
                    val newestLabel = interaction.dateLabel(dates.first(), "d")
                    val selectedLabel = interaction.dateLabel(date, "d")
                    interaction.await("Newest-first upward movement rolls labels UP, without duplicate crossfades") {
                        val rows = interaction.wheelRows(interaction.dayDescription)
                        rows[newestLabel]?.let { it < initialRows.getValue(newestLabel) - interaction.density } == true &&
                            rows[selectedLabel]?.let { it < initialRows.getValue(selectedLabel) - interaction.density } == true
                    }
                    interaction.assertRollOrder(
                        interaction.wheelRows(interaction.dayDescription),
                        listOf(31, 28, 23, 17).map {
                            interaction.dateLabel(LocalDate.of(year, 12, it), "d")
                        },
                    )
                }
            }
            interaction.pointer(MotionEvent.ACTION_MOVE, firstDayX, firstDayY)
            interaction.awaitDecoded(dates.first(), "day-reversed-held", held = true)
            interaction.pointer(MotionEvent.ACTION_UP)

            val yearWheel = interaction.beginWheelGesture(interaction.yearDescription)
            interaction.awaitMode(interaction.yearDescription)
            interaction.moveWheelStops(yearWheel, 1)
            interaction.awaitDecoded(LocalDate.of(year - 1, 12, 30), "year-held", held = true)
            interaction.pointer(MotionEvent.ACTION_UP)

            val monthWheel = interaction.beginWheelGesture(interaction.monthDescription)
            interaction.awaitMode(interaction.monthDescription)
            listOf(10, 8, 6).forEachIndexed { index, month ->
                interaction.moveWheelStops(monthWheel, index + 1)
                interaction.awaitDecoded(LocalDate.of(year - 1, month, 28), "month-held-$month", held = true)
            }
            interaction.pointer(MotionEvent.ACTION_UP)

            val dayWheel = interaction.beginWheelGesture(interaction.dayDescription)
            interaction.awaitMode(interaction.dayDescription)
            listOf(25, 21, 16, 11).forEachIndexed { index, day ->
                interaction.moveWheelStops(dayWheel, index + 1)
                interaction.awaitDecoded(LocalDate.of(year - 1, 6, day), "refined-day-held-$day", held = true)
            }
            val finalDate = LocalDate.of(year - 1, 6, 11)
            val heldTree = interaction.nodes()
            val wheelBounds = heldTree.filter {
                it.description in listOf(
                    interaction.yearDescription,
                    interaction.monthDescription,
                    interaction.dayDescription,
                )
            }.map { it.bounds }
            val heldGrid = interaction.visiblePhotos(heldTree).filter { (_, tile) ->
                abs(tile.bounds.width() - tile.bounds.height()) <= 2 &&
                    wheelBounds.none { Rect.intersects(it, tile.bounds) }
            }.associate { it.first.name to it.second.bounds }
            assertTrue("Release needs at least two unobscured source markers", heldGrid.size >= 2)
            val finalPointer = interaction.pointerPosition()
            interaction.pointer(MotionEvent.ACTION_UP)
            assertEquals("Finger-up must use the final pointer coordinates", finalPointer, interaction.pointerPosition())
            interaction.await("Finger-up keeps all date wheels pinned") {
                interaction.nodes().any { it.description == interaction.dayDescription } &&
                    interaction.nodes().none { it.description == interaction.handleDescription }
            }
            interaction.awaitDecoded(finalDate, "pinned-after-release")
            interaction.dismissWheels()
            assertEquals(
                "Dismiss must restore the handle at the current date without navigation",
                interaction.dateLabel(finalDate, "MMM d yyyy"),
                interaction.node(interaction.handleDescription).state,
            )
            interaction.awaitDecoded(finalDate, "dismissed")
            val dismissedGrid = interaction.visiblePhotos(interaction.nodes()).filter { it.first.name in heldGrid }
                .associate { it.first.name to it.second.bounds }
            assertEquals("Dismiss must retain the selected source identities", heldGrid.keys, dismissedGrid.keys)
            heldGrid.forEach { (name, heldBounds) ->
                val dismissedBounds = requireNotNull(dismissedGrid[name])
                assertEquals("Dismiss must not move $name horizontally", heldBounds.left, dismissedBounds.left)
                assertEquals("Dismiss must not move $name vertically", heldBounds.top, dismissedBounds.top)
            }
            val releasedThumb = interaction.thumbBounds()
            val stableUntil = SystemClock.uptimeMillis() + 750
            do {
                assertEquals(
                    "Dismiss snapped the source grid to an old request",
                    dismissedGrid,
                    interaction.visiblePhotos(interaction.nodes()).filter { it.first.name in heldGrid }
                        .associate { it.first.name to it.second.bounds },
                )
                assertEquals("Released thumb must remain at the placed date", releasedThumb, interaction.thumbBounds())
                SystemClock.sleep(32)
            } while (SystemClock.uptimeMillis() < stableUntil)

            val beforeScroll = interaction.visiblePhotos(interaction.nodes()).mapTo(mutableSetOf()) { it.first.name }
            val grid = interaction.grid(interaction.nodes()).bounds
            val scrollX = grid.left + grid.width() * 0.35f
            val fromY = grid.top + grid.height() * 0.72f
            interaction.pointer(MotionEvent.ACTION_DOWN, scrollX, fromY)
            repeat(18) { step ->
                interaction.pointer(MotionEvent.ACTION_MOVE, scrollX, fromY - (step + 1) * grid.height() * 0.035f)
            }
            interaction.pointer(MotionEvent.ACTION_UP)
            interaction.awaitDecoded(null, "normal-scroll", excludedNames = beforeScroll)
            val source = interaction.visiblePhotos(interaction.nodes()).associate { it.first.name to it.second.bounds }
            assertTrue("A real scroll must reveal new fixture photos", source.keys.any { it !in beforeScroll })
            val settings = interaction.node(interaction.settingsDescription).bounds
            interaction.pointer(MotionEvent.ACTION_DOWN, settings.exactCenterX(), settings.exactCenterY())
            interaction.pointer(MotionEvent.ACTION_UP)
            interaction.await("Settings hides the Timeline source") {
                interaction.nodes().none { it.description == interaction.handleDescription } &&
                    interaction.visiblePhotos(interaction.nodes()).isEmpty()
            }
            UiDevice.getInstance(instrumentation).pressBack()
            interaction.awaitDecoded(null, "source-return")
            assertEquals(
                "Settings return must restore the same decoded source identities and offsets",
                source,
                interaction.visiblePhotos(interaction.nodes()).associate { it.first.name to it.second.bounds },
            )
            interaction.assertActivityAlive()
        } catch (caught: Throwable) {
            failure = caught
            try {
                interaction.captureFailure()
            } catch (captureFailure: Throwable) {
                caught.addSuppressed(captureFailure)
            }
            throw caught
        } finally {
            var cleanupFailure: Throwable? = null
            fun cleanup(action: () -> Unit) {
                try {
                    action()
                } catch (caught: Throwable) {
                    if (cleanupFailure == null) cleanupFailure = caught else cleanupFailure.addSuppressed(caught)
                }
            }
            cleanup(interaction::finishInputAndStopActivity)
            cleanup(corpus::close)
            cleanup(interaction::close)
            cleanup { evidence.writeCleanup(corpus.photos, cleanupFailure) }
            cleanupFailure?.let { if (failure != null) failure.addSuppressed(it) else throw it }
        }
    }
}
