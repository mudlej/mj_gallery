package com.mudlej.mjgallery.library

import com.mudlej.mjgallery.domain.media.EmbeddedCaptureDate
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.TIMELINE_DATE_RULE_VERSION
import com.mudlej.mjgallery.library.db.CaptureDateEntity
import com.mudlej.mjgallery.library.db.DateRuleStateEntity
import com.mudlej.mjgallery.library.db.IndexedDate
import com.mudlej.mjgallery.library.db.PendingDateEntity

internal data class Query(val kind: MediaKind, val generationAfter: Long?)

internal class FakeDateSource : CaptureDateSource {
    val images = HashMap<String, List<DateRow>>()
    val videos = HashMap<String, List<DateRow>>()
    val dates = HashMap<Long, EmbeddedCaptureDate?>()
    val queries = ArrayList<Query>()
    val probed = ArrayList<Long>()
    var onProbe: () -> Unit = {}

    override fun rows(volumeName: String, kind: MediaKind, generationAfter: Long?): List<DateRow>? {
        queries += Query(kind, generationAfter)
        return (if (kind == MediaKind.IMAGE) images else videos)[volumeName].orEmpty().filter {
            generationAfter == null || it.generationModified > generationAfter
        }
    }

    override fun probe(volumeName: String, mediaStoreId: Long): CaptureProbe {
        probed += mediaStoreId
        onProbe()
        return if (mediaStoreId in dates) CaptureProbe.Read(dates[mediaStoreId]) else CaptureProbe.Failed
    }
}

internal class FakeDateStore(volume: String, fileTime: Long) : CaptureDateStore {
    val cache = HashMap<String, MutableMap<Long, CaptureDateEntity>>()
    val pending = HashMap<Long, PendingDateEntity>()
    val index = HashMap<Long, IndexedDate>().apply { (1L..1_000L).forEach { put(it, IndexedDate(it, fileTime, 7)) } }
    val passes = hashMapOf(volume to DateRuleStateEntity(volume, TIMELINE_DATE_RULE_VERSION))
    val savedPendingSizes = ArrayList<Int>()
    var wholeCacheReads = 0
    var applies = 0
    var counts = 0
    var failSave = false
    var epoch = 1L
    var phaseReady = true

    fun ruleCurrent(volume: String) = passes[volume]?.ruleVersion == TIMELINE_DATE_RULE_VERSION

    override suspend fun cached(volumeName: String, mediaStoreIds: List<Long>?): Map<Long, CaptureDateEntity> {
        if (mediaStoreIds == null) wholeCacheReads++
        return cache[volumeName].orEmpty().filterKeys { mediaStoreIds == null || it in mediaStoreIds }
    }

    override suspend fun prune(volumeName: String, mediaStoreIds: List<Long>) {
        cache[volumeName]?.keys?.removeAll(mediaStoreIds.toSet())
    }

    override suspend fun indexed(volumeName: String, kind: MediaKind, epoch: Long, mediaStoreIds: List<Long>) =
        index.filterKeys { it in mediaStoreIds }

    override suspend fun save(cache: List<CaptureDateEntity>, pending: List<PendingDateEntity>) {
        check(!failSave) { "defect" }
        cache.forEach { this.cache.getOrPut(it.volumeName, ::HashMap)[it.mediaStoreId] = it }
        if (pending.isNotEmpty()) savedPendingSizes += pending.size
        pending.forEach { this.pending[it.mediaStoreId] = it }
    }

    override suspend fun passState(volumeName: String) = passes[volumeName]

    override suspend fun savePass(state: DateRuleStateEntity) {
        passes[state.volumeName] = state
    }

    override suspend fun hasPending() = pending.isNotEmpty()

    override suspend fun visiblePendingCount(epoch: Long): Int {
        counts++
        return if (epoch == this.epoch && phaseReady) pending.values.count(::effective) else 0
    }

    override suspend fun applyPending(epoch: Long): Boolean {
        applies++
        if (epoch != this.epoch || !phaseReady) return false
        val moved = pending.values.filter(::effective)
        moved.forEach { index[it.mediaStoreId] = IndexedDate(it.mediaStoreId, it.timelineInstant, it.generationModified) }
        pending.clear()
        return moved.isNotEmpty()
    }

    private fun effective(row: PendingDateEntity) = index[row.mediaStoreId]?.let {
        it.generationModified == row.generationModified && kotlin.math.abs(it.timelineInstant - row.timelineInstant) >= 1_000L
    } == true
}
