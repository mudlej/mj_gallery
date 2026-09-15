package com.mudlej.mjgallery.integration

import android.view.MotionEvent
import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.View
import android.view.ViewGroup
import android.graphics.Canvas
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.MjGalleryApplication
import com.mudlej.mjgallery.library.LibraryState
import java.time.LocalDate
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineProportionalScrollInstalledTest {
    @Test fun heldHandleTracksPagedPhotosFromTopToBottomAndBack() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefix = "mj-proportional-${UUID.randomUUID()}-"
        val evidence = DecodedPhotoEvidenceFixture(prefix)
        DecodedPhotoCorpusFixture(context, prefix, evidence).use { corpus ->
            DecodedPhotoInteractionFixture(corpus, evidence).use { interaction ->
                try {
                    interaction.preparePreferencesAndPermissions()
                    val dates = (0 until 48).map { LocalDate.now().plusYears(10).minusDays(it.toLong() * 11) }
                    corpus.assertNoForeignDatesInFixtureRange(dates.last())
                    corpus.seed(dates)
                    interaction.launch()
                    interaction.await("The installed library contains the complete scroll fixture") {
                        val state = (context.applicationContext as MjGalleryApplication).libraryCoordinator.state.value
                        state is LibraryState.Ready && !state.refreshing && corpus.roomPhotosMatch()
                    }
                    val ready = (context.applicationContext as MjGalleryApplication).libraryCoordinator.state.value as LibraryState.Ready
                    assertEquals("This full-range control needs an otherwise empty disposable media library", corpus.photos.size, ready.itemCount)
                    interaction.await("The real scroll handle is ready") {
                        interaction.nodes().any { it.description == interaction.handleDescription }
                    }
                    interaction.setNewest()
                    interaction.awaitDecoded(dates.first(), "proportional-start")
                    val grid = interaction.grid(interaction.nodes()).bounds
                    val handle = interaction.node(interaction.handleDescription).bounds
                    interaction.establishThumbColor(handle, handle.top + 22 * interaction.density)
                    val thumb = interaction.thumbBounds()
                    fun photoBounds(name: String) = interaction.visiblePhotos(interaction.nodes())
                        .firstOrNull { it.first.name == name }?.second?.bounds
                    val first = requireNotNull(photoBounds(corpus.photos.first().name))
                    val secondRow = requireNotNull(photoBounds(corpus.photos[3].name))
                    val gap = (4 * interaction.density).roundToInt().toFloat()
                    val rowPitch = (secondRow.top - first.top).toFloat()
                    val headerPitch = first.top - grid.top - gap
                    val dayHeight = headerPitch + 4 * rowPitch
                    val clearance = grid.bottom - handle.bottom - (8 * interaction.density).roundToInt()
                    val maximum = gap + dates.size * dayHeight - gap + clearance - grid.height()
                    val x = if (interaction.rtl) handle.left + 8 * interaction.density else handle.right - 8 * interaction.density
                    val thumbHeight = (44 * interaction.density).roundToInt()
                    val travel = (handle.height() - thumbHeight).toFloat()
                    assertContinuousFrames(maximum, dayHeight, headerPitch, rowPitch, gap, interaction.rtl, interaction.density)
                    interaction.awaitDecoded(dates.first(), "continuous-return-to-start")
                    interaction.pointer(MotionEvent.ACTION_DOWN, x, handle.top + thumbHeight / 2f)
                    for (fraction in listOf(0.05f, 0.25f, 0.5f, 0.75f, 1f, 0.8f, 0.4f, 0.1f, 0f)) {
                        interaction.pointer(MotionEvent.ACTION_MOVE, x, handle.top + thumbHeight / 2f + travel * fraction)
                        var observed = emptyList<Float>()
                        interaction.await("The paged grid must reach $fraction before release", {
                            "expected=${maximum * fraction}; actual=$observed; grid=$grid; handle=$handle; thumb=$thumb; " +
                                "gap=$gap; rowPitch=$rowPitch; headerPitch=$headerPitch; clearance=$clearance"
                        }) {
                            observed = interaction.visiblePhotos(interaction.nodes()).mapNotNull { (photo, node) ->
                                val ordinal = corpus.photos.indexOf(photo)
                                val bounds = node.bounds
                                if (ordinal < 0 || abs(bounds.height() - bounds.width()) > 2 ||
                                    bounds.top < grid.top || bounds.bottom > grid.bottom) return@mapNotNull null
                                val expectedTop = (ordinal / 12) * dayHeight + headerPitch + ((ordinal % 12) / 3) * rowPitch
                                grid.top + gap + expectedTop - bounds.top
                            }
                            observed.any { abs(it - maximum * fraction) <= 2f }
                        }
                        interaction.awaitDecoded(null, "proportional-held-$fraction", held = true)
                        val actualThumb = interaction.thumbBounds()
                        assertEquals(fraction * travel, actualThumb.exactCenterY() - handle.top - thumbHeight / 2f, 1f)
                    }
                    interaction.pointer(MotionEvent.ACTION_UP)
                    interaction.assertActivityAlive()
                } finally { interaction.finishInputAndStopActivity() }
            }
        }
    }

    private fun assertContinuousFrames(maximum: Float, dayHeight: Float, headerPitch: Float,
        rowPitch: Float, gap: Float, rtl: Boolean, density: Float) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val complete = CountDownLatch(1)
        val frames = mutableListOf<Triple<Float, Float, Float>>()
        val failures = mutableListOf<String>()
        var cleanup: (() -> Unit)? = null
        instrumentation.runOnMainSync {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single()
            fun root(view: View): ViewRootForTest? = (view as? ViewRootForTest) ?: (view as? ViewGroup)?.let { group ->
                (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) }
            }
            val owner = requireNotNull(root(activity.window.decorView))
            fun nodes() = owner.semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            fun tag(node: androidx.compose.ui.semantics.SemanticsNode) =
                node.config.getOrElse(SemanticsProperties.TestTag) { "" }
            val track = nodes().single { tag(it) == "timeline-scroll-handle" }.boundsInRoot
            val thumb = nodes().single { tag(it) == "timeline-scroll-thumb" }.boundsInRoot
            val travel = track.height - thumb.height
            val x = if (rtl) track.left + 8 * density else track.right - 8 * density
            val downTime = SystemClock.uptimeMillis()
            var expected = 0f
            var probe: View? = null
            fun input(action: Int, fraction: Float) {
                if (action == MotionEvent.ACTION_MOVE && fraction == expected) {
                    probe?.invalidate()
                    return
                }
                expected = fraction
                val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action,
                    x, track.top + thumb.height / 2 + travel * fraction, 0)
                event.source = InputDevice.SOURCE_TOUCHSCREEN
                try {
                    if (!owner.view.dispatchTouchEvent(event)) failures += "Input was rejected: $action/$fraction"
                } finally { event.recycle() }
                probe?.invalidate()
            }
            fun recordDraw() {
                val requested = expected
                val tree = nodes()
                val grid = tree.singleOrNull { tag(it) == "timeline-grid" }?.boundsInRoot
                val actualThumb = tree.singleOrNull { tag(it) == "timeline-scroll-thumb" }?.boundsInRoot
                val row = tree.firstOrNull {
                    tag(it).startsWith("timeline-row:") && grid != null &&
                        it.boundsInRoot.height >= rowPitch - gap - 1 &&
                        it.boundsInRoot.top >= grid.top && it.boundsInRoot.bottom <= grid.bottom
                }
                if (grid == null || actualThumb == null || row == null) {
                    failures += "Draw at $requested lacked a placed grid row or thumb"
                } else {
                    val ordinal = tag(row).substringAfter(':').toInt()
                    val offset = grid.top + gap + (ordinal / 12) * dayHeight + headerPitch +
                        ((ordinal % 12) / 3) * rowPitch - row.boundsInRoot.top
                    frames += Triple(requested, offset, actualThumb.top - track.top)
                    if (abs(offset - maximum * requested) > 2f || abs(actualThumb.top - track.top - travel * requested) > 1f) {
                        failures += "Draw $requested: grid=$offset expected=${maximum * requested}; thumb=${actualThumb.top - track.top} expected=${travel * requested}"
                    }
                    if (tree.any { tag(it) == "timeline-target-loading" }) failures += "Loading banner covered the grid"
                }
            }
            val parent = activity.findViewById<ViewGroup>(android.R.id.content)
            probe = object : View(activity) {
                override fun onDraw(canvas: Canvas) { recordDraw() }
            }.apply { importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
            parent.addView(probe, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            val choreographer = Choreographer.getInstance()
            val positions = ((1..60) + listOf(60, 60) + (59 downTo 0) + listOf(0, 0)).map { it / 60f }
            var next = 0
            var stopped = false
            lateinit var callback: Choreographer.FrameCallback
            cleanup = {
                if (!stopped) {
                    stopped = true
                    choreographer.removeFrameCallback(callback)
                    parent.removeView(probe)
                    input(MotionEvent.ACTION_UP, expected)
                }
            }
            callback = Choreographer.FrameCallback {
                if (!stopped) {
                    if (next < positions.size) {
                        input(MotionEvent.ACTION_MOVE, positions[next++])
                        choreographer.postFrameCallback(callback)
                    } else {
                        cleanup?.invoke()
                        complete.countDown()
                    }
                }
            }
            input(MotionEvent.ACTION_DOWN, 0f)
            choreographer.postFrameCallback(callback)
        }
        try {
            assertTrue("Continuous input did not finish", complete.await(15, TimeUnit.SECONDS))
            assertTrue("Insufficient rendered motion: ${frames.size} frames", frames.size >= 60)
            assertTrue("Handle/grid input-frame divergence: ${failures.take(10)}", failures.isEmpty())
            assertTrue("No complete forward/reverse movement was observed: ${frames.map { it.first }}",
                frames.any { it.first == 1f } && frames.any { it.first == 0f })
        } finally { instrumentation.runOnMainSync { cleanup?.invoke() } }
    }
}
