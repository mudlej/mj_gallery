package com.mudlej.mjgallery.media

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Round3PreviewPipelineTest {
    @Test
    fun `adversarial canonical terms remain collision free`() {
        val identities = buildList {
            listOf("a", "a|1:b", "1:a|2", "external_primary", "camera\uD83D\uDCF7").forEach { volume ->
                MediaKind.entries.forEach { kind ->
                    listOf(0L, 9L, 90L, Long.MAX_VALUE).forEach { mediaStoreId ->
                        listOf(0L, 7L, Long.MAX_VALUE).forEach { generation ->
                            listOf(0L, 8L, Long.MAX_VALUE).forEach { sourceSize ->
                                listOf("x", "x|1:y", "12:x|34", PREVIEW_TRANSFORM_CENTER_CROP)
                                    .forEach { transform ->
                                        listOf(1, 8, Int.MAX_VALUE).forEach { bucket ->
                                            add(
                                                PreviewRequestIdentity(
                                                    key(volume, kind, mediaStoreId),
                                                    generation,
                                                    sourceSize,
                                                    transform,
                                                    bucket,
                                                ),
                                            )
                                        }
                                    }
                            }
                        }
                    }
                }
            }
        }

        assertEquals(identities.size, identities.toSet().size)
        assertEquals(identities.size, identities.map { it.canonicalKey }.toSet().size)
    }

    @Test
    fun `decode buckets preserve bounds through integer overflow edges`() {
        val samples = buildSet {
            addAll(1..4_096)
            (1..30).forEach { bit ->
                val power = 1 shl bit
                add(power)
                add(power - 1)
                if (power < Int.MAX_VALUE) add(power + 1)
            }
            addAll((Int.MAX_VALUE - 64)..Int.MAX_VALUE)
        }

        samples.forEach { actual ->
            val bucket = previewDecodeSizeBucket(actual)
            assertTrue(bucket >= actual, "bucket=$bucket actual=$actual")
            assertTrue(
                bucket.toLong() * 100L <= actual.toLong() * 115L,
                "bucket=$bucket actual=$actual",
            )
        }
        assertEquals(6, previewDecodeSizeBucket(6))
        assertEquals(8, previewDecodeSizeBucket(7))
        assertEquals(Int.MAX_VALUE, previewDecodeSizeBucket(Int.MAX_VALUE))
    }

    @Test
    fun `completion before engine handle publication reaches all owners and disposes once`() {
        val counters = enabledCounters()
        val engine = DelayedReturnEngine()
        val coordinator = PreviewWorkCoordinator(engine, counters)
        val firstResults = mutableListOf<PreviewLoadOutcome>()
        val secondResults = mutableListOf<PreviewLoadOutcome>()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val firstHandle = executor.submit<PreviewWorkHandle> {
                coordinator.acquireVisible(source(1), firstResults::add)
            }
            assertTrue(engine.entered.await(5, TimeUnit.SECONDS))
            val secondHandle = coordinator.acquireVisible(source(1), secondResults::add)

            engine.complete(PreviewLoadOutcome.Error)
            engine.allowReturn.countDown()
            val returnedFirstHandle = firstHandle.get(5, TimeUnit.SECONDS)

            assertEquals(listOf(PreviewLoadOutcome.Error), firstResults)
            assertEquals(listOf(PreviewLoadOutcome.Error), secondResults)
            assertEquals(1, engine.disposeCount.get())
            returnedFirstHandle.dispose()
            secondHandle.dispose()
            assertEquals(1, engine.disposeCount.get())
            assertEquals(2, counters.snapshot().failedCurrentIdentity)
        } finally {
            engine.allowReturn.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `enqueue failure terminates owners that joined before publication`() {
        val counters = enabledCounters()
        val engine = DelayedThrowOnceEngine()
        val coordinator = PreviewWorkCoordinator(engine, counters)
        val firstResults = mutableListOf<PreviewLoadOutcome>()
        val joinedResults = mutableListOf<PreviewLoadOutcome>()
        val executor = Executors.newSingleThreadExecutor()
        try {
            val first = executor.submit<Throwable?> {
                runCatching { coordinator.acquireVisible(source(1), firstResults::add) }
                    .exceptionOrNull()
            }
            assertTrue(engine.entered.await(5, TimeUnit.SECONDS))
            coordinator.acquireVisible(source(1), joinedResults::add)

            engine.allowThrow.countDown()
            assertTrue(first.get(5, TimeUnit.SECONDS) is IllegalStateException)

            assertEquals(listOf(PreviewLoadOutcome.Cancelled), firstResults)
            assertEquals(listOf(PreviewLoadOutcome.Cancelled), joinedResults)
            assertEquals(0, counters.snapshot().failedCurrentIdentity)
            assertEquals(1, counters.snapshot().cancellations)
            coordinator.acquireVisible(source(1)) {}
            assertEquals(2, engine.attempts.get())
        } finally {
            engine.allowThrow.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `reentrant enqueue failure cannot strand later joined owners`() {
        val counters = enabledCounters()
        val engine = SecondEnqueueThrowsEngine()
        val coordinator = PreviewWorkCoordinator(engine, counters)
        val session = PreviewPrefetchSessionImpl(coordinator).apply { onStart() }
        val demand = demand(context(), emptyList(), listOf(source(1), source(2)))
        session.updateInputs(demand, inputEligible = true)
        val visibleResults = mutableListOf<PreviewLoadOutcome>()
        coordinator.acquireVisible(source(1), visibleResults::add)
        val success = PreviewLoadOutcome.Success(TEST_IMAGE, com.mudlej.mjgallery.domain.media.MediaReadPermit("v1", 1))

        val failure = runCatching { engine.completeFirst(success) }.exceptionOrNull()

        assertTrue(failure is IllegalStateException)
        assertEquals(listOf(success), visibleResults)
        assertEquals(1, counters.snapshot().successfulCurrentIdentity)
    }

    @Test
    fun `only releasing the last visible owner cancels shared work`() {
        val fixture = fixture()
        val firstResults = mutableListOf<PreviewLoadOutcome>()
        val secondResults = mutableListOf<PreviewLoadOutcome>()
        val first = fixture.coordinator.acquireVisible(source(1), firstResults::add)
        val second = fixture.coordinator.acquireVisible(source(1), secondResults::add)

        first.dispose()
        first.dispose()
        assertEquals(0, fixture.engine.entry(0).disposeCount.get())
        second.dispose()
        second.dispose()

        assertEquals(1, fixture.engine.entry(0).disposeCount.get())
        fixture.engine.complete(0, PreviewLoadOutcome.Error)
        assertTrue(firstResults.isEmpty())
        assertTrue(secondResults.isEmpty())
        assertEquals(1, fixture.counters.snapshot().cancellations)
    }

    @Test
    fun `dispose after completion snapshots owners revokes every late outcome`() {
        val executor = Executors.newSingleThreadExecutor()
        try {
            listOf(
                PreviewLoadOutcome.Success(TEST_IMAGE, com.mudlej.mjgallery.domain.media.MediaReadPermit("v1", 1)),
                PreviewLoadOutcome.Error,
                PreviewLoadOutcome.Cancelled,
            ).forEach { outcome ->
                val fixture = fixture()
                val callbackEntered = CountDownLatch(1)
                val allowCallback = CountDownLatch(1)
                val firstResults = mutableListOf<PreviewLoadOutcome>()
                val disposedResults = mutableListOf<PreviewLoadOutcome>()
                fixture.coordinator.acquireVisible(source(1)) { completed ->
                    callbackEntered.countDown()
                    assertTrue(allowCallback.await(5, TimeUnit.SECONDS))
                    firstResults += completed
                }
                val disposed = fixture.coordinator.acquireVisible(source(1), disposedResults::add)

                val completion = executor.submit {
                    fixture.engine.complete(0, outcome)
                }
                assertTrue(callbackEntered.await(5, TimeUnit.SECONDS), outcome.toString())
                disposed.dispose()
                allowCallback.countDown()
                completion.get(5, TimeUnit.SECONDS)

                assertEquals(listOf(outcome), firstResults, outcome.toString())
                assertTrue(disposedResults.isEmpty(), outcome.toString())
                val counters = fixture.counters.snapshot()
                assertEquals(
                    if (outcome is PreviewLoadOutcome.Success) 1 else 0,
                    counters.successfulCurrentIdentity,
                    outcome.toString(),
                )
                assertEquals(
                    if (outcome == PreviewLoadOutcome.Error) 1 else 0,
                    counters.failedCurrentIdentity,
                    outcome.toString(),
                )
                assertEquals(
                    if (outcome == PreviewLoadOutcome.Cancelled) 1 else 0,
                    counters.cancellations,
                    outcome.toString(),
                )
            }
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `lifecycle stop and restart with the same identity rejects the stopped owner`() {
        val fixture = fixture()
        val callbackEntered = CountDownLatch(1)
        val allowCallback = CountDownLatch(1)
        val prefetchResults = mutableListOf<PreviewLoadOutcome>()
        val stoppedResults = mutableListOf<PreviewLoadOutcome>()
        val restartedResults = mutableListOf<PreviewLoadOutcome>()
        val executor = Executors.newSingleThreadExecutor()
        try {
            fixture.coordinator.acquirePrefetch(
                source(1),
                fixture.coordinator.prefetchReceipt(),
            ) { completed ->
                callbackEntered.countDown()
                assertTrue(allowCallback.await(5, TimeUnit.SECONDS))
                prefetchResults += completed
            }
            val stopped = fixture.coordinator.acquireVisible(source(1), stoppedResults::add)
            val oldCompletion = executor.submit {
                fixture.engine.complete(0, PreviewLoadOutcome.AuthorityLost)
            }
            assertTrue(callbackEntered.await(5, TimeUnit.SECONDS))

            stopped.dispose()
            fixture.coordinator.acquireVisible(source(1), restartedResults::add)
            assertEquals(2, fixture.engine.size)
            allowCallback.countDown()
            oldCompletion.get(5, TimeUnit.SECONDS)

            assertEquals(listOf(PreviewLoadOutcome.AuthorityLost), prefetchResults)
            assertTrue(stoppedResults.isEmpty())
            assertTrue(restartedResults.isEmpty())
            fixture.engine.complete(1, PreviewLoadOutcome.Error)
            assertEquals(listOf(PreviewLoadOutcome.Error), restartedResults)
            assertEquals(2, fixture.counters.snapshot().renderRequests)
            assertEquals(1, fixture.counters.snapshot().prefetchRequests)
            assertEquals(1, fixture.counters.snapshot().deduplicatedRequests)
            assertEquals(1, fixture.counters.snapshot().failedCurrentIdentity)
        } finally {
            allowCallback.countDown()
            executor.shutdownNow()
        }
    }

    @Test
    fun `prefetch joins visible work and its close cannot cancel the visible owner`() {
        val fixture = fixture()
        val visibleResults = mutableListOf<PreviewLoadOutcome>()
        val visible = fixture.coordinator.acquireVisible(source(1), visibleResults::add)
        val session = fixture.session()
        session.update(context(), visible = emptyList(), candidates = listOf(source(1)))

        assertEquals(1, fixture.engine.size)
        session.close()
        assertEquals(0, fixture.engine.entry(0).disposeCount.get())

        val success = PreviewLoadOutcome.Success(TEST_IMAGE, com.mudlej.mjgallery.domain.media.MediaReadPermit("v1", 1))
        fixture.engine.complete(0, success)
        assertEquals(listOf(success), visibleResults)
        assertEquals(0, fixture.counters.snapshot().prefetchRequests)
        assertEquals(1, fixture.counters.snapshot().deduplicatedRequests)
        visible.dispose()
    }

    @Test
    fun `duplicates do not consume the twenty unique candidate budget`() {
        val fixture = fixture()
        val session = fixture.session()
        val candidates = List(6) { source(1) } + (2L..15L).map(::source)

        session.update(context(), visible = emptyList(), candidates = candidates)
        repeat(15) { index ->
            assertEquals(index + 1L, fixture.engine.entry(index).source.key.mediaStoreId)
            fixture.engine.complete(index, PreviewLoadOutcome.Error)
        }

        assertEquals(15, fixture.engine.size)
        assertEquals(5, fixture.counters.snapshot().deduplicatedRequests)
    }

    @Test
    fun `cancelling a twenty candidate queue prevents late completion from draining it`() {
        listOf<Pair<String, (PreviewPrefetchSessionImpl, PreviewViewportDemand) -> Unit>>(
            "input ineligible" to { session, demand ->
                session.updateInputs(demand, inputEligible = false)
            },
            "lifecycle stopped" to { session, _ -> session.onStop() },
            "owner disposed" to { session, _ -> session.close() },
        ).forEach { (reason, suspendSession) ->
            val fixture = fixture()
            val session = fixture.session()
            val demand = demand(
                context = context(),
                visible = emptyList(),
                candidates = (1L..PREVIEW_VIEWPORT_MAX_CANDIDATES).map(::source),
            )
            session.updateInputs(demand, inputEligible = true)
            assertEquals(1, fixture.engine.size, reason)

            suspendSession(session, demand)
            assertTrue(fixture.engine.entry(0).disposed, reason)
            fixture.engine.complete(0, PreviewLoadOutcome.Error)

            assertEquals(1, fixture.engine.size, reason)
            assertEquals(1, fixture.counters.snapshot().prefetchRequests, reason)
        }
    }

    @Test
    fun `generation direction size source and lifecycle changes reject late callbacks`() {
        val fixture = fixture()
        val session = fixture.session()
        val original = source(1)
        session.update(context(), emptyList(), listOf(original))

        session.update(context(generation = 2), emptyList(), listOf(original))
        assertEquals(1, fixture.engine.entry(0).disposeCount.get())
        assertEquals(2, fixture.engine.size)
        fixture.engine.complete(0, PreviewLoadOutcome.Error)
        assertFalse(fixture.engine.entry(1).disposed)
        assertEquals(2, fixture.engine.size)

        session.update(
            context(generation = 2, direction = PreviewViewportDirection.BACKWARD),
            emptyList(),
            listOf(original),
        )
        assertTrue(fixture.engine.entry(1).disposed)

        val larger = source(1, edgePx = 120)
        val largerContext = context(
            generation = 2,
            sizeBucketPx = 120,
            direction = PreviewViewportDirection.BACKWARD,
        )
        session.update(largerContext, emptyList(), listOf(larger))
        assertTrue(fixture.engine.entry(2).disposed)

        val changedSource = source(1, generation = 12, edgePx = 120)
        session.update(largerContext, emptyList(), listOf(changedSource))
        assertTrue(fixture.engine.entry(3).disposed)
        fixture.engine.complete(3, PreviewLoadOutcome.Error)
        assertFalse(fixture.engine.entry(4).disposed)

        session.onStop()
        assertTrue(fixture.engine.entry(4).disposed)
        assertEquals(5, fixture.counters.snapshot().cancellations)
    }

    @Test
    fun `close racing update either rejects update or disposes all accepted work`() {
        val executor = Executors.newFixedThreadPool(2)
        try {
            repeat(100) { iteration ->
                val fixture = fixture()
                val session = fixture.session()
                val barrier = CyclicBarrier(3)
                val update = executor.submit<Throwable?> {
                    barrier.await()
                    runCatching {
                        session.update(context(), emptyList(), listOf(source(iteration + 1L)))
                    }.exceptionOrNull()
                }
                val close = executor.submit {
                    barrier.await()
                    session.close()
                }
                barrier.await()

                val updateFailure = update.get(5, TimeUnit.SECONDS)
                close.get(5, TimeUnit.SECONDS)
                assertTrue(updateFailure == null || updateFailure is IllegalStateException)
                session.close()
                fixture.engine.entries().forEach { entry ->
                    assertEquals(1, entry.disposeCount.get())
                }
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun fixture(): Fixture {
        val counters = enabledCounters()
        val engine = RecordingEngine()
        return Fixture(engine, counters, PreviewWorkCoordinator(engine, counters))
    }

    private fun enabledCounters() = PreviewPerformanceCounters().apply { setEnabled(true) }

    private fun context(
        generation: Long = 1,
        sizeBucketPx: Int = 112,
        direction: PreviewViewportDirection = PreviewViewportDirection.FORWARD,
    ) = TestContext(generation, "NEWEST_FIRST|3:UTC", sizeBucketPx, direction)

    private fun Fixture.session() = PreviewPrefetchSessionImpl(coordinator).apply {
        onStart()
    }

    private fun PreviewPrefetchSessionImpl.update(
        context: TestContext,
        visible: List<PreviewSource>,
        candidates: List<PreviewSource>,
    ) {
        updateInputs(
            demand(context, visible, candidates),
            inputEligible = true,
        )
    }

    private fun demand(
        context: TestContext,
        visible: List<PreviewSource>,
        candidates: List<PreviewSource>,
    ): PreviewViewportDemand {
        val demand = PreviewViewportDemand(
            generationId = context.generationId,
            queryToken = context.queryToken,
            direction = context.direction,
            visible = visible,
            candidates = candidates,
        )
        assertEquals(context.sizeBucketPx, demand.sizeBucketPx)
        return demand
    }

    private data class TestContext(
        val generationId: Long,
        val queryToken: String,
        val sizeBucketPx: Int,
        val direction: PreviewViewportDirection,
    )

    private fun source(
        id: Long,
        generation: Long = 11,
        edgePx: Int = 112,
    ) = PreviewSource(key("external_primary", MediaKind.IMAGE, id), generation, 1_024, edgePx)

    private fun key(volume: String, kind: MediaKind, id: Long): MediaKey = requireNotNull(
        MediaKey.create(volume, kind, id).getOrNull(),
    )

    private data class Fixture(
        val engine: RecordingEngine,
        val counters: PreviewPerformanceCounters,
        val coordinator: PreviewWorkCoordinator,
    )

    private class RecordingEngine : PreviewWorkEngine {
        private val lock = Any()
        private val recorded = mutableListOf<Entry>()

        val size: Int get() = synchronized(lock) { recorded.size }

        override fun enqueue(
            source: PreviewSource,
            completed: (PreviewLoadOutcome) -> Unit,
        ): PreviewWorkHandle {
            val entry = Entry(source, completed)
            synchronized(lock) { recorded += entry }
            return PreviewWorkHandle { entry.disposeCount.incrementAndGet() }
        }

        fun entry(index: Int): Entry = synchronized(lock) { recorded[index] }

        fun entries(): List<Entry> = synchronized(lock) { recorded.toList() }

        fun complete(index: Int, outcome: PreviewLoadOutcome) = entry(index).callback(outcome)

        data class Entry(
            val source: PreviewSource,
            val callback: (PreviewLoadOutcome) -> Unit,
            val disposeCount: AtomicInteger = AtomicInteger(),
        ) {
            val disposed: Boolean get() = disposeCount.get() > 0
        }
    }

    private class DelayedReturnEngine : PreviewWorkEngine {
        val entered = CountDownLatch(1)
        val allowReturn = CountDownLatch(1)
        val disposeCount = AtomicInteger()
        @Volatile private var callback: ((PreviewLoadOutcome) -> Unit)? = null

        override fun enqueue(
            source: PreviewSource,
            completed: (PreviewLoadOutcome) -> Unit,
        ): PreviewWorkHandle {
            callback = completed
            entered.countDown()
            assertTrue(allowReturn.await(5, TimeUnit.SECONDS))
            return PreviewWorkHandle { disposeCount.incrementAndGet() }
        }

        fun complete(outcome: PreviewLoadOutcome) = requireNotNull(callback)(outcome)
    }

    private class DelayedThrowOnceEngine : PreviewWorkEngine {
        val entered = CountDownLatch(1)
        val allowThrow = CountDownLatch(1)
        val attempts = AtomicInteger()

        override fun enqueue(
            source: PreviewSource,
            completed: (PreviewLoadOutcome) -> Unit,
        ): PreviewWorkHandle {
            if (attempts.incrementAndGet() == 1) {
                entered.countDown()
                assertTrue(allowThrow.await(5, TimeUnit.SECONDS))
                error("injected enqueue failure")
            }
            return PreviewWorkHandle {}
        }
    }

    private class SecondEnqueueThrowsEngine : PreviewWorkEngine {
        private var attempts = 0
        private var firstCallback: ((PreviewLoadOutcome) -> Unit)? = null

        override fun enqueue(
            source: PreviewSource,
            completed: (PreviewLoadOutcome) -> Unit,
        ): PreviewWorkHandle {
            attempts += 1
            if (attempts == 2) error("injected reentrant enqueue failure")
            firstCallback = completed
            return PreviewWorkHandle {}
        }

        fun completeFirst(outcome: PreviewLoadOutcome) = requireNotNull(firstCallback)(outcome)
    }

    private companion object {
        val TEST_IMAGE = object : coil3.Image {
            override val size = 4L
            override val width = 1
            override val height = 1
            override val shareable = true
            override fun draw(canvas: coil3.Canvas) = Unit
        }
    }
}
