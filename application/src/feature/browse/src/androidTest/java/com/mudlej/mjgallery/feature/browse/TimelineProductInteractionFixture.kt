package com.mudlej.mjgallery.feature.browse

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.Choreographer
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.motionEventSpy
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.media.PreviewPrefetchLifecycle
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import java.io.File
import java.time.LocalDate
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue

@OptIn(ExperimentalComposeUiApi::class)
internal class TimelineProductInteractionFixture {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val automation = instrumentation.uiAutomation
    private var downTime: Long? = null
    private var pointerX = 0f
    private var pointerY = 0f
    private var artifactName = "timeline"
    private var thumbColor = 0
    private var rtl = false
    private val deliveredMotion = CopyOnWriteArrayList<String>()

    fun withTimeline(name: String, dates: List<String>, failure: PageFailure? = null, initialWindow: Int = 12,
        locale: Locale = Locale.US, layoutDirection: LayoutDirection = LayoutDirection.Ltr, fontScale: Float = 1f,
        test: TimelineProductInteractionFixture.(TimelineProductPagingFixture) -> Unit) {
        artifactName = name
        deliveredMotion.clear()
        rtl = layoutDirection == LayoutDirection.Rtl
        val previousServiceInfo = automation.serviceInfo
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or
                AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        }
        val library = TimelineProductPagingFixture(
            dates,
            failure,
            initialWindow,
            instrumentation,
            ::await,
        )
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                try {
                    scenario.onActivity { activity ->
                        val configuration = Configuration(activity.resources.configuration).apply { setLocale(locale) }
                        val localizedContext = activity.createConfigurationContext(configuration)
                        activity.setContent {
                            val paging = PagingCollection(
                                identity = library.state.value.generationIdentity,
                                pages = library.pages,
                            ).collectAsPresentedPagingCollection()
                            CompositionLocalProvider(
                                LocalConfiguration provides configuration,
                                LocalContext provides localizedContext,
                                LocalResources provides localizedContext.resources,
                                LocalDensity provides Density(1f, fontScale),
                                LocalLayoutDirection provides layoutDirection,
                            ) {
                                MjGalleryTheme {
                                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                        TimelineScreen(
                                            state = library.state.value,
                                            items = paging.items,
                                            pagingGenerationIdentity = paging.identity,
                                            gridConfiguration = TimelineGridConfiguration(
                                                TimelineGridProfile.COMPACT,
                                                TimelineGridColumnChoice.THREE,
                                            ),
                                            callbacks = library.callbacks,
                                            preview = TimelinePreview { _, _, _, _, modifier -> Box(modifier) },
                                            previewPrefetchLifecycle = EMPTY_PREVIEW_PREFETCH,
                                            modifier = Modifier.width(360.dp).height(500.dp)
                                                .motionEventSpy { event ->
                                                    deliveredMotion += "${event.eventTime},${event.actionMasked},${event.x},${event.y},history=${event.historySize}"
                                                }
                                                .semantics { testTagsAsResourceId = true },
                                        )
                                    }
                                }
                            }
                        }
                    }
                    await("Initial fixture page loads") { library.initialLoad.isCompleted }
                    awaitLeadingDate(dates.first())
                    var previousThumbColor: Int? = null
                    await("Initial thumb pixels are drawn at the newest end") {
                        val handle = nodes().singleOrNull { it.tag == HANDLE }?.bounds ?: return@await false
                        val screenshot = requireNotNull(automation.takeScreenshot())
                        try {
                            val sampleX = if (rtl) handle.left + 26 else handle.right - 27
                            val color = screenshot.getPixel(sampleX, handle.top + 22)
                            val rows = (handle.top until handle.bottom).filter { y -> screenshot.getPixel(sampleX, y) == color }
                            val drawn = rows.size in 34..44 && rows.first() in handle.top..handle.top + 4 &&
                                rows.last() - rows.first() + 1 == rows.size
                            val stable = drawn && previousThumbColor == color
                            previousThumbColor = color.takeIf { drawn }
                            if (stable) thumbColor = color
                            stable
                        } finally {
                            screenshot.recycle()
                        }
                    }
                    thumbBounds()
                    test(library)
                } catch (failure: Throwable) {
                    try {
                        capture("failure")
                    } catch (captureFailure: Throwable) {
                        failure.addSuppressed(captureFailure)
                    }
                    throw failure
                } finally {
                    try {
                        if (downTime != null) up()
                    } finally {
                        library.releasePages()
                    }
                }
            }
        } finally {
            automation.serviceInfo = previousServiceInfo
        }
    }

    fun down(x: Float, y: Float) {
        check(downTime == null)
        downTime = SystemClock.uptimeMillis()
        inject(MotionEvent.ACTION_DOWN, x, y)
    }
    fun awaitFrames() {
        val drawn = CountDownLatch(1)
        instrumentation.runOnMainSync {
            Choreographer.getInstance().postFrameCallback {
                Choreographer.getInstance().postFrameCallback { drawn.countDown() }
            }
        }
        assertTrue("Android did not deliver two rendering frames", drawn.await(5, TimeUnit.SECONDS))
    }
    fun move(x: Float, y: Float, intervalMillis: Long = 16) {
        SystemClock.sleep(intervalMillis)
        inject(MotionEvent.ACTION_MOVE, x, y)
    }
    fun up() {
        try { inject(MotionEvent.ACTION_UP, pointerX, pointerY) } finally { downTime = null }
    }

    fun pinWheels(wheelTag: String = "timeline-day-wheel"): Rect {
        val thumb = thumbBounds()
        down(thumb.exactCenterX(), thumb.exactCenterY())
        await("Handle press shows $wheelTag") { nodes().any { it.tag == wheelTag } }
        val wheel = node(wheelTag).bounds
        move(wheel.exactCenterX(), wheel.exactCenterY())
        await("Entering $wheelTag hides the handle and pins all wheels") {
            nodes().none { it.tag == HANDLE } && nodes().any { it.tag == "timeline-date-wheel-dismiss" }
        }
        val panel = node(LABELS).bounds
        up()
        await("Pinned panel remains after handle release") { nodes().singleOrNull { it.tag == LABELS }?.bounds == panel }
        return panel
    }

    fun beginWheelGesture(wheelTag: String): Rect = node(wheelTag).bounds.also {
        down(it.exactCenterX(), it.exactCenterY())
    }

    fun moveWheelStops(bounds: Rect, stops: Int) {
        move(bounds.exactCenterX(), bounds.exactCenterY() - stops * 24f)
    }

    fun dragWheel(wheelTag: String, stops: Int) {
        val bounds = beginWheelGesture(wheelTag)
        moveWheelStops(bounds, stops)
        up()
    }

    fun dragGridUp() {
        val grid = node("timeline-grid").bounds
        val x = grid.left + minOf(72, grid.width() / 4)
        val start = grid.bottom - 72f
        val distance = grid.height() - 144f
        repeat(2) {
            down(x.toFloat(), start)
            repeat(4) { step -> move(x.toFloat(), start - distance * (step + 1) / 4f) }
            up()
        }
    }

    fun dismissWheels() {
        val close = node("timeline-date-wheel-dismiss").bounds
        down(close.exactCenterX(), close.exactCenterY())
        up()
        await("Dismiss restores the date handle") { nodes().any { it.tag == HANDLE } && nodes().none { it.tag == LABELS } }
    }
    private fun inject(action: Int, x: Float, y: Float) {
        val event = MotionEvent.obtain(requireNotNull(downTime), SystemClock.uptimeMillis(), action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            assertTrue("Android rejected MotionEvent action=$action x=$x y=$y", automation.injectInputEvent(event, true))
            pointerX = x
            pointerY = y
        } finally { event.recycle() }
    }

    data class Node(val tag: String, val text: String, val description: String, val state: String,
        val bounds: Rect, val actions: List<String>)
    fun nodes(): List<Node> {
        automation.clearCache()
        val root = automation.rootInActiveWindow ?: return emptyList()
        return buildList {
            fun visit(node: AccessibilityNodeInfo) {
                val bounds = Rect().also(node::getBoundsInScreen)
                add(Node(node.viewIdResourceName.orEmpty(), node.text?.toString().orEmpty(),
                    node.contentDescription?.toString().orEmpty(), node.stateDescription?.toString().orEmpty(), bounds,
                    node.actionList.mapNotNull { it.label?.toString() }))
                repeat(node.childCount) { index -> node.getChild(index)?.let(::visit) }
            }
            visit(root)
        }
    }
    fun node(tag: String): Node = nodes().singleOrNull { it.tag == tag }
        ?: throw AssertionError("Expected exactly one accessibility node tagged $tag; tree=${nodes()}")
    fun thumbBounds(): Rect {
        val handle = node(HANDLE).bounds
        val screenshot = requireNotNull(automation.takeScreenshot())
        try {
            val rows = (handle.top until handle.bottom).filter { y ->
                screenshot.getPixel(if (rtl) handle.left + 26 else handle.right - 27, y) == thumbColor
            }
            assertTrue(
                "Expected one 44px pill: its rounded ends leave 34 to 44 fill rows in the sampled column; got rows=$rows",
                rows.size in 34..44,
            )
            assertEquals("Thumb fill must be contiguous", rows.size, rows.last() - rows.first() + 1)
            val top = rows.first() - (44 - rows.size) / 2
            return Rect(if (rtl) handle.left else handle.right - 32, top,
                if (rtl) handle.left + 32 else handle.right, top + 44)
        } finally { screenshot.recycle() }
    }
    fun dayRows(): Map<String, Float> {
        val tree = nodes()
        val wheel = tree.single { it.tag == "timeline-day-wheel" }
        val rows = tree.filter { it.tag.startsWith("timeline-day-wheel-step-") }
        assertTrue("Day wheel must expose rendered labels", rows.isNotEmpty())
        assertEquals("Each date must have one moving representation, not crossfades",
            rows.size, rows.map { it.text }.distinct().size)
        return rows.sortedBy { it.bounds.exactCenterY() }.associate {
            it.text to it.bounds.exactCenterY() - wheel.bounds.top
        }
    }
    fun leadingDate(tree: List<Node>): String? {
        val grid = tree.singleOrNull { it.tag == "timeline-grid" }?.bounds ?: return null
        return tree.filter { it.description.contains("parity-") && !it.bounds.isEmpty && Rect.intersects(grid, it.bounds) }
            .minWithOrNull(compareBy({ it.bounds.top }, { it.bounds.left }))
            ?.description?.substringAfter("parity-")?.take(10)
    }
    fun awaitLeadingDate(expected: String) = await("First visible Timeline media date must be $expected") {
        leadingDate(nodes()) == expected
    }
    fun awaitDescription(tag: String, expected: String) = await("$tag stateDescription must be $expected") {
        nodes().singleOrNull { it.tag == tag }?.state == expected
    }
    fun await(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 5_000
        do {
            if (condition()) return
            SystemClock.sleep(16)
        } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("$message (5s deadline); accessibility tree=${nodes()}")
    }
    fun capture(stage: String) {
        val output = File(requireNotNull(instrumentation.targetContext.getExternalFilesDir(null)),
            "timeline-product-interaction")
        check(output.isDirectory || output.mkdirs())
        val stem = File(output, "$artifactName-$stage")
        File("$stem.txt").writeText(nodes().joinToString("\n"))
        File("$stem.motion.txt").writeText(deliveredMotion.joinToString("\n"))
        val screenshot = requireNotNull(automation.takeScreenshot()) { "UiAutomation screenshot unavailable" }
        try {
            File("$stem.png").outputStream().use { check(screenshot.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally { screenshot.recycle() }
        instrumentation.sendStatus(0, Bundle().apply {
            putString("stream", "Timeline evidence: $stem.{png,txt}\n")
        })
    }

    val HANDLE = "timeline-scroll-handle"
    val LABELS = "timeline-date-labels"
    val DAYS = listOf("2026-08-31", "2026-08-28", "2026-08-23", "2026-08-17", "2026-08-12", "2026-08-06", "2026-08-02")
    val PERIODS = listOf(
        "2026-08-20", "2026-08-12", "2026-06-29", "2026-06-14", "2026-04-08", "2026-02-02",
        "2025-12-31", "2025-07-31", "2025-07-28", "2025-07-11", "2025-04-29", "2025-04-25", "2024-11-05")
    val L_DATES = listOf(
        "2026-12-31", "2026-11-30", "2026-11-29", "2026-08-12", "2026-04-08", "2026-02-02",
        "2025-12-30", "2025-02-28", "2025-02-27", "2025-02-12", "2024-07-04")
    private val EMPTY_PREVIEW_PREFETCH = PreviewPrefetchLifecycle { _, _ -> }
}

internal enum class PageFailure { EMPTY, ERROR, MISSING_KEY }
