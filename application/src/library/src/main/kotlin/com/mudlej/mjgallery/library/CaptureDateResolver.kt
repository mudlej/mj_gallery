package com.mudlej.mjgallery.library

import android.database.sqlite.SQLiteException
import com.mudlej.mjgallery.diagnostics.DiagnosticSink
import com.mudlej.mjgallery.domain.media.EmbeddedCaptureDate
import com.mudlej.mjgallery.domain.media.MediaAccessScope
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TimelineDateSources
import com.mudlej.mjgallery.domain.media.timelineInstant
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import com.mudlej.mjgallery.library.db.IndexedDate
import com.mudlej.mjgallery.library.db.PendingDateEntity
import java.time.ZoneId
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
    fun rows(volumeName: String, kind: MediaKind, undatedOnly: Boolean, generationAfter: Long?): List<DateRow>?
    fun probe(volumeName: String, mediaStoreId: Long, nowMillis: Long, zone: ZoneId): CaptureProbe
}

internal interface CaptureDateStore {
    suspend fun cached(volumeName: String, mediaStoreIds: List<Long>?): Map<Long, CaptureDateEntity>
    suspend fun prune(volumeName: String, mediaStoreIds: List<Long>)
    suspend fun indexed(volumeName: String, kind: MediaKind, epoch: Long, mediaStoreIds: List<Long>): Map<Long, IndexedDate>
    suspend fun save(cache: List<CaptureDateEntity>, pending: List<PendingDateEntity>)
    suspend fun ruleCurrent(volumeName: String): Boolean
    suspend fun markRuleCurrent(volumeName: String)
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
    @Volatile private var rederive = false
    private val completed = HashSet<String>()
    private val highestGeneration = HashMap<String, Long>()
    private var identity: Pair<MediaAccessScope, LibraryVisibility?>? = null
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
        if (changed) {
            rederive = true
            republish()
        }
    }

    private suspend fun pass(ready: LibraryState.Ready) {
        val epoch = ready.visibility?.accessEpoch ?: return
        if (permissions.currentScope() != ready.scope) return
        val current = ready.scope to ready.visibility
        if (current != identity || rederive) {
            identity = current
            rederive = false
            completed.clear()
            highestGeneration.clear()
        }
        for (volume in mounts.currentSpecificVolumes().sorted()) {
            if (!resolve(volume, ready.scope, epoch)) return
        }
        gate.withLock { mutablePending.value = if (store.hasPending()) store.visiblePendingCount(epoch) else 0 }
    }

    private suspend fun resolve(volume: String, scope: MediaAccessScope, epoch: Long): Boolean {
        val full = !store.ruleCurrent(volume)
        val complete = full || volume !in completed
        val after = if (complete) null else highestGeneration[volume]
        val rows = ArrayList<DateRow>()
        if (!scope.imagesDenied) rows += source.rows(volume, MediaKind.IMAGE, !full, after) ?: return true
        if (full && !scope.videosDenied) rows += source.rows(volume, MediaKind.VIDEO, false, null) ?: return true
        if (rows.isEmpty() && !complete) return true
        val undated = rows.filter(DateRow::undatedImage).map(DateRow::mediaStoreId)
        val cached = store.cached(volume, if (complete) null else undated)
        if (complete && !scope.imagesDenied) store.prune(volume, (cached.keys - undated.toSet()).toList())
        var top = if (complete) -1L else highestGeneration[volume] ?: -1L
        val now = nowMillis()
        val zone = zone()
        for (chunk in rows.chunked(CHUNK)) {
            val cache = ArrayList<CaptureDateEntity>()
            val wanted = ArrayList<PendingDateEntity>()
            val embeddedIds = HashSet<Long>()
            for (row in chunk) {
                currentCoroutineContext().ensureActive()
                top = maxOf(top, row.generationModified)
                val embedded = if (row.undatedImage) embedded(volume, row, cached, cache, now, zone) else null
                val sources = TimelineDateSources(
                    row.dateTakenMillis, row.dateModifiedSeconds, row.dateAddedSeconds, row.displayName,
                )
                val instant = timelineInstant(sources.copy(embedded = embedded), now, zone)
                val decides = embedded != null && instant != timelineInstant(sources, now, zone)
                if (!decides && !full) continue
                if (decides) embeddedIds += row.mediaStoreId
                wanted += PendingDateEntity(volume, row.kind, row.mediaStoreId, row.generationModified, instant)
            }
            val pending = ArrayList<PendingDateEntity>(wanted.size)
            for ((kind, group) in wanted.groupBy(PendingDateEntity::kind)) {
                val indexed = store.indexed(volume, kind, epoch, group.map(PendingDateEntity::mediaStoreId))
                group.filterTo(pending) { it.needed(indexed[it.mediaStoreId], it.mediaStoreId in embeddedIds) }
            }
            if (cache.isNotEmpty() || pending.isNotEmpty()) store.save(cache, pending)
            val live = state.value as? LibraryState.Ready
            if (live == null || live.refreshing || live.visibility?.accessEpoch != epoch) return false
        }
        completed += volume
        highestGeneration[volume] = top
        if (full) store.markRuleCurrent(volume)
        return true
    }

    private fun embedded(
        volume: String,
        row: DateRow,
        cached: Map<Long, CaptureDateEntity>,
        cache: MutableList<CaptureDateEntity>,
        now: Long,
        zone: ZoneId,
    ): EmbeddedCaptureDate? {
        val known = cached[row.mediaStoreId]?.takeIf { it.matches(row.dateModifiedSeconds, row.size) }
        if (known != null) return known.embeddedFor(row.dateModifiedSeconds, row.size)
        if (row.mimeType.lowercase() in UNPROBED_MIME_TYPES) return null
        val probe = source.probe(volume, row.mediaStoreId, now, zone) as? CaptureProbe.Read ?: return null
        cache += CaptureDateEntity(
            volume, MediaKind.IMAGE, row.mediaStoreId, row.dateModifiedSeconds, row.size,
            probe.date?.instantMillis, probe.date?.weak == true,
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

private val DateRow.undatedImage get() = kind == MediaKind.IMAGE && dateTakenMillis <= 0L

private fun PendingDateEntity.needed(indexed: IndexedDate?, fromFile: Boolean): Boolean = when {
    indexed == null || indexed.generationModified < generationModified -> fromFile
    else -> indexed.generationModified == generationModified && indexed.timelineInstant != timelineInstant
}
