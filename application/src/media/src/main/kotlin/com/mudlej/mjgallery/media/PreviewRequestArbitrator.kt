package com.mudlej.mjgallery.media

import android.content.Context
import coil3.ImageLoader
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

internal fun interface PreviewWorkHandle {
    fun dispose()
}

internal fun interface PreviewWorkEngine {
    fun enqueue(source: PreviewSource, completed: (PreviewLoadOutcome) -> Unit): PreviewWorkHandle
}

@JvmInline
internal value class PreviewPrefetchReceipt internal constructor(internal val epoch: Long)

@Singleton
internal class CoilPreviewWorkEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val imageLoader: ImageLoader,
) : PreviewWorkEngine {
    override fun enqueue(
        source: PreviewSource,
        completed: (PreviewLoadOutcome) -> Unit,
    ): PreviewWorkHandle {
        val disposable = imageLoader.enqueue(source.imageRequest(context, completed))
        return PreviewWorkHandle(disposable::dispose)
    }
}

@Singleton
internal class PreviewWorkCoordinator @Inject constructor(
    private val engine: PreviewWorkEngine,
    private val counters: PreviewPerformanceCounters,
) {
    private val lock = Any()
    private val active = mutableMapOf<PreviewRequestIdentity, Work>()
    private var nextOwnerId = 0L
    private var prefetchEpoch = 0L

    fun acquireVisible(
        source: PreviewSource,
        completed: (PreviewLoadOutcome) -> Unit,
    ): PreviewWorkHandle {
        counters.renderRequested(source.identity.decodeSizeBucketPx)
        return acquire(source, visible = true, completed = completed)
    }

    fun cancelPrefetch() {
        val cancelledOwners = mutableListOf<Owner>()
        val cancelledHandles = mutableListOf<PreviewWorkHandle>()
        synchronized(lock) {
            check(prefetchEpoch < Long.MAX_VALUE) { "Preview prefetch epoch exhausted" }
            prefetchEpoch += 1L
            val workIterator = active.entries.iterator()
            while (workIterator.hasNext()) {
                val work = workIterator.next().value
                val ownerIterator = work.owners.entries.iterator()
                while (ownerIterator.hasNext()) {
                    val owner = ownerIterator.next().value
                    if (!owner.visible && owner.claim()) {
                        ownerIterator.remove()
                        cancelledOwners += owner
                    }
                }
                if (work.owners.isEmpty()) {
                    workIterator.remove()
                    counters.cancelled()
                    work.engineHandle?.let(cancelledHandles::add)
                }
            }
        }
        cancelledHandles.forEach(PreviewWorkHandle::dispose)
        cancelledOwners.forEach { owner -> owner.completed(PreviewLoadOutcome.Cancelled) }
    }

    fun prefetchReceipt(): PreviewPrefetchReceipt = synchronized(lock) {
        PreviewPrefetchReceipt(prefetchEpoch)
    }

    fun acquirePrefetch(
        source: PreviewSource,
        receipt: PreviewPrefetchReceipt,
        completed: (PreviewLoadOutcome) -> Unit,
    ): PreviewWorkHandle = acquire(
        source,
        visible = false,
        prefetchReceipt = receipt,
        completed = completed,
    )

    fun recordDeduplicated(count: Int) = counters.deduplicated(count)

    private fun acquire(
        source: PreviewSource,
        visible: Boolean,
        prefetchReceipt: PreviewPrefetchReceipt? = null,
        completed: (PreviewLoadOutcome) -> Unit,
    ): PreviewWorkHandle {
        val identity = source.identity
        var acquisition: Acquisition? = null
        synchronized(lock) {
            if (!visible && prefetchReceipt?.epoch != prefetchEpoch) {
                return@synchronized
            }
            check(nextOwnerId < Long.MAX_VALUE) { "Preview owner identity exhausted" }
            val ownerId = ++nextOwnerId
            val existing = active[identity]
            val work = if (existing != null) {
                counters.deduplicated()
                existing
            } else {
                val created = Work(source)
                active[identity] = created
                if (!visible) counters.prefetchRequested(identity.decodeSizeBucketPx)
                created
            }
            val owner = Owner(visible, completed)
            work.owners[ownerId] = owner
            acquisition = Acquisition(work, ownerId, owner, existing == null)
        }
        val acquired = acquisition
        if (acquired == null) {
            completed(PreviewLoadOutcome.Cancelled)
            return PreviewWorkHandle {}
        }
        if (acquired.shouldEnqueue) enqueue(acquired.work)
        return PreviewWorkHandle {
            release(identity, acquired.work, acquired.ownerId, acquired.owner)
        }
    }

    private data class Acquisition(
        val work: Work,
        val ownerId: Long,
        val owner: Owner,
        val shouldEnqueue: Boolean,
    )

    private fun enqueue(work: Work) {
        val handle = try {
            engine.enqueue(work.source) { outcome -> complete(work, outcome) }
        } catch (failure: Throwable) {
            try {
                complete(work, PreviewLoadOutcome.Cancelled)
            } catch (cleanupFailure: Throwable) {
                failure.addSuppressed(cleanupFailure)
            }
            throw failure
        }
        val disposeImmediately = synchronized(lock) {
            if (active[work.source.identity] === work && work.owners.isNotEmpty()) {
                work.engineHandle = handle
                false
            } else {
                true
            }
        }
        if (disposeImmediately) handle.dispose()
    }

    private fun release(
        identity: PreviewRequestIdentity,
        work: Work,
        ownerId: Long,
        owner: Owner,
    ) {
        if (!owner.revoke()) return
        val handle = synchronized(lock) {
            if (work.owners.remove(ownerId) !== owner || active[identity] !== work) return
            if (work.owners.isNotEmpty()) return
            active.remove(identity)
            counters.cancelled()
            work.engineHandle
        }
        handle?.dispose()
    }

    private fun complete(work: Work, outcome: PreviewLoadOutcome) {
        val owners = synchronized(lock) {
            if (active[work.source.identity] !== work) return
            active.remove(work.source.identity)
            work.owners.values.toList().also { work.owners.clear() }
        }
        if (outcome == PreviewLoadOutcome.Cancelled) counters.cancelled()
        var callbackFailure: Throwable? = null
        owners.forEach { owner ->
            if (owner.claim()) {
                try {
                    if (owner.visible) {
                        when (outcome) {
                            is PreviewLoadOutcome.Success -> counters.currentSucceeded()
                            PreviewLoadOutcome.Error, PreviewLoadOutcome.AuthorityLost -> counters.currentFailed()
                            PreviewLoadOutcome.Cancelled -> Unit
                        }
                    }
                    owner.completed(outcome)
                } catch (failure: Throwable) {
                    val first = callbackFailure
                    if (first == null) callbackFailure = failure else first.addSuppressed(failure)
                }
            }
        }
        callbackFailure?.let { throw it }
    }

    private class Work(val source: PreviewSource) {
        val owners = mutableMapOf<Long, Owner>()
        var engineHandle: PreviewWorkHandle? = null
    }

    private class Owner(
        val visible: Boolean,
        val completed: (PreviewLoadOutcome) -> Unit,
    ) {
        private val state = AtomicReference(OwnerState.ACTIVE)

        fun revoke(): Boolean = state.compareAndSet(OwnerState.ACTIVE, OwnerState.REVOKED)

        fun claim(): Boolean = state.compareAndSet(OwnerState.ACTIVE, OwnerState.CLAIMED)
    }

    private enum class OwnerState { ACTIVE, CLAIMED, REVOKED }
}
