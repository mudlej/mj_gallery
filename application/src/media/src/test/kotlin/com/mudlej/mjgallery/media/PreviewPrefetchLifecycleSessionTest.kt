package com.mudlej.mjgallery.media

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PreviewPrefetchLifecycleSessionTest {
    @Test
    fun `viewport vocabulary rejects unbounded candidates but preserves mixed rendition sizes`() {
        assertThrows(IllegalArgumentException::class.java) {
            demand(visible = (1L..PREVIEW_VIEWPORT_MAX_VISIBLE_SOURCES + 1L).map(::source), candidates = emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) {
            demand(candidates = (1L..PREVIEW_VIEWPORT_MAX_CANDIDATES + 1L).map(::source))
        }
        assertEquals(listOf(112, 120), demand(candidates = listOf(source(1), source(2, edgePx = 120)))
            .candidates.map { it.identity.decodeSizeBucketPx })
    }

    @Test
    fun `unchanged thumb release starts exactly one replacement work item`() {
        val fixture = fixture()
        val session = PreviewPrefetchSessionImpl(fixture.coordinator)
        val demand = demand(candidates = listOf(source(1)))

        session.updateInputs(demand, inputEligible = true)
        session.onStart()
        assertEquals(1, fixture.engine.entries.size)

        session.updateInputs(demand, inputEligible = false)
        session.updateInputs(demand, inputEligible = false)
        session.updateInputs(demand, inputEligible = true)

        assertTrue(fixture.engine.entries[0].disposed)
        assertEquals(2, fixture.engine.entries.size)
        assertEquals(1, fixture.engine.entries.count { !it.disposed })
    }

    @Test
    fun `demand and eligibility change atomically without starting ineligible work`() {
        val fixture = fixture()
        val session = PreviewPrefetchSessionImpl(fixture.coordinator)
        val first = demand(candidates = listOf(source(1)))
        val second = demand(generation = 2, candidates = listOf(source(2)))
        session.onStart()
        session.updateInputs(first, inputEligible = true)

        session.updateInputs(second, inputEligible = false)

        assertTrue(fixture.engine.entries.single().disposed)
        assertEquals(1, fixture.engine.entries.size)

        session.updateInputs(second, inputEligible = true)

        assertEquals(listOf(1L, 2L), fixture.engine.entries.map { it.source.key.mediaStoreId })
        session.updateInputs(second, inputEligible = true)
        assertEquals(2, fixture.engine.entries.size)
        assertEquals(0, fixture.counters.snapshot().deduplicatedRequests)
    }

    @Test
    fun `background resume uses the latest demand stored while stopped`() {
        val fixture = fixture()
        val session = PreviewPrefetchSessionImpl(fixture.coordinator)
        session.updateInputs(demand(candidates = listOf(source(1))), inputEligible = true)
        session.onStart()

        session.onStop()
        session.updateInputs(demand(candidates = listOf(source(2))), inputEligible = true)
        assertEquals(1, fixture.engine.entries.size)

        session.onStart()

        assertTrue(fixture.engine.entries[0].disposed)
        assertEquals(listOf(1L, 2L), fixture.engine.entries.map { it.source.key.mediaStoreId })
    }

    @Test
    fun `generation reversal density and source changes replace owned work`() {
        val fixture = fixture()
        val session = PreviewPrefetchSessionImpl(fixture.coordinator)
        session.updateInputs(null, inputEligible = true)
        session.onStart()
        session.updateInputs(demand(candidates = listOf(source(1))), inputEligible = true)

        session.updateInputs(demand(generation = 2, candidates = listOf(source(1))), inputEligible = true)
        session.updateInputs(
            demand(
                generation = 2,
                direction = PreviewViewportDirection.BACKWARD,
                candidates = listOf(source(1)),
            ),
            inputEligible = true,
        )
        session.updateInputs(
            demand(
                generation = 2,
                direction = PreviewViewportDirection.BACKWARD,
                candidates = listOf(source(1, edgePx = 120)),
            ),
            inputEligible = true,
        )
        session.updateInputs(
            demand(
                generation = 2,
                direction = PreviewViewportDirection.BACKWARD,
                candidates = listOf(source(1, generationModified = 12, edgePx = 120)),
            ),
            inputEligible = true,
        )

        assertEquals(5, fixture.engine.entries.size)
        assertTrue(fixture.engine.entries.dropLast(1).all { it.disposed })
        fixture.engine.complete(3, PreviewLoadOutcome.Error)
        assertEquals(5, fixture.engine.entries.size)
        assertTrue(!fixture.engine.entries.last().disposed)
    }

    @Test
    fun `dispose cancels the queue and rejects stale completion`() {
        val fixture = fixture()
        val session = PreviewPrefetchSessionImpl(fixture.coordinator)
        session.updateInputs(
            demand(candidates = listOf(source(1), source(2))),
            inputEligible = true,
        )
        session.onStart()

        session.close()
        fixture.engine.complete(0, PreviewLoadOutcome.Error)

        assertTrue(fixture.engine.entries.single().disposed)
        assertEquals(1, fixture.engine.entries.size)
    }

    @Test
    fun `engine enqueue failure waits for an input transition before retrying`() {
        val engine = ThrowOnceEngine()
        val counters = PreviewPerformanceCounters().apply { setEnabled(true) }
        val session = PreviewPrefetchSessionImpl(PreviewWorkCoordinator(engine, counters))
        val demand = demand(candidates = listOf(source(1)))
        session.onStart()

        assertThrows(IllegalStateException::class.java) {
            session.updateInputs(demand, inputEligible = true)
        }
        session.updateInputs(demand, inputEligible = true)
        assertEquals(1, engine.attempts)
        session.updateInputs(demand, inputEligible = false)
        session.updateInputs(demand, inputEligible = true)

        assertEquals(2, engine.attempts)
    }

    @Test
    fun `essential demand keeps several requests in flight and skips failed items`() {
        val fixture = fixture()
        val session = PreviewPrefetchSessionImpl(fixture.coordinator)
        session.onStart()
        session.updateInputs(demand(candidates = (1L..6L).map(::source), essential = true), inputEligible = true)
        assertEquals(listOf(1L, 2L, 3L), fixture.engine.entries.map { it.source.key.mediaStoreId })

        fixture.engine.complete(0, PreviewLoadOutcome.Transient)
        fixture.engine.complete(1, PreviewLoadOutcome.AuthorityLost)
        fixture.engine.complete(2, PreviewLoadOutcome.Unreadable)
        assertEquals((1L..6L).toList(), fixture.engine.entries.map { it.source.key.mediaStoreId })
        (3..5).forEach { fixture.engine.complete(it, success()) }
        assertEquals(6, fixture.engine.entries.size)
    }

    @Test
    fun `essential demand resumes unfinished items after a trim, a restart and a new revision`() {
        val fixture = fixture()
        val session = PreviewPrefetchSessionImpl(fixture.coordinator)
        session.onStart()
        session.updateInputs(demand(candidates = (1L..5L).map(::source), essential = true), inputEligible = true)
        fixture.engine.complete(0, success())
        fixture.coordinator.cancelPrefetch()
        assertEquals(4, fixture.engine.entries.size)

        session.onStop()
        session.onStart()
        assertEquals(listOf(2L, 3L, 4L), fixture.engine.entries.drop(4).map { it.source.key.mediaStoreId })
        (4..6).forEach { fixture.engine.complete(it, success()) }
        fixture.engine.complete(7, success())
        session.updateInputs(demand(generation = 2, candidates = (1L..6L).map(::source), essential = true), inputEligible = true)
        assertEquals(listOf(6L), fixture.engine.entries.drop(8).map { it.source.key.mediaStoreId })
    }

    private fun success() = PreviewLoadOutcome.Success(object : coil3.Image {
        override val size = 4L
        override val width = 1
        override val height = 1
        override val shareable = true
        override fun draw(canvas: coil3.Canvas) = Unit
    }, com.mudlej.mjgallery.domain.media.MediaReadPermit("v1", 1))

    private fun fixture(): Fixture {
        val engine = RecordingEngine()
        val counters = PreviewPerformanceCounters().apply { setEnabled(true) }
        return Fixture(engine, counters, PreviewWorkCoordinator(engine, counters))
    }

    private fun demand(
        generation: Long = 1,
        direction: PreviewViewportDirection = PreviewViewportDirection.FORWARD,
        visible: List<PreviewSource> = emptyList(),
        candidates: List<PreviewSource>,
        essential: Boolean = false,
    ) = PreviewViewportDemand(
        generationId = generation,
        queryToken = "NEWEST_FIRST|3:UTC",
        direction = direction,
        visible = visible,
        candidates = candidates,
        essential = essential,
    )

    private fun source(
        id: Long,
        generationModified: Long = 11,
        edgePx: Int = 112,
    ) = PreviewSource(
        key = requireNotNull(
            MediaKey.create("external_primary", MediaKind.IMAGE, id).getOrNull(),
        ),
        generationModified = generationModified,
        sourceSize = 1_024,
        actualEdgePx = edgePx,
    )

    private data class Fixture(
        val engine: RecordingEngine,
        val counters: PreviewPerformanceCounters,
        val coordinator: PreviewWorkCoordinator,
    )

    private class RecordingEngine : PreviewWorkEngine {
        val entries = mutableListOf<Entry>()

        override fun enqueue(
            source: PreviewSource,
            completed: (PreviewLoadOutcome) -> Unit,
        ): PreviewWorkHandle {
            val entry = Entry(source, completed)
            entries += entry
            return PreviewWorkHandle { entry.disposeCount.incrementAndGet() }
        }

        fun complete(index: Int, outcome: PreviewLoadOutcome) = entries[index].completed(outcome)

        data class Entry(
            val source: PreviewSource,
            val completed: (PreviewLoadOutcome) -> Unit,
            val disposeCount: AtomicInteger = AtomicInteger(),
        ) {
            val disposed: Boolean get() = disposeCount.get() > 0
        }
    }

    private class ThrowOnceEngine : PreviewWorkEngine {
        var attempts = 0

        override fun enqueue(
            source: PreviewSource,
            completed: (PreviewLoadOutcome) -> Unit,
        ): PreviewWorkHandle {
            attempts += 1
            if (attempts == 1) error("injected enqueue failure")
            return PreviewWorkHandle {}
        }
    }
}
