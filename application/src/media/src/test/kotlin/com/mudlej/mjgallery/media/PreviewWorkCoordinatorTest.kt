package com.mudlej.mjgallery.media

import coil3.Canvas
import coil3.Image
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PreviewWorkCoordinatorTest {
    @Test
    fun `visible request joins equal prefetch and only current owners receive completion`() {
        val fixture = fixture()
        val prefetchResults = mutableListOf<PreviewLoadOutcome>()
        val renderResults = mutableListOf<PreviewLoadOutcome>()
        fixture.coordinator.acquirePrefetch(
            source(1),
            fixture.coordinator.prefetchReceipt(),
            completed = prefetchResults::add,
        )
        fixture.coordinator.acquireVisible(source(1), renderResults::add)

        assertEquals(1, fixture.engine.entries.size)
        val success = PreviewLoadOutcome.Success(TEST_IMAGE, com.mudlej.mjgallery.domain.media.MediaReadPermit("v1", 1))
        fixture.engine.complete(0, success)

        assertEquals(listOf(success), prefetchResults)
        assertEquals(listOf(success), renderResults)
        val counters = fixture.counters.snapshot()
        assertEquals(1, counters.renderRequests)
        assertEquals(1, counters.prefetchRequests)
        assertEquals(1, counters.deduplicatedRequests)
        assertEquals(1, counters.successfulCurrentIdentity)
    }

    @Test
    fun `released generation ignores its late callback and cannot fail the replacement`() {
        val fixture = fixture()
        val oldResults = mutableListOf<PreviewLoadOutcome>()
        val newResults = mutableListOf<PreviewLoadOutcome>()
        val old = fixture.coordinator.acquireVisible(source(1, generation = 10), oldResults::add)
        old.dispose()
        fixture.coordinator.acquireVisible(source(1, generation = 11), newResults::add)

        fixture.engine.complete(0, PreviewLoadOutcome.Error)
        assertTrue(oldResults.isEmpty())
        assertTrue(newResults.isEmpty())
        fixture.engine.complete(1, PreviewLoadOutcome.Error)

        assertEquals(listOf(PreviewLoadOutcome.Error), newResults)
        assertEquals(1, fixture.counters.snapshot().cancellations)
        assertEquals(1, fixture.counters.snapshot().failedCurrentIdentity)
    }

    @Test
    fun `prefetch queues up to a thousand candidates with only one active request`() {
        val fixture = fixture()
        val session = fixture.session()
        session.update(
            context = context(),
            visible = emptyList(),
            candidates = (1L..PREVIEW_VIEWPORT_MAX_CANDIDATES).map(::source),
        )

        repeat(PREVIEW_VIEWPORT_MAX_CANDIDATES) { index ->
            assertEquals(index + 1, fixture.engine.entries.size)
            assertEquals(1, fixture.engine.entries.count { !it.completed && !it.disposed })
            fixture.engine.complete(index, PreviewLoadOutcome.Error)
        }
        assertEquals(PREVIEW_VIEWPORT_MAX_CANDIDATES, fixture.engine.entries.size)
        assertEquals(
            PREVIEW_VIEWPORT_MAX_CANDIDATES.toLong(),
            fixture.counters.snapshot().prefetchRequests,
        )
    }

    @Test
    fun `visible and repeated candidates deduplicate before enqueue`() {
        val fixture = fixture()
        val session = fixture.session()
        val visible = source(1)
        val candidate = source(2)

        session.update(
            context = context(),
            visible = listOf(visible),
            candidates = listOf(visible, candidate, candidate),
        )

        assertEquals(listOf(candidate.identity), fixture.engine.entries.map { it.source.identity })
        assertEquals(2, fixture.counters.snapshot().deduplicatedRequests)
    }

    @Test
    fun `equal active prefetch inputs do not duplicate work or counters`() {
        val fixture = fixture()
        val session = fixture.session()
        val candidate = source(2)
        session.update(context(), emptyList(), listOf(candidate))
        session.update(context(), emptyList(), listOf(candidate))

        assertEquals(1, fixture.engine.entries.size)
        assertFalse(fixture.engine.entries.single().disposed)
        assertEquals(0, fixture.counters.snapshot().deduplicatedRequests)
    }

    @Test
    fun `successfully warmed window is not enqueued again when resent`() {
        val fixture = fixture()
        val session = fixture.session()
        val candidates = (1L..3L).map(::source)
        session.update(context(), emptyList(), candidates)
        candidates.indices.forEach { index ->
            fixture.engine.complete(index, PreviewLoadOutcome.Success(TEST_IMAGE, com.mudlej.mjgallery.domain.media.MediaReadPermit("v1", 1)))
        }

        session.update(context(), emptyList(), candidates)

        assertEquals(candidates.size, fixture.engine.entries.size)
    }

    @Test
    fun `failed warm retries only after an input transition once its failure is forgotten`() {
        val fixture = fixture()
        val session = fixture.session()
        val candidate = source(1)
        session.update(context(), emptyList(), listOf(candidate))
        fixture.engine.complete(0, PreviewLoadOutcome.Error)

        session.update(context(), emptyList(), listOf(candidate))

        assertEquals(1, fixture.engine.entries.size)
        val retryDemand = demand(context(), emptyList(), listOf(candidate))
        session.updateInputs(retryDemand, inputEligible = false)
        session.updateInputs(retryDemand, inputEligible = true)
        assertEquals(1, fixture.engine.entries.size)

        fixture.coordinator.retry(candidate)
        session.updateInputs(retryDemand, inputEligible = false)
        session.updateInputs(retryDemand, inputEligible = true)

        assertEquals(2, fixture.engine.entries.size)
    }

    @Test
    fun `context cancel and prefetch epoch changes permit a fresh warm`() {
        val fixture = fixture()
        val session = fixture.session()
        val candidate = source(1)
        session.update(context(), emptyList(), listOf(candidate))
        fixture.engine.complete(0, PreviewLoadOutcome.Success(TEST_IMAGE, com.mudlej.mjgallery.domain.media.MediaReadPermit("v1", 1)))

        session.update(context(generation = 2), emptyList(), listOf(candidate))
        assertEquals(2, fixture.engine.entries.size)
        fixture.engine.complete(1, PreviewLoadOutcome.Success(TEST_IMAGE, com.mudlej.mjgallery.domain.media.MediaReadPermit("v1", 1)))

        val resumedDemand = demand(context(generation = 2), emptyList(), listOf(candidate))
        session.updateInputs(resumedDemand, inputEligible = false)
        session.updateInputs(resumedDemand, inputEligible = true)
        assertEquals(2, fixture.engine.entries.size)

        fixture.coordinator.cancelPrefetch()
        session.update(context(generation = 2), emptyList(), listOf(candidate))
        assertEquals(2, fixture.engine.entries.size)
        session.onStop()
        session.onStart()
        assertEquals(3, fixture.engine.entries.size)
    }

    @Test
    fun `successful identity memory does not exceed candidate cap`() {
        val fixture = fixture()
        val session = fixture.session()
        val firstWindow = (1L..PREVIEW_VIEWPORT_MAX_CANDIDATES).map(::source)
        session.update(context(), emptyList(), firstWindow)
        firstWindow.indices.forEach { index ->
            fixture.engine.complete(index, PreviewLoadOutcome.Success(TEST_IMAGE, com.mudlej.mjgallery.domain.media.MediaReadPermit("v1", 1)))
        }
        session.update(context(), emptyList(), listOf(source(PREVIEW_VIEWPORT_MAX_CANDIDATES.toLong() + 1)))
        fixture.engine.complete(PREVIEW_VIEWPORT_MAX_CANDIDATES, PreviewLoadOutcome.Success(TEST_IMAGE, com.mudlej.mjgallery.domain.media.MediaReadPermit("v1", 1)))

        session.update(context(), emptyList(), listOf(source(1)))

        assertEquals(PREVIEW_VIEWPORT_MAX_CANDIDATES + 2, fixture.engine.entries.size)
    }

    @Test
    fun `prefetch receipt issued before trim cannot admit replacement work`() {
        val fixture = fixture()
        val receipt = fixture.coordinator.prefetchReceipt()
        val results = mutableListOf<PreviewLoadOutcome>()

        CoilPreviewCacheController(fixture.coordinator).onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        fixture.coordinator.acquirePrefetch(source(1), receipt, completed = results::add)

        assertTrue(fixture.engine.entries.isEmpty())
        assertEquals(listOf(PreviewLoadOutcome.Cancelled), results)
    }

    @Test
    fun `low memory cancels prefetch-only work and prevents its queued successors`() {
        val fixture = fixture()
        val session = fixture.session()
        session.update(context(), emptyList(), listOf(source(1), source(2)))

        @Suppress("DEPRECATION")
        CoilPreviewCacheController(fixture.coordinator).onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)

        assertTrue(fixture.engine.entries.single().disposed)
        fixture.engine.complete(0, PreviewLoadOutcome.Cancelled)
        assertEquals(1, fixture.engine.entries.size)
    }

    @Test
    fun `low memory removes prefetch owner without cancelling equal visible work`() {
        val fixture = fixture()
        val visibleResults = mutableListOf<PreviewLoadOutcome>()
        fixture.coordinator.acquireVisible(source(1), visibleResults::add)
        val session = fixture.session()
        session.update(context(), emptyList(), listOf(source(1)))

        @Suppress("DEPRECATION")
        CoilPreviewCacheController(fixture.coordinator).onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

        assertFalse(fixture.engine.entries.single().disposed)
        val success = PreviewLoadOutcome.Success(TEST_IMAGE, com.mudlej.mjgallery.domain.media.MediaReadPermit("v1", 1))
        fixture.engine.complete(0, success)
        assertEquals(listOf(success), visibleResults)
    }

    @Test
    fun `reversal lifecycle stop and source change cancel active work`() {
        val fixture = fixture()
        val session = fixture.session()
        session.update(context(), emptyList(), listOf(source(1)))
        session.update(
            context(direction = PreviewViewportDirection.BACKWARD),
            visible = emptyList(),
            candidates = listOf(source(1)),
        )
        assertTrue(fixture.engine.entries[0].disposed)

        session.update(
            context(direction = PreviewViewportDirection.BACKWARD),
            visible = emptyList(),
            candidates = listOf(source(1, generation = 12)),
        )
        assertTrue(fixture.engine.entries[1].disposed)
        session.onStop()
        assertTrue(fixture.engine.entries[2].disposed)
        assertEquals(3, fixture.counters.snapshot().cancellations)
    }

    @Test
    fun `counters are inert until benchmark enables them`() {
        val counters = PreviewPerformanceCounters()
        val engine = FakeEngine()
        val coordinator = PreviewWorkCoordinator(engine, counters)
        coordinator.acquireVisible(source(1)) {}
        engine.complete(0, PreviewLoadOutcome.Error)
        assertEquals(0, counters.snapshot().renderRequests)

        counters.setEnabled(true)
        coordinator.acquireVisible(source(2)) {}
        engine.complete(1, PreviewLoadOutcome.Error)
        assertEquals(1, counters.snapshot().renderRequests)
        assertEquals(mapOf(112 to 1L), counters.snapshot().requestedSizeBuckets)
    }

    private fun fixture(): Fixture {
        val counters = PreviewPerformanceCounters().apply { setEnabled(true) }
        val engine = FakeEngine()
        return Fixture(engine, counters, PreviewWorkCoordinator(engine, counters))
    }

    private fun context(
        generation: Long = 1,
        direction: PreviewViewportDirection = PreviewViewportDirection.FORWARD,
    ) = TestContext(generation, "NEWEST_FIRST|3:UTC", direction)

    private fun Fixture.session() = PreviewPrefetchSessionImpl(coordinator).apply {
        onStart()
    }

    private fun PreviewPrefetchSessionImpl.update(
        context: TestContext,
        visible: List<PreviewSource>,
        candidates: List<PreviewSource>,
    ) = updateInputs(
        demand(context, visible, candidates),
        inputEligible = true,
    )

    private fun demand(
        context: TestContext,
        visible: List<PreviewSource>,
        candidates: List<PreviewSource>,
    ) = PreviewViewportDemand(
            generationId = context.generationId,
            queryToken = context.queryToken,
            direction = context.direction,
            visible = visible,
            candidates = candidates,
        )

    private data class TestContext(
        val generationId: Long,
        val queryToken: String,
        val direction: PreviewViewportDirection,
    )

    private fun source(
        id: Long,
        generation: Long = 11,
    ) = PreviewSource(key(id), generation, sourceSize = 1_024, actualEdgePx = 112)

    private fun key(id: Long): MediaKey = requireNotNull(
        MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull(),
    )

    private data class Fixture(
        val engine: FakeEngine,
        val counters: PreviewPerformanceCounters,
        val coordinator: PreviewWorkCoordinator,
    )

    private companion object {
        val TEST_IMAGE = object : Image {
            override val size = 4L
            override val width = 1
            override val height = 1
            override val shareable = true
            override fun draw(canvas: Canvas) = Unit
        }
    }

    private class FakeEngine : PreviewWorkEngine {
        val entries = mutableListOf<Entry>()

        override fun enqueue(
            source: PreviewSource,
            completed: (PreviewLoadOutcome) -> Unit,
        ): PreviewWorkHandle {
            val entry = Entry(source, completed)
            entries += entry
            return PreviewWorkHandle { entry.disposed = true }
        }

        fun complete(index: Int, outcome: PreviewLoadOutcome) {
            entries[index].completed = true
            entries[index].callback(outcome)
        }

        data class Entry(
            val source: PreviewSource,
            val callback: (PreviewLoadOutcome) -> Unit,
            var disposed: Boolean = false,
            var completed: Boolean = false,
        )
    }
}
