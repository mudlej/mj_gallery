package com.mudlej.mjgallery.media

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Singleton
internal open class PreviewRecovery @Inject constructor() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val failures = object : LinkedHashMap<Pair<PreviewRequestIdentity, String?>, Record>(256, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Pair<PreviewRequestIdentity, String?>, Record>?) = size > 256
    }
    internal data class Record(val outcome: PreviewLoadOutcome, val retries: Int, val expires: Long, val retryAt: Long)
    open fun now() = System.nanoTime() / 1_000_000
    open fun wakeAfter(milliseconds: Long, action: () -> Unit): PreviewWorkHandle {
        val job = scope.launch { delay(milliseconds.coerceAtLeast(1)); action() }
        return PreviewWorkHandle { job.cancel() }
    }
    @Synchronized fun read(source: PreviewSource, version: String?): Record? {
        val key = source.identity to version
        return failures[key]?.takeIf { it.expires > now() } ?: run { failures.remove(key); null }
    }
    @Synchronized fun record(source: PreviewSource, version: String?, outcome: PreviewLoadOutcome, retries: Int, retryAt: Long = 0) {
        require(outcome !is PreviewLoadOutcome.Success) { "Recovery history must not retain images" }
        failures[source.identity to version] = Record(outcome, retries, now() + 30_000, retryAt)
    }
    @Synchronized fun clear(source: PreviewSource, version: String?) { failures.remove(source.identity to version) }
}
