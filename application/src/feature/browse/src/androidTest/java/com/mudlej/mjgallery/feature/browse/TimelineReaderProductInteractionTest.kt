package com.mudlej.mjgallery.feature.browse

import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.PagingData
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.domain.media.TimelineDayIndex
import com.mudlej.mjgallery.domain.media.TimelineDirection
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.domain.media.TimelinePosition
import com.mudlej.mjgallery.domain.media.TimelineQuery
import com.mudlej.mjgallery.domain.navigation.RootDestination
import com.mudlej.mjgallery.domain.navigation.SecondaryRouteDescriptor
import com.mudlej.mjgallery.preferences.AppLocale
import com.mudlej.mjgallery.preferences.AppPalette
import com.mudlej.mjgallery.preferences.AppPreferences
import com.mudlej.mjgallery.preferences.AppTheme
import com.mudlej.mjgallery.preferences.PreferenceLoadState
import com.mudlej.mjgallery.preferences.PreferenceStore
import com.mudlej.mjgallery.preferences.PreferenceUpdateFailure
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import com.mudlej.mjgallery.feature.browse.TimelineScreenState
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineReaderFailure
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineReaderProductInteractionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation

    @Test
    fun sustainedDayLaneUsesLocalPhotosThenSupersedesDelayedDeepGenerationAndContinuesHeld() {
        val context = instrumentation.targetContext
        val zone = ZoneId.systemDefault()
        val newest = LocalDate.of(2026, 8, 31)
        val scope = MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL)
        val query = TimelineQuery(TimelineDirection.NEWEST_FIRST, zone.id)
        val rows = (0 until 31).flatMap { day ->
            (0 until 120).map { within ->
                val ordinal = day * 120 + within
                val date = newest.minusDays(day.toLong())
                val key = requireNotNull(
                    MediaKey.create(
                        "external_primary",
                        MediaKind.IMAGE,
                        Long.MAX_VALUE - ordinal,
                    ).getOrNull(),
                )
                val instant = date.atTime(12, 0).atZone(zone).toInstant().toEpochMilli() + 120 - within
                val media = MediaTile(
                    key = key,
                    displayName = "reader-parity-$date-${within.toString().padStart(2, '0')}",
                    mimeType = "image/jpeg",
                    width = 10,
                    height = 10,
                    durationMillis = 0,
                    timelineInstant = instant,
                    dateAdded = 1,
                    generationModified = 1,
                    size = 1,
                )
                TimelinePageItem(
                    media = media,
                    position = TimelinePosition(instant, 1, media.key),
                    globalOrdinal = ordinal,
                    presentationRevision = 1,
                    epochDay = date.toEpochDay(),
                    startsEpochDay = within == 0,
                )
            }
        }
        val snapshot = TimelineReaderSnapshot(query, presentationRevision = 1, itemCount = rows.size)
        val readerFixture = BoundedTimelineReader(snapshot, rows)
        val attempts = CopyOnWriteArrayList<TimelineTarget>()
        val cancelled = CopyOnWriteArrayList<TimelineTarget>()
        val admitted = CopyOnWriteArrayList<TimelineNavigationRequest>()
        val measuredKeys = CopyOnWriteArrayList<Pair<MediaKey, MediaKey>>()
        val allowDeep = CompletableDeferred<Unit>()
        val reader = object : TimelineReader by readerFixture {
            override suspend fun open(query: TimelineQuery, target: TimelineTarget) = run {
                attempts += target
                if (target is TimelineTarget.Ordinal) {
                    try { allowDeep.await() } catch (failure: kotlinx.coroutines.CancellationException) {
                        cancelled += target
                        throw failure
                    }
                }
                readerFixture.open(query, target)
            }
        }
        val store = ViewModelStore()
        lateinit var viewModel: TimelineViewModel
        val serviceInfo = automation.serviceInfo
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
        }
        var downTime: Long? = null
        var x = 0f
        var y = 0f
        fun pointer(action: Int, nextX: Float = x, nextY: Float = y) {
            if (action == MotionEvent.ACTION_MOVE) SystemClock.sleep(16)
            x = nextX
            y = nextY
            if (action == MotionEvent.ACTION_DOWN) downTime = SystemClock.uptimeMillis()
            val event = MotionEvent.obtain(requireNotNull(downTime), SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try { assertTrue(automation.injectInputEvent(event, true)) } finally { event.recycle() }
            if (action == MotionEvent.ACTION_UP) downTime = null
        }
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { activityScenario ->
                activityScenario.onActivity { activity ->
                    viewModel = TimelineViewModel(MutableStateFlow(LibraryState.Ready(scope, snapshot.itemCount, snapshot.presentationRevision)), reader, SavedStateHandle())
                    store.put("timeline-product", viewModel)
                    activity.setContent {
                        val presentation by viewModel.presentation.collectAsStateWithLifecycle()
                        val paging = PagingCollection(
                            identity = (presentation.state as? TimelineScreenState.Content)?.generationIdentity,
                            pages = presentation.pages,
                        ).collectAsPresentedPagingCollection()
                        MjGalleryTheme {
                            Box(Modifier.fillMaxSize().semantics { testTagsAsResourceId = true }) {
                                TimelineScreen(
                                    state = presentation.state,
                                    items = paging.items,
                                    pagingGenerationIdentity = paging.identity,
                                    gridConfiguration = TimelineGridConfiguration(
                                        TimelineGridProfile.COMPACT,
                                        TimelineGridColumnChoice.THREE,
                                    ),
                                    callbacks = TimelineCallbacks(
                                        onRequestAccess = {},
                                        onChangeAccess = {},
                                        onRetry = viewModel::retry,
                                        onOpenSettings = {},
                                        onGridColumnsChanged = { _, _ -> TimelineGridPreferenceWriteResult.SAVED },
                                        onReflowRequested = viewModel::requestReflow,
                                        onViewportAnchorChanged = viewModel::updateViewportAnchor,
                                        onPlacementAcknowledged = { id, measured ->
                                            val expected = (viewModel.presentation.value.state as TimelineScreenState.Content)
                                                .settledPlacement?.position?.position?.key
                                            if (expected != null) measuredKeys += expected to measured.position.key
                                            viewModel.acknowledgePlacementFromRoute(null, id, measured)
                                        },
                                        onPlacementRejected = viewModel::rejectPlacement,
                                        onNavigationRequested = { request ->
                                            viewModel.navigate(request)?.also(admitted::add)
                                        },
                                    ),
                                    preview = TimelinePreview { _, _, _, _, modifier -> Box(modifier) },
                                    previewPrefetchLifecycle = EMPTY_PREVIEW_PREFETCH,
                                )
                            }
                        }
                    }
                }
                await("Reader metadata and initial page") {
                    val content = viewModel.presentation.value.state as? TimelineScreenState.Content
                    content?.navigationIndex?.size == 31 && content.settledPlacement == null && leadingDate() == newest.toString()
                }
                val initialGeneration = viewModel.presentation.value.generationId
                val density = context.resources.displayMetrics.density
                val handle = node("timeline-scroll-handle").bounds
                val startY = handle.top + 22 * density
                val handleX = handle.right - 8 * density
                val localY = startY + (handle.height() - 44 * density) * 0.002f
                pointer(MotionEvent.ACTION_DOWN, handleX, startY)
                val firstPhoto = leadingPhoto()
                pointer(MotionEvent.ACTION_MOVE, handleX, localY)
                await("Ready local photos move while held") { leadingPhoto() != firstPhoto }
                assertEquals("A loaded date must not open a reader generation", listOf(TimelineTarget.Start), attempts.toList())
                assertEquals(initialGeneration, viewModel.presentation.value.generationId)
                val dayWheel = node("timeline-day-wheel").bounds
                val wheelX = dayWheel.exactCenterX()
                val wheelY = dayWheel.exactCenterY()
                pointer(MotionEvent.ACTION_MOVE, wheelX, wheelY)
                await("Day wheel pins and hides the handle") {
                    nodes().singleOrNull { it.tag == "timeline-date-labels" }?.state == "Day" &&
                        nodes().none { it.tag == "timeline-scroll-handle" }
                }
                pointer(MotionEvent.ACTION_MOVE, wheelX, wheelY - 24 * density)
                var day = 1
                await("Deep reader is blocked") { attempts.size > 1 }
                val firstDeep = attempts.last()
                repeat(3) {
                    day++
                    pointer(MotionEvent.ACTION_MOVE, wheelX, wheelY - day * 24 * density)
                    val expected = newest.minusDays(day.toLong()).dayOfMonth.toString()
                    await("Requested date advances during generation delay") { nodes().singleOrNull { it.tag == "timeline-day-wheel" }?.state == expected }
                }
                val finalTarget = day * 120
                await("Latest deep intent replaces the first without acknowledgement") {
                    (attempts.last() as? TimelineTarget.Ordinal)?.value == finalTarget && firstDeep in cancelled
                }
                assertEquals(initialGeneration, viewModel.presentation.value.generationId)
                capture("reader-delayed-held")
                allowDeep.complete(Unit)
                await("Latest matching Reader page placed under the held wheel") {
                    leadingDate() == newest.minusDays(day.toLong()).toString() &&
                        (viewModel.presentation.value.state as? TimelineScreenState.Content)?.settledPlacement == null
                }
                assertEquals("Day", node("timeline-date-labels").state)
                assertEquals(2L, readerFixture.counters().generationsOpened)
                day++
                pointer(MotionEvent.ACTION_MOVE, wheelX, wheelY - day * 24 * density)
                await("The same pointer continues after generation replacement") { leadingDate() == newest.minusDays(day.toLong()).toString() }
                assertEquals(3L, readerFixture.counters().generationsOpened)
                assertEquals(1L, readerFixture.counters().navigationBuilds)
                assertTrue(admitted.isNotEmpty())
                assertTrue(admitted.all { it.status == TimelineNavigationStatus.PENDING })
                assertTrue(measuredKeys.isNotEmpty())
                assertTrue(measuredKeys.all { (requested, measured) -> requested == measured })
                capture("reader-continued-held")
                pointer(MotionEvent.ACTION_UP)
            }
        } finally {
            if (downTime != null) pointer(MotionEvent.ACTION_UP)
            allowDeep.complete(Unit)
            instrumentation.runOnMainSync { store.clear() }
            automation.serviceInfo = serviceInfo
        }
    }

    private class BoundedTimelineReader(
        private val snapshot: TimelineReaderSnapshot,
        private val values: List<TimelinePageItem>,
    ) : TimelineReader {
        private var generationsOpened = 0L
        private var navigationBuilds = 0L
        private var navigationIndex: TimelineDayIndex? = null

        override suspend fun open(
            query: TimelineQuery,
            target: TimelineTarget,
        ): Either<TimelineReaderFailure, TimelineGeneration> {
            if (query != snapshot.query) return TimelineReaderFailure.STALE_GENERATION.left()
            val ordinal = when (target) {
                TimelineTarget.Start -> 0
                TimelineTarget.End -> values.lastIndex
                is TimelineTarget.Ordinal -> {
                    if (target.snapshot != snapshot) {
                        return TimelineReaderFailure.STALE_GENERATION.left()
                    }
                    target.value
                }
                is TimelineTarget.Fraction ->
                    (target.value * values.lastIndex.toDouble()).toInt()
                is TimelineTarget.Date -> values.indexOfFirst { it.epochDay <= target.epochDay }
                    .takeIf { it >= 0 } ?: values.lastIndex
                is TimelineTarget.Media -> values.indexOfFirst { it.media.key == target.key }
                    .takeIf { it >= 0 }
                    ?: values.indices.minBy { index ->
                        kotlin.math.abs(values[index].position.timelineInstant - target.fallbackPosition.timelineInstant)
                    }
            }
            val selected = values[ordinal]
            val windowStart = (ordinal - PAGE_SIZE / 2).coerceIn(
                0,
                (values.size - PAGE_SIZE).coerceAtLeast(0),
            )
            val window = values.subList(windowStart, minOf(windowStart + PAGE_SIZE, values.size))
            generationsOpened++
            return TimelineGeneration(
                snapshot = snapshot,
                resolvedTarget = TimelineResolvedTarget(selected.position, ordinal, snapshot),
                pages = flowOf(PagingData.from(window)),
            ).right()
        }

        override suspend fun prepareNavigation(
            query: TimelineQuery,
        ): Either<TimelineReaderFailure, TimelineDayIndex> {
            if (query != snapshot.query) return TimelineReaderFailure.STALE_GENERATION.left()
            navigationIndex?.let { return it.right() }
            navigationBuilds++
            return TimelineDayIndex.Builder(snapshot.presentationRevision, query.timeZoneId).apply {
                values.asReversed().forEach { append(it.epochDay, 1) }
            }.build().also { navigationIndex = it }.right()
        }

        override fun counters() = TimelineReaderCounters(
            generationsOpened = generationsOpened,
            semanticTargetsResolved = generationsOpened,
            pageLoads = 0,
            pageRowsRead = 0,
            invalidPageLoads = 0,
            sqlitePageErrors = 0,
            dirtySeekRebuilds = 0,
            seekRebuildRowsScanned = 0,
            localSeekRowsScanned = 0,
            navigationBuilds = navigationBuilds,
        )

        private companion object {
            const val PAGE_SIZE = 60
        }
    }

    private data class Node(val tag: String, val description: String, val state: String, val bounds: Rect)
    private fun nodes(): List<Node> {
        automation.clearCache()
        val root = automation.rootInActiveWindow ?: return emptyList()
        return buildList {
            fun visit(node: AccessibilityNodeInfo) {
                add(Node(node.viewIdResourceName.orEmpty(), node.contentDescription?.toString().orEmpty(), node.stateDescription?.toString().orEmpty(), Rect().also(node::getBoundsInScreen)))
                repeat(node.childCount) { node.getChild(it)?.let(::visit) }
            }
            visit(root)
        }
    }
    private fun node(tag: String) = nodes().single { it.tag == tag }
    private fun leadingPhoto(): String? = nodes().filter { it.description.startsWith("reader-parity-") && !it.bounds.isEmpty }
        .minWithOrNull(compareBy({ it.bounds.top }, { it.bounds.left }))?.description
    private fun leadingDate(): String? = leadingPhoto()?.removePrefix("reader-parity-")?.take(10)
    private fun await(message: String, predicate: () -> Boolean) {
        val deadline = SystemClock.uptimeMillis() + 10_000
        do { if (predicate()) return; SystemClock.sleep(16) } while (SystemClock.uptimeMillis() < deadline)
        throw AssertionError("$message; nodes=${nodes()}")
    }
    private fun capture(name: String) {
        val file = File(instrumentation.targetContext.getExternalFilesDir(null), "timeline-product-interaction/$name.png")
        check(file.parentFile!!.isDirectory || file.parentFile!!.mkdirs())
        val bitmap = requireNotNull(automation.takeScreenshot())
        try { file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } } finally { bitmap.recycle() }
    }

}
