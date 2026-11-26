package com.mudlej.mjgallery.feature.browse

import android.accessibilityservice.AccessibilityServiceInfo
import android.content.res.Configuration
import android.graphics.Rect
import android.os.SystemClock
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.PagingSource
import androidx.paging.PagingState
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import arrow.core.right
import com.mudlej.mjgallery.design.MjGalleryTheme
import com.mudlej.mjgallery.domain.media.*
import com.mudlej.mjgallery.preferences.TimelineGridColumnChoice
import com.mudlej.mjgallery.preferences.TimelineGridProfile
import com.mudlej.mjgallery.feature.browse.*
import com.mudlej.mjgallery.library.LibraryState
import com.mudlej.mjgallery.library.TimelineGeneration
import com.mudlej.mjgallery.library.TimelineReader
import com.mudlej.mjgallery.library.TimelineReaderCounters
import com.mudlej.mjgallery.library.TimelineReaderSnapshot
import com.mudlej.mjgallery.library.TimelineResolvedTarget
import com.mudlej.mjgallery.library.TimelineTarget
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class TimelineUiOwnershipTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val automation = instrumentation.uiAutomation

    @Test
    fun sameGenerationPrependCannotAcknowledgeAliasedIndicesBeforeActualPlacement() = withScreen(Reader(prepend = true)) { _, reader, model ->
        val original = model.content().generationIdentity
        reader.beforePrepend = {
            reader.holdLayout.value = true
            reader.checkPlacement = true
            val item = reader.values[36]
            model.navigate(TimelineNavigationRequest(50, original, 7,
                TimelineNavigationPosition(item.epochDay, 36, 0, true),
                localAnchor = TimelineViewportAnchor(item.position, 7, 0, original)))
        }
        reader.release.complete(Unit)
        await("Prepend has reached the delayed layout") { reader.prependDelivered.isCompleted }
        repeat(4) { nextFrame() }
        assertFalse("An index/offset match is not placement evidence", reader.prematureAcknowledgement)
        instrumentation.runOnMainSync { reader.holdLayout.value = false }
        await("Actual requested header and MediaKey are laid out") {
            model.content().navigationRequest?.status == TimelineNavigationStatus.PLACED && reader.targetTop == reader.screenTop + 64 + 2 + 46
        }
        assertFalse(reader.prematureAcknowledgement)
        assertEquals(reader.screenTop + 64 + 2 + 46, reader.targetTop)
        assertEquals(original, model.content().generationIdentity)
        assertEquals(listOf(TimelineTarget.Start), reader.targets.toList())
    }

    @Test
    fun pendingHandleThumbSurvivesActivityRecreationWithRetainedViewModel() = withScreen(Reader(block = true)) { scenario, reader, first ->
        val handle = bounds(node("timeline-scroll-handle"))
        val thumb = awaitThumb(handle)
        gesture(thumb.exactCenterX(), thumb.exactCenterY(), thumb.exactCenterX(), handle.top + 376f * 0.5f + thumb.height() / 2f)
        await("Pending request") { first.content().navigationRequest?.status == TimelineNavigationStatus.PENDING }
        val request = requireNotNull(first.content().navigationRequest)
        assertNotNull(request.handleFraction)
        val pendingHandle = bounds(node("timeline-scroll-handle"))
        val before = awaitThumb(pendingHandle).top - pendingHandle.top
        scenario.recreate()
        val retained = attach(scenario, reader)
        assertSame(first, retained)
        await("Remounted handle") { find("timeline-scroll-handle") != null }
        await("Raw thumb position survives remount") {
            val remounted = bounds(node("timeline-scroll-handle"))
            thumbOrNull(remounted)?.let { kotlin.math.abs(it.top - remounted.top - before) <= 1 } == true
        }
        assertEquals(request, retained.content().navigationRequest)
        assertEquals(2, reader.targets.size)
        reader.release.complete(Unit)
        await("Matching target placed after recreation") { retained.content().navigationRequest?.status == TimelineNavigationStatus.PLACED }
    }

    @Test
    fun retryControlReplaysHeaderAndMediaPixelOffsetsAndClearsOnlyNavigationError() {
        for ((header, offset) in listOf(true to 17, false to 31)) {
            withScreen(Reader(failPage = true)) { _, reader, model ->
                val content = model.content()
                val request = TimelineNavigationRequest(40, content.generationIdentity, content.presentationRevision,
                    TimelineNavigationPosition(reader.values[12].epochDay, 12, offset, header), contentFraction = 0.2f, handleFraction = 0.19f)
                instrumentation.runOnMainSync { model.navigate(request) }
                await("Failed target retains retry intent") { model.content().navigationFailed }
                assertEquals(request.position, model.content().navigationRequest?.position)
                val retryLabel = instrumentation.targetContext.getString(com.mudlej.mjgallery.feature.browse.R.string.browse_timeline_retry)
                await("The actual Retry control is rendered") { allNodes().any { it.contentDescription?.toString() == retryLabel } }
                val retry = allNodes().first { it.contentDescription?.toString() == retryLabel }
                val button = bounds(retry)
                gesture(button.exactCenterX(), button.exactCenterY())
                await("Retry places the exact requested target") { model.content().navigationRequest?.status == TimelineNavigationStatus.PLACED }
                assertEquals(request.position, model.content().navigationRequest?.position)
                assertFalse(model.content().navigationFailed)
                assertTrue(allNodes().none { it.viewIdResourceName == "timeline-target-error" })
                assertEquals(listOf(null, 12, 12), reader.targets.map { (it as? TimelineTarget.Ordinal)?.value })
                assertTrue(
                    reader.targets.filterIsInstance<TimelineTarget.Ordinal>().all {
                        it.snapshot == TimelineReaderSnapshot(
                            model.content().generationIdentity.query,
                            7,
                            reader.values.size,
                        )
                    },
                )
                assertEquals(listOf(true, true), reader.ordinalUsedIssuedSnapshot)
                val grid = bounds(node("timeline-grid"))
                val media = allNodes().first { it.contentDescription?.toString()?.startsWith("ownership-12,") == true }
                val expectedTop = if (header) grid.top + 2 + 46 - offset else grid.top
                assertEquals("Header-at-top and pixel offset survive the actual Retry button", expectedTop, bounds(media).top)
            }
        }
    }

    private fun withScreen(reader: Reader, test: (ActivityScenario<ComponentActivity>, Reader, TimelineViewModel) -> Unit) {
        val info = automation.serviceInfo
        automation.serviceInfo = automation.serviceInfo.apply { flags = flags or AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS }
        try {
            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                val model = attach(scenario, reader)
                await("Initial page and metadata") {
                    (model.presentation.value.state as? TimelineScreenState.Content)?.let { it.navigationIndex != null && it.settledPlacement == null } == true && find("timeline-scroll-handle") != null
                }
                test(scenario, reader, model)
            }
        } finally { reader.release.complete(Unit); automation.serviceInfo = info }
    }

    private fun attach(scenario: ActivityScenario<ComponentActivity>, reader: Reader): TimelineViewModel {
        lateinit var model: TimelineViewModel
        scenario.onActivity { activity ->
            model = ViewModelProvider(activity, object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T = TimelineViewModel(
                    MutableStateFlow(LibraryState.Ready(MediaAccessScope(MediaGrant.FULL, MediaGrant.FULL), reader.values.size, 7)), reader, SavedStateHandle(),
                ) as T
            })[TimelineViewModel::class.java]
            val configuration = Configuration(activity.resources.configuration).apply { setLocale(Locale.US) }
            val context = activity.createConfigurationContext(configuration)
            activity.setContent {
                val presentation by model.presentation.collectAsStateWithLifecycle()
                val paging = PagingCollection(
                    identity = (presentation.state as? TimelineScreenState.Content)?.generationIdentity,
                    pages = presentation.pages,
                ).collectAsPresentedPagingCollection()
                CompositionLocalProvider(LocalDensity provides Density(1f), LocalConfiguration provides configuration,
                    LocalContext provides context, LocalResources provides context.resources) {
                    MjGalleryTheme {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            TimelineScreen(presentation.state, paging.items, paging.identity,
                                TimelineGridConfiguration(TimelineGridProfile.COMPACT, TimelineGridColumnChoice.THREE),
                                TimelineCallbacks({}, {}, model::retry, {}, { _, _ -> TimelineGridPreferenceWriteResult.SAVED },
                                      model::requestReflow, model::updateViewportAnchor, { id, measured ->
                                         if (reader.checkPlacement && (measured.position.key != reader.values[36].media.key ||
                                             measured.globalOrdinal != 36 || measured.pixelOffset != 2 + 44)) reader.prematureAcknowledgement = true
                                         model.acknowledgePlacementFromRoute(null, id, measured)
                                    }, model::rejectPlacement, model::navigate),
                                TimelinePreview { tile, _, _, _, modifier -> Box(modifier.onGloballyPositioned {
                                    if (reader.checkPlacement && tile.key == reader.values[36].media.key) reader.targetTop = it.positionInRoot().y.toInt()
                                }) },
                                EMPTY_PREVIEW_PREFETCH,
                                modifier = Modifier.width(360.dp).height(500.dp)
                                    .onGloballyPositioned { reader.screenTop = it.positionInRoot().y.toInt() }
                                    .layout { measurable, constraints ->
                                        val placeable = measurable.measure(constraints)
                                        layout(placeable.width, placeable.height) { if (!reader.holdLayout.value) placeable.place(0, 0) }
                                    }.semantics { testTagsAsResourceId = true },
                            )
                        }
                    }
                }
            }
        }
        return model
    }

    private class Reader(val block: Boolean = false, val failPage: Boolean = false, val prepend: Boolean = false) : TimelineReader {
        val release = CompletableDeferred<Unit>()
        val targets = CopyOnWriteArrayList<TimelineTarget>()
        val issuedSnapshots = CopyOnWriteArrayList<TimelineReaderSnapshot>()
        val ordinalUsedIssuedSnapshot = CopyOnWriteArrayList<Boolean>()
        val holdLayout = mutableStateOf(false)
        var beforePrepend: (() -> Unit)? = null
        val prependDelivered = CompletableDeferred<Unit>()
        var checkPlacement = false
        @Volatile var prematureAcknowledgement = false
        var screenTop = 0
        @Volatile var targetTop: Int? = null
        val values = List(84) { ordinal ->
            val date = LocalDate.of(2026, 8, 31).minusDays((ordinal / 12).toLong())
            val instant = date.atTime(12, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() + 12 - ordinal % 12
            val key = requireNotNull(MediaKey.create("external_primary", MediaKind.IMAGE, ordinal + 1L).getOrNull())
            val media = MediaTile(key, "ownership-$ordinal", "image/jpeg", 10, 10, 0, instant, 1, 1, 1)
            TimelinePageItem(media, TimelinePosition(instant, 1, key), ordinal, 7, date.toEpochDay(), ordinal % 12 == 0)
        }
        override suspend fun prepareNavigation(query: TimelineQuery) = TimelineDayIndex.Builder(7, query.dayZoneId).apply {
            values.map { it.epochDay }.distinct().sorted().forEach { append(it, 12) }
        }.build().right()
        override suspend fun open(query: TimelineQuery, target: TimelineTarget) = run {
            if (target is TimelineTarget.Ordinal) {
                ordinalUsedIssuedSnapshot += target.snapshot === issuedSnapshots.lastOrNull()
            }
            targets += target
            val generation = targets.size
            val ordinal = (target as? TimelineTarget.Ordinal)?.value ?: if (prepend) 72 else 0
            if (block && generation > 1) release.await()
            val selected = values[ordinal]
            val pages: Flow<PagingData<TimelinePageItem>> = Pager(PagingConfig(60, initialLoadSize = 60, enablePlaceholders = false)) {
                object : PagingSource<Int, TimelinePageItem>() {
                    override fun getRefreshKey(state: PagingState<Int, TimelinePageItem>): Int? = null
                    override suspend fun load(params: LoadParams<Int>): LoadResult<Int, TimelinePageItem> {
                        if (prepend) {
                            if (params is LoadParams.Prepend) {
                                release.await()
                                withContext(Dispatchers.Main) { beforePrepend!!.invoke() }
                                prependDelivered.complete(Unit)
                                return LoadResult.Page(values.take(36), null, null)
                            }
                            return LoadResult.Page(values.drop(36), 0, null)
                        }
                        if (failPage && generation == 2) return LoadResult.Error(java.io.IOException("controlled target page error"))
                        val page = if (generation == 1) values.take(12) else values.drop((ordinal - 12).coerceAtLeast(0)).take(60)
                        return LoadResult.Page(page, null, null)
                    }
                }
            }.flow
            val snapshot = TimelineReaderSnapshot(query, 7, values.size)
            issuedSnapshots += snapshot
            TimelineGeneration(
                snapshot,
                TimelineResolvedTarget(selected.position, ordinal, snapshot),
                pages,
            ).right()
        }
        override fun counters() = TimelineReaderCounters(0, 0, 0, 0, 0, 0, 0, 0, 0)
    }

    private fun TimelineViewModel.content() = presentation.value.state as TimelineScreenState.Content
    private fun allNodes(): List<AccessibilityNodeInfo> {
        automation.clearCache()
        val root = automation.rootInActiveWindow ?: return emptyList()
        return buildList {
            fun visit(node: AccessibilityNodeInfo) { add(node); repeat(node.childCount) { node.getChild(it)?.let(::visit) } }
            visit(root)
        }
    }
    private fun find(tag: String) = allNodes().singleOrNull { it.viewIdResourceName == tag }
    private fun node(tag: String) = requireNotNull(find(tag))
    private fun bounds(node: AccessibilityNodeInfo) = Rect().also(node::getBoundsInScreen)
    private fun awaitThumb(handle: Rect): Rect {
        var result: Rect? = null
        await("Timeline scroll thumb was not drawn") {
            thumbOrNull(handle)?.also { result = it } != null
        }
        return requireNotNull(result)
    }
    private fun thumbOrNull(handle: Rect): Rect? {
        val bitmap = requireNotNull(automation.takeScreenshot())
        try {
            val colors = (handle.top until handle.bottom).groupBy { bitmap.getPixel(handle.right - 27, it) }
            val rows = colors.values.singleOrNull { it.size in 34..44 && it.last() - it.first() + 1 == it.size } ?: return null
            val top = rows.first() - (44 - rows.size) / 2
            return Rect(handle.right - 32, top, handle.right, top + 44)
        } finally { bitmap.recycle() }
    }
    private fun gesture(x: Float, y: Float, endX: Float = x, endY: Float = y) {
        val down = SystemClock.uptimeMillis()
        for ((action, point) in listOf(MotionEvent.ACTION_DOWN to (x to y), MotionEvent.ACTION_MOVE to (endX to endY), MotionEvent.ACTION_UP to (endX to endY))) {
            if (action != MotionEvent.ACTION_DOWN) SystemClock.sleep(32)
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, point.first, point.second, 0).apply { source = InputDevice.SOURCE_TOUCHSCREEN }
            try { assertTrue(automation.injectInputEvent(event, true)) } finally { event.recycle() }
        }
    }
    private fun await(message: String, condition: () -> Boolean) {
        val end = SystemClock.uptimeMillis() + 5_000
        do { if (condition()) return; SystemClock.sleep(16) } while (SystemClock.uptimeMillis() < end)
        throw AssertionError("$message; nodes=${allNodes().map { it.viewIdResourceName to (it.contentDescription ?: it.text) }}")
    }

    private fun nextFrame() {
        val frame = java.util.concurrent.CountDownLatch(1)
        instrumentation.runOnMainSync { android.view.Choreographer.getInstance().postFrameCallback { frame.countDown() } }
        assertTrue(frame.await(5, java.util.concurrent.TimeUnit.SECONDS))
    }
}
