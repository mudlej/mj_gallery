package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.media.EmbeddedCaptureDate
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDateSources
import com.mudlej.mjgallery.domain.media.timelineInstant
import com.mudlej.mjgallery.domain.media.MediaGrant
import com.mudlej.mjgallery.domain.media.TIMELINE_DATE_RULE_VERSION
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import com.mudlej.mjgallery.library.db.DateRuleStateEntity
import com.mudlej.mjgallery.library.db.SAME_SECOND_MILLIS
import com.mudlej.mjgallery.library.db.IndexedDate
import com.mudlej.mjgallery.library.db.PendingDateEntity
import java.time.ZoneId
import kotlin.math.abs
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class DateRow(
    val kind: MediaKind,
    val mediaStoreId: Long,
    val displayName: String,
    val mimeType: String,
    val size: Long,
    val dateTakenMillis: Long,
    val dateModifiedSeconds: Long,
    val dateAddedSeconds: Long,
    val generationModified: Long,
)

internal sealed interface CaptureProbe {
    data class Read(val date: EmbeddedCaptureDate?) : CaptureProbe
    data object Failed : CaptureProbe
}

internal interface CaptureDateSource {
    fun rows(volumeName: String, kind: MediaKind, generationAfter: Long?): List<DateRow>?
    fun probe(volumeName: String, mediaStoreId: Long): CaptureProbe
}

internal interface CaptureDateStore {
    suspend fun cached(volumeName: String, mediaStoreIds: List<Long>?): Map<Long, CaptureDateEntity>
    suspend fun prune(volumeName: String, mediaStoreIds: List<Long>)
    suspend fun indexed(volumeName: String, kind: MediaKind, epoch: Long, mediaStoreIds: List<Long>): Map<Long, IndexedDate>
    suspend fun save(cache: List<CaptureDateEntity>, pending: List<PendingDateEntity>)
    suspend fun passState(volumeName: String): DateRuleStateEntity?
    suspend fun savePass(state: DateRuleStateEntity)
    suspend fun hasPending(): Boolean
    suspend fun visiblePendingCount(epoch: Long): Int
    suspend fun applyPending(epoch: Long): Boolean
}

interface DateCorrections {
    val pending: StateFlow<Int>

    fun applyNow()
}

@Singleton
class CaptureDateResolver internal constructor(
    private val state: StateFlow<LibraryState>,
    private val republish: suspend () -> Unit,
    private val permissions: MediaPermissionGateway,
    private val mounts: MountedVolumeGateway,
    private val source: CaptureDateSource,
    private val store: CaptureDateStore,
    private val worker: CoroutineDispatcher,
    private val nowMillis: () -> Long,
    private val zone: () -> ZoneId,
    private val settleMillis: Long,
    private val diagnostics: DiagnosticSink = IGNORED_DIAGNOSTICS,
) : DateCorrections {
    @Inject internal constructor(
        coordinator: LibraryCoordinator,
        permissions: MediaPermissionGateway,
        mounts: MountedVolumeGateway,
        source: AndroidCaptureDateSource,
        store: RoomCaptureDateStore,
        @LibraryIo io: CoroutineDispatcher,
        diagnostics: DiagnosticSink,
    ) : this(
        coordinator.state, coordinator::republish, permissions, mounts, source, store, io,
        System::currentTimeMillis, ZoneId::systemDefault, STARTUP_SETTLE_MILLIS, diagnostics,
    )

    private val started = AtomicBoolean(false)
    private val gate = Mutex()
    private val mutablePending = MutableStateFlow(0)
    override val pending: StateFlow<Int> = mutablePending.asStateFlow()
    @Volatile private var scope: CoroutineScope? = null
    private val failedReads = HashSet<Pair<String, Long>>()
    private var opened = false
    private var settled = false

    fun start(scope: CoroutineScope) {
        if (!started.compareAndSet(false, true)) return
        this.scope = scope
        scope.launch(worker) {
            state.collect { current ->
                val ready = current as? LibraryState.Ready ?: return@collect
                contained {
                    if (!opened) {
                        opened = true
                        applyPending()
                    }
                    if (ready.refreshing) return@contained
                    if (!settled) {
                        delay(settleMillis)
                        settled = true
                        if (state.value != current) return@contained
                    }
                    pass(ready)
                }
            }
        }
    }

    override fun applyNow() {
        scope?.launch(worker) { contained { applyPending() } }
    }

    private suspend fun applyPending() = gate.withLock {
        val epoch = (state.value as? LibraryState.Ready)?.visibility?.accessEpoch ?: return@withLock
        if (!store.hasPending()) {
            mutablePending.value = 0
            return@withLock
        }
        val changed = store.applyPending(epoch)
        mutablePending.value = if (store.hasPending()) store.visiblePendingCount(epoch) else 0
        if (changed) republish()
    }

    private suspend fun pass(ready: LibraryState.Ready) {
        val visibility = ready.visibility ?: return
        if (permissions.currentScope() != ready.scope) return
        for (volume in mounts.currentSpecificVolumes().sorted()) {
            if (!resolve(volume, ready.scope, visibility.accessEpoch, visibility.volumeVersions[volume])) return
        }
        gate.withLock { mutablePending.value = if (store.hasPending()) store.visiblePendingCount(visibility.accessEpoch) else 0 }
    }

    private suspend fun resolve(volume: String, scope: MediaAccessScope, epoch: Long, version: String?): Boolean {
        if (scope.imagesDenied) return true
        val stored = store.passState(volume)
        val ruleCurrent = stored?.ruleVersion == TIMELINE_DATE_RULE_VERSION
        val covered = stored?.takeIf {
            ruleCurrent && version != null && it.passVersion == version && it.passEpoch == epoch && it.passImages == scope.images
        }?.passGeneration
        val complete = covered == null
        val rows = source.rows(volume, MediaKind.IMAGE, covered) ?: return true
        if (rows.isEmpty() && !complete) return true
        val images = rows.map(DateRow::mediaStoreId)
        val cached = store.cached(volume, if (complete) null else images)
        if (complete && rows.isEmpty() && cached.isNotEmpty()) return true
        if (complete && scope.images == MediaGrant.FULL) store.prune(volume, (cached.keys - images.toSet()).toList())
        var top = covered ?: -1L
        var retryAfter = Long.MAX_VALUE
        val now = nowMillis()
        val zone = zone()
        for (chunk in rows.chunked(CHUNK)) {
            val cache = ArrayList<CaptureDateEntity>()
            val wanted = ArrayList<PendingDateEntity>()
            for (row in chunk) {
                currentCoroutineContext().ensureActive()
                top = maxOf(top, row.generationModified)
                val embedded = embedded(volume, row, cached, cache) { retryAfter = minOf(retryAfter, row.generationModified - 1) }
                    ?: continue
                val sources = TimelineDateSources(
                    row.dateTakenMillis, row.dateModifiedSeconds, row.dateAddedSeconds, row.displayName, embedded,
                )
                val instant = timelineInstant(sources, now, zone)
                if (instant == embedded.localMillis) {
                    wanted += PendingDateEntity(volume, row.kind, row.mediaStoreId, row.generationModified, instant)
                }
            }
            val indexed = if (wanted.isEmpty()) emptyMap()
            else store.indexed(volume, MediaKind.IMAGE, epoch, wanted.map(PendingDateEntity::mediaStoreId))
            val pending = wanted.filter { it.needed(indexed[it.mediaStoreId]) }
            if (cache.isNotEmpty() || pending.isNotEmpty()) store.save(cache, pending)
            val live = state.value as? LibraryState.Ready
            if (live == null || live.refreshing || live.visibility?.accessEpoch != epoch) return false
        }
        val next = DateRuleStateEntity(volume, TIMELINE_DATE_RULE_VERSION, minOf(top, retryAfter), epoch, version, scope.images)
        if (next != stored) store.savePass(next)
        return true
    }

    private fun embedded(
        volume: String,
        row: DateRow,
        cached: Map<Long, CaptureDateEntity>,
        cache: MutableList<CaptureDateEntity>,
        failed: () -> Unit,
    ): EmbeddedCaptureDate? {
        val known = cached[row.mediaStoreId]?.takeIf { it.matches(row.dateModifiedSeconds, row.size) }
        if (known != null) return known.embeddedFor(row.dateModifiedSeconds, row.size)
        if (row.mimeType.lowercase() in UNPROBED_MIME_TYPES) return null
        val key = volume to row.mediaStoreId
        val probe = (if (key in failedReads) CaptureProbe.Failed else source.probe(volume, row.mediaStoreId)) as? CaptureProbe.Read
        if (probe == null) {
            failedReads += key
            failed()
            return null
        }
        cache += CaptureDateEntity(
            volume, MediaKind.IMAGE, row.mediaStoreId, row.dateModifiedSeconds, row.size,
            probe.date?.localMillis, probe.date?.weak == true, probe.date?.offsetSeconds,
        )
        return probe.date
    }

    private suspend fun contained(block: suspend () -> Unit) {
        try {
            block()
        } catch (_: SQLiteException) {
            diagnostics.recordStorageFailure()
        }
    }

    private companion object {
        const val CHUNK = 400
        const val STARTUP_SETTLE_MILLIS = 3_000L
        val UNPROBED_MIME_TYPES = setOf("image/gif", "image/bmp", "image/x-ms-bmp", "image/svg+xml")
    }
}

private fun PendingDateEntity.needed(indexed: IndexedDate?): Boolean = when {
    indexed == null || indexed.generationModified < generationModified -> true
    else -> indexed.generationModified == generationModified && abs(indexed.timelineInstant - timelineInstant) >= SAME_SECOND_MILLIS
}
