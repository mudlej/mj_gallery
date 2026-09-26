package com.mudlej.mjgallery.media

import android.content.Context
import coil3.ImageLoader
import coil3.memory.MemoryCache
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.MediaReadPermit
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

internal fun interface PreviewWorkHandle {
    fun dispose()
}

internal fun interface PreviewWorkEngine {
    fun enqueue(source: PreviewSource, completed: (PreviewLoadOutcome) -> Unit): PreviewWorkHandle
    fun enqueue(source: PreviewSource, durable: Boolean, completed: (PreviewLoadOutcome) -> Unit): PreviewWorkHandle =
        enqueue(source, completed)
    fun volumeVersion(source: PreviewSource): String? = null
    fun cached(source: PreviewSource, permit: MediaReadPermit): PreviewMemoryMatch? = null
}

internal data class PreviewMemoryMatch(val identity: PreviewRequestIdentity, val outcome: PreviewLoadOutcome.Success)

@JvmInline
internal value class PreviewPrefetchReceipt internal constructor(internal val epoch: Long)

@Singleton
internal class CoilPreviewWorkEngine @Inject constructor(
    @ApplicationContext private val context: Context,
    private val imageLoader: ImageLoader,
    private val authority: com.mudlej.mjgallery.domain.media.MediaReadAuthority,
) : PreviewWorkEngine {
    private val knownRenditions = CachedRenditionSizes()

    override fun volumeVersion(source: PreviewSource) = authority.volumeVersion(source.key.volumeName)
    override fun cached(source: PreviewSource, permit: MediaReadPermit): PreviewMemoryMatch? {
        if (authority.currentPermit(source.readIdentity) != permit) return null
        val cache = imageLoader.memoryCache ?: return null
        val suffix = previewVersionSuffix(permit.volumeVersion)
        val prefix = source.identity.canonicalKey.substringBeforeLast('|') + "|"
        val stem = prefix + suffix
        val exact = MemoryCache.Key(source.identity.canonicalKey + suffix)
        cache[exact]?.let {
            knownRenditions.record(stem, source.identity.decodeSizeBucketPx)
            return PreviewMemoryMatch(source.identity, PreviewLoadOutcome.Success(it.image, permit))
        }
        val known = knownRenditions.sizes(stem).mapNotNull { size ->
            cache[MemoryCache.Key(prefix + size + suffix)]?.let { size to it.image }
                ?: run { knownRenditions.forget(stem, size); null }
        }
        val candidates = known.ifEmpty {
            cache.keys.asSequence().filter { it.key.startsWith(prefix) && it.key.endsWith(suffix) }
                .mapNotNull { key ->
                    val size = key.key.removePrefix(prefix).removeSuffix(suffix).toIntOrNull() ?: return@mapNotNull null
                    cache[key]?.let {
                        knownRenditions.record(stem, size)
                        size to it.image
                    }
                }.toList()
        }
        val sufficient = candidates.filter { it.first >= source.identity.decodeSizeBucketPx }.minByOrNull { it.first }
        val candidate = sufficient ?: candidates.maxByOrNull { it.first } ?: return null
        return PreviewMemoryMatch(if (sufficient != null) source.identity else source.identity.copy(decodeSizeBucketPx = candidate.first),
            PreviewLoadOutcome.Success(candidate.second, permit))
    }
    override fun enqueue(
        source: PreviewSource,
        completed: (PreviewLoadOutcome) -> Unit,
    ): PreviewWorkHandle = enqueue(source, false, completed)

    override fun enqueue(
        source: PreviewSource,
        durable: Boolean,
        completed: (PreviewLoadOutcome) -> Unit,
    ): PreviewWorkHandle {
        val disposable = imageLoader.enqueue(source.imageRequest(context, durable) { outcome ->
            if (outcome is PreviewLoadOutcome.Success) {
                knownRenditions.record(source.identity.canonicalKey.substringBeforeLast('|') + "|" +
                    previewVersionSuffix(outcome.permit.volumeVersion), source.identity.decodeSizeBucketPx)
            }
            completed(outcome)
        })
        return PreviewWorkHandle(disposable::dispose)
    }
}

private class CachedRenditionSizes {
    private val entries = object : LinkedHashMap<String, LinkedHashSet<Int>>(128, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LinkedHashSet<Int>>?) = size > 2_048
    }

    @Synchronized fun sizes(stem: String): List<Int> = entries[stem]?.toList().orEmpty()

    @Synchronized fun record(stem: String, size: Int) {
        val sizes = entries.getOrPut(stem) { linkedSetOf() }
        if (size in sizes) return
        if (sizes.size == 8) sizes.remove(sizes.first())
        sizes.add(size)
    }

    @Synchronized fun forget(stem: String, size: Int) {
        entries[stem]?.let { if (it.remove(size) && it.isEmpty()) entries.remove(stem) }
    }
}

@Singleton
internal class PreviewWorkCoordinator @Inject constructor(
    private val engine: PreviewWorkEngine,
    private val counters: PreviewPerformanceCounters,
    private val recovery: PreviewRecovery = PreviewRecovery(),
) {
    private val lock = Any()
    private val active = linkedMapOf<PreviewRequestIdentity, Work>()
    private var draining = false
    private var wakeup: PreviewWorkHandle? = null
    private var nextOwnerId = 0L
    private var prefetchEpoch = 0L

    fun cached(source: PreviewSource, permit: MediaReadPermit): PreviewMemoryMatch? = engine.cached(source, permit)

    fun recordMemoryPresentation(source: PreviewSource, exact: Boolean) {
        counters.memoryHit()
        if (exact) {
            counters.renderRequested(source.identity.decodeSizeBucketPx)
            counters.currentSucceeded()
        } else counters.renditionFallback()
    }

    fun acquireVisible(source: PreviewSource, completed: (PreviewLoadOutcome) -> Unit): PreviewWorkHandle =
        acquireVisible(source, 2, false, completed)

    fun acquireVisible(
        source: PreviewSource,
        retryAllowance: Int,
        followUp: Boolean,
        completed: (PreviewLoadOutcome) -> Unit,
    ): PreviewWorkHandle {
        counters.renderRequested(source.identity.decodeSizeBucketPx)
        return acquire(source, visible = true, completed = completed, retryAllowance = retryAllowance, followUp = followUp)
    }

    fun retry(source: PreviewSource) = recovery.clear(source, engine.volumeVersion(source))
    fun retriesUsed(source: PreviewSource) = recovery.read(source, engine.volumeVersion(source))?.retries ?: 0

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
        drain()
    }

    fun prefetchReceipt(): PreviewPrefetchReceipt = synchronized(lock) {
        PreviewPrefetchReceipt(prefetchEpoch)
    }

    fun acquirePrefetch(
        source: PreviewSource,
        receipt: PreviewPrefetchReceipt,
        essential: Boolean = false,
        completed: (PreviewLoadOutcome) -> Unit,
    ): PreviewWorkHandle = acquire(
        source,
        visible = false,
        prefetchReceipt = receipt,
        completed = completed,
        essential = essential,
    )

    fun recordDeduplicated(count: Int) = counters.deduplicated(count)

    private fun acquire(
        source: PreviewSource,
        visible: Boolean,
        prefetchReceipt: PreviewPrefetchReceipt? = null,
        completed: (PreviewLoadOutcome) -> Unit,
        retryAllowance: Int = 0,
        followUp: Boolean = false,
        essential: Boolean = false,
    ): PreviewWorkHandle {
        val identity = source.identity
        if (!visible && synchronized(lock) { prefetchReceipt?.epoch != prefetchEpoch }) {
            completed(PreviewLoadOutcome.Cancelled)
            return PreviewWorkHandle {}
        }
        val version = engine.volumeVersion(source)
        val remembered = recovery.read(source, version)
        if (synchronized(lock) { identity !in active } && (remembered?.outcome == PreviewLoadOutcome.Unreadable ||
            remembered?.outcome == PreviewLoadOutcome.Transient && remembered.retries >= retryAllowance
        )) {
            completed(remembered.outcome)
            return PreviewWorkHandle {}
        }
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
                if (active.size >= PREVIEW_VIEWPORT_MAX_VISIBLE_SOURCES + PREVIEW_VIEWPORT_MAX_CANDIDATES) return@synchronized
                val created = Work(source, version, remembered?.retries?.takeIf { remembered.outcome == PreviewLoadOutcome.Transient } ?: 0, followUp)
                if (remembered?.outcome == PreviewLoadOutcome.Transient) {
                    created.notBefore = remembered.retryAt
                    created.retryPending = true
                }
                active[identity] = created
                if (!visible) counters.prefetchRequested(identity.decodeSizeBucketPx)
                created
            }
            val owner = Owner(visible, completed, retryAllowance.coerceIn(0, 2), essential && !visible)
            work.owners[ownerId] = owner
            acquisition = Acquisition(work, ownerId, owner)
        }
        val acquired = acquisition
        if (acquired == null) {
            completed(PreviewLoadOutcome.Cancelled)
            return PreviewWorkHandle {}
        }
        drain()
        return PreviewWorkHandle {
            release(identity, acquired.work, acquired.ownerId, acquired.owner)
        }
    }

    private fun drain() {
        var again = false
        synchronized(lock) {
            if (draining) return
            draining = true
            wakeup?.dispose()
            wakeup = null
        }
        try {
            while (true) {
                val next = synchronized(lock) {
                    val running = active.values.filter { it.running }
                    if (running.size >= PREVIEW_FETCH_DECODE_PARALLELISM) null else {
                        val now = recovery.now()
                        active.values.filter { admissible(it, running, now) }
                            .minByOrNull { work -> when {
                                work.visible -> if (work.followUp || work.retries > 0) 1 else 0
                                work.essential -> 2
                                else -> 3
                            } }?.also {
                                it.running = true
                                if (it.retryPending) {
                                    it.retries++
                                    it.retryPending = false
                                    recovery.record(it.source, it.version, PreviewLoadOutcome.Transient, it.retries)
                                }
                            }
                    }
                } ?: break
                enqueue(next)
            }
        } finally {
            synchronized(lock) {
                draining = false
                val now = recovery.now()
                val running = active.values.filter { it.running }
                again = running.size < PREVIEW_FETCH_DECODE_PARALLELISM && active.values.any { admissible(it, running, now) }
                val next = active.values.filter { !it.running && it.notBefore > now }.minOfOrNull { it.notBefore }
                if (!again && next != null) wakeup = recovery.wakeAfter(next - now, ::drain)
            }
        }
        if (again) drain()
    }

    private fun admissible(work: Work, running: List<Work>, now: Long): Boolean {
        if (work.running || work.notBefore > now) return false
        if (work.source.key.kind == MediaKind.VIDEO && running.count { it.source.key.kind == MediaKind.VIDEO } >= PREVIEW_VIDEO_PARALLELISM) return false
        if (work.visible) return true
        val speculative = running.count { !it.visible }
        return if (work.essential) speculative < PREVIEW_ESSENTIAL_PREFETCH_PARALLELISM else speculative == 0
    }

    private data class Acquisition(
        val work: Work,
        val ownerId: Long,
        val owner: Owner,
    )

    private fun enqueue(work: Work) {
        val (attempt, durable) = synchronized(lock) { ++work.attempt to !work.visible }
        val handle = try {
            engine.enqueue(work.source, durable) { outcome -> complete(work, outcome, attempt) }
        } catch (failure: Throwable) {
            try {
                complete(work, PreviewLoadOutcome.Cancelled, attempt)
            } catch (cleanupFailure: Throwable) {
                failure.addSuppressed(cleanupFailure)
            }
            throw failure
        }
        val disposeImmediately = synchronized(lock) {
            if (active[work.source.identity] === work && work.running && work.attempt == attempt && work.owners.isNotEmpty()) {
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
        drain()
    }

    private fun complete(work: Work, outcome: PreviewLoadOutcome, attempt: Long) {
        val owners = synchronized(lock) {
            if (active[work.source.identity] !== work || work.attempt != attempt || !work.running) return
            work.running = false
            work.engineHandle = null
            val retrying = if (outcome == PreviewLoadOutcome.Transient) work.owners.values.filter {
                it.visible && work.retries < it.retryAllowance
            }.toSet() else emptySet()
            val finished = work.owners.values.filter { it !in retrying }
            work.owners.entries.removeAll { it.value in finished }
            if (retrying.isEmpty()) active.remove(work.source.identity) else {
                work.retryPending = true
                work.notBefore = recovery.now() + if (work.retries == 0) 500 else 2_000
            }
            if (outcome == PreviewLoadOutcome.Transient || outcome == PreviewLoadOutcome.Unreadable) {
                recovery.record(work.source, work.version, outcome, work.retries, work.notBefore)
            } else if (outcome is PreviewLoadOutcome.Success) {
                recovery.record(work.source, work.version, outcome = PreviewLoadOutcome.Cancelled, retries = work.retries)
            } else if (outcome != PreviewLoadOutcome.Cancelled) {
                recovery.clear(work.source, work.version)
            }
            finished
        }
        if (outcome == PreviewLoadOutcome.Cancelled) counters.cancelled()
        var callbackFailure: Throwable? = null
        owners.forEach { owner ->
            if (owner.claim()) {
                try {
                    if (owner.visible) {
                        when (outcome) {
                            is PreviewLoadOutcome.Success -> counters.currentSucceeded()
                            PreviewLoadOutcome.Error, PreviewLoadOutcome.AuthorityLost,
                            PreviewLoadOutcome.Unreadable, PreviewLoadOutcome.Transient -> counters.currentFailed()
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
        drain()
        callbackFailure?.let { throw it }
    }

    private class Work(val source: PreviewSource, val version: String?, var retries: Int, val followUp: Boolean) {
        var running = false
        var attempt = 0L
        var retryPending = false
        var notBefore = 0L
        val owners = mutableMapOf<Long, Owner>()
        var engineHandle: PreviewWorkHandle? = null
        val visible get() = owners.values.any { it.visible }
        val essential get() = owners.values.any { it.essential }
    }

    private class Owner(
        val visible: Boolean,
        val completed: (PreviewLoadOutcome) -> Unit,
        val retryAllowance: Int,
        val essential: Boolean = false,
    ) {
        private val state = AtomicReference(OwnerState.ACTIVE)

        fun revoke(): Boolean = state.compareAndSet(OwnerState.ACTIVE, OwnerState.REVOKED)

        fun claim(): Boolean = state.compareAndSet(OwnerState.ACTIVE, OwnerState.CLAIMED)
    }

    private enum class OwnerState { ACTIVE, CLAIMED, REVOKED }
}
