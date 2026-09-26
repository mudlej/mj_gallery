package com.mudlej.mjgallery.media

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import javax.inject.Inject
import javax.inject.Singleton

private data class PrefetchWorkContext(
    val generationId: Long,
    val queryToken: String,
    val sizeBucketPx: Int,
    val direction: PreviewViewportDirection,
    val essential: Boolean,
)

@Singleton
internal class CoilPreviewPrefetchLifecycle @Inject constructor(
    private val requests: PreviewWorkCoordinator,
) : PreviewPrefetchLifecycle {
    @Composable
    override fun invoke(
        demand: PreviewViewportDemand?,
        inputEligible: Boolean,
    ) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val active = LocalPreviewDemandActive.current
        val session = remember(requests, lifecycle) { PreviewPrefetchSessionImpl(requests) }
        DisposableEffect(session, lifecycle) {
            val observer = LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_START -> session.onStart()
                    Lifecycle.Event.ON_STOP -> session.onStop()
                    else -> Unit
                }
            }
            lifecycle.addObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) session.onStart()
            onDispose {
                lifecycle.removeObserver(observer)
                session.close()
            }
        }
        SideEffect {
            session.updateInputs(demand, inputEligible && active)
        }
    }
}

internal class PreviewPrefetchSessionImpl(
    private val requests: PreviewWorkCoordinator,
) : AutoCloseable {
    private class InFlight(val source: PreviewSource) {
        var handle: PreviewWorkHandle? = null
    }

    private var latestDemand: PreviewViewportDemand? = null
    private var activeContext: PrefetchWorkContext? = null
    private var inputEligible = false
    private var lifecycleStarted = false
    private var queued = ArrayDeque<PreviewSource>()
    private val inFlight = LinkedHashMap<PreviewRequestIdentity, InFlight>()
    private var generation = 0L
    private var starting = false
    private var prefetchReceipt = requests.prefetchReceipt()
    private val successfulIdentities = LinkedHashSet<PreviewRequestIdentity>()
    private var closed = false

    @Synchronized
    fun updateInputs(
        demand: PreviewViewportDemand?,
        inputEligible: Boolean,
    ) {
        check(!closed) { "Preview prefetch session is closed" }
        if (latestDemand == demand && this.inputEligible == inputEligible) return
        latestDemand = demand
        this.inputEligible = inputEligible
        reconcile()
    }

    @Synchronized
    fun onStart() {
        if (closed || lifecycleStarted) return
        lifecycleStarted = true
        reconcile()
    }

    @Synchronized
    fun onStop() {
        if (closed || !lifecycleStarted) return
        lifecycleStarted = false
        suspendWork()
    }

    private fun reconcile() {
        val demand = latestDemand?.takeIf { isActive() }
        val sizeBucketPx = demand?.sizeBucketPx
        if (demand == null || sizeBucketPx == null) {
            if (lifecycleStarted && latestDemand != null && !inputEligible) clearWork() else suspendWork()
            return
        }
        val context = PrefetchWorkContext(
            generationId = demand.generationId,
            queryToken = demand.queryToken,
            sizeBucketPx = sizeBucketPx,
            direction = demand.direction,
            essential = demand.essential,
        )
        val visibleIdentities = demand.visible.asSequence().map { it.identity }.toHashSet()
        val unique = LinkedHashMap<PreviewRequestIdentity, PreviewSource>()
        var deduplicated = 0
        demand.candidates.forEach { source ->
            if (source.identity in visibleIdentities || unique.putIfAbsent(source.identity, source) != null) {
                deduplicated += 1
            }
        }

        val currentPrefetchReceipt = requests.prefetchReceipt()
        val priorContext = activeContext
        val contextChanged = priorContext != null && priorContext != context
        val epochChanged = currentPrefetchReceipt != prefetchReceipt
        if (contextChanged || epochChanged) {
            clearWork()
            if (!context.essential) successfulIdentities.clear()
        }
        activeContext = context
        prefetchReceipt = currentPrefetchReceipt

        val desired = unique.values.asSequence()
            .filter { candidate ->
                val alreadySuccessful = candidate.identity in successfulIdentities
                if (alreadySuccessful) deduplicated += 1
                !alreadySuccessful
            }
            .take(PREVIEW_VIEWPORT_MAX_CANDIDATES)
            .toList()
        requests.recordDeduplicated(deduplicated)

        val desiredIdentities = desired.mapTo(HashSet()) { it.identity }
        val stale = inFlight.keys.filterNot { it in desiredIdentities }
        if (inFlight.size > stale.size) requests.recordDeduplicated(inFlight.size - stale.size)
        if (stale.isNotEmpty() && !demand.essential) clearWork()
        else stale.forEach { identity -> inFlight.remove(identity)?.handle?.dispose() }
        queued = ArrayDeque(desired.filterNot { candidate -> candidate.identity in inFlight })
        startNext()
    }

    @Synchronized
    override fun close() {
        if (closed) return
        lifecycleStarted = false
        inputEligible = false
        latestDemand = null
        suspendWork()
        closed = true
    }

    private fun isActive(): Boolean = lifecycleStarted && inputEligible

    private fun suspendWork() {
        activeContext = null
        clearWork()
        if (latestDemand?.essential != true) successfulIdentities.clear()
    }

    private fun parallelism() = if (activeContext?.essential == true) PREVIEW_ESSENTIAL_PREFETCH_PARALLELISM else 1

    private fun startNext() {
        if (starting) return
        starting = true
        try {
            while (inFlight.size < parallelism()) {
                val next = queued.removeFirstOrNull() ?: return
                val work = generation
                val entry = InFlight(next)
                inFlight[next.identity] = entry
                val handle = try {
                    requests.acquirePrefetch(next, prefetchReceipt, activeContext?.essential == true) { outcome ->
                        complete(work, entry, outcome)
                    }
                } catch (failure: Throwable) {
                    if (generation == work) {
                        inFlight.remove(next.identity)
                        queued.clear()
                    }
                    throw failure
                }
                if (generation == work && inFlight[next.identity] === entry) entry.handle = handle else handle.dispose()
            }
        } finally {
            starting = false
        }
    }

    @Synchronized
    private fun complete(
        work: Long,
        entry: InFlight,
        outcome: PreviewLoadOutcome,
    ) {
        val identity = entry.source.identity
        if (work != generation || inFlight[identity] !== entry) return
        inFlight.remove(identity)
        if (outcome is PreviewLoadOutcome.Success) rememberSuccessful(identity)
        val interrupted = outcome == PreviewLoadOutcome.Cancelled ||
            activeContext?.essential != true && (outcome == PreviewLoadOutcome.Transient || outcome == PreviewLoadOutcome.AuthorityLost)
        if (interrupted) {
            queued.clear()
            return
        }
        startNext()
    }

    private fun clearWork() {
        check(generation < Long.MAX_VALUE) { "Preview prefetch work identity exhausted" }
        generation += 1L
        queued.clear()
        val handles = inFlight.values.mapNotNull { it.handle }
        inFlight.clear()
        handles.forEach(PreviewWorkHandle::dispose)
    }

    private fun rememberSuccessful(identity: PreviewRequestIdentity) {
        successfulIdentities += identity
        if (successfulIdentities.size <= PREVIEW_VIEWPORT_MAX_CANDIDATES) return
        val oldest = successfulIdentities.iterator()
        oldest.next()
        oldest.remove()
    }
}
