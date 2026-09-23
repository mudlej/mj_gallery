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
    private var latestDemand: PreviewViewportDemand? = null
    private var activeContext: PrefetchWorkContext? = null
    private var inputEligible = false
    private var lifecycleStarted = false
    private var queued = ArrayDeque<PreviewSource>()
    private var activeSource: PreviewSource? = null
    private var activeHandle: PreviewWorkHandle? = null
    private var activeToken = 0L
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
            successfulIdentities.clear()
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

        val current = activeSource
        val desiredIdentities = desired.mapTo(HashSet()) { it.identity }
        if (current != null && current.identity in desiredIdentities) {
            requests.recordDeduplicated(1)
        } else if (current != null) {
            clearWork()
        }
        queued = ArrayDeque(
            desired.filterNot { candidate -> candidate.identity == activeSource?.identity },
        )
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
        successfulIdentities.clear()
    }

    private fun startNext() {
        if (activeSource != null) return
        val next = queued.removeFirstOrNull() ?: return
        check(activeToken < Long.MAX_VALUE) { "Preview prefetch work identity exhausted" }
        val token = ++activeToken
        activeSource = next
        val handle = try {
            requests.acquirePrefetch(next, prefetchReceipt) { outcome ->
                complete(token, next.identity, outcome)
            }
        } catch (failure: Throwable) {
            if (activeToken == token) {
                activeSource = null
                activeHandle = null
                queued.clear()
            }
            throw failure
        }
        if (activeToken == token && activeSource == next) {
            activeHandle = handle
        } else {
            handle.dispose()
        }
    }

    @Synchronized
    private fun complete(
        token: Long,
        identity: PreviewRequestIdentity,
        outcome: PreviewLoadOutcome,
    ) {
        if (token != activeToken) return
        activeSource = null
        activeHandle = null
        if (outcome is PreviewLoadOutcome.Success) rememberSuccessful(identity)
        if (outcome == PreviewLoadOutcome.Cancelled || outcome == PreviewLoadOutcome.Transient || outcome == PreviewLoadOutcome.AuthorityLost) {
            queued.clear()
            return
        }
        startNext()
    }

    private fun clearWork() {
        check(activeToken < Long.MAX_VALUE) { "Preview prefetch work identity exhausted" }
        activeToken += 1L
        queued.clear()
        activeSource = null
        val handle = activeHandle
        activeHandle = null
        handle?.dispose()
    }

    private fun rememberSuccessful(identity: PreviewRequestIdentity) {
        successfulIdentities += identity
        if (successfulIdentities.size <= PREVIEW_VIEWPORT_MAX_CANDIDATES) return
        val oldest = successfulIdentities.iterator()
        oldest.next()
        oldest.remove()
    }
}
