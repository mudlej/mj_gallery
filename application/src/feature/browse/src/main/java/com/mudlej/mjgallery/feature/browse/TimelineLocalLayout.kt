package com.mudlej.mjgallery.feature.browse

import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.TimelinePageItem
import com.mudlej.mjgallery.media.PREVIEW_VIEWPORT_MAX_CANDIDATES
import com.mudlej.mjgallery.media.PreviewViewportDirection

internal sealed interface TimelineLocalSlot {
    val key: String

    data class LeadingCells(val count: Int) : TimelineLocalSlot {
        override val key = "leading-cells"
    }

    data class Header(
        val epochDay: Long,
        val globalOrdinal: Int,
        val presentationRevision: Long,
    ) : TimelineLocalSlot {
        override val key: String =
            "day:$presentationRevision:$globalOrdinal:$epochDay"
    }

    data class Media(
        val pageIndex: Int,
        val generationIdentity: TimelineGenerationIdentity,
        val item: TimelinePageItem,
    ) : TimelineLocalSlot {
        override val key: String = timelineTileSaveableKey(item.media.key)
    }
}

internal class TimelineLocalLayout private constructor(
    val revisionMatches: Boolean,
    val generationMatches: Boolean,
    val slots: List<TimelineLocalSlot>,
    private val mediaSlotsByKey: Map<MediaKey, Int>,
) {
    constructor(
    values: List<TimelinePagingItem>,
    expectedRevision: Long,
    expectedGenerationIdentity: TimelineGenerationIdentity,
    globalItemCount: Int,
    ) : this(build(values, expectedRevision, expectedGenerationIdentity, globalItemCount))

    private constructor(other: TimelineLocalLayout) : this(other.revisionMatches, other.generationMatches, other.slots, other.mediaSlotsByKey)

    companion object {
    private fun build(values: List<TimelinePagingItem>, expectedRevision: Long, expectedGenerationIdentity: TimelineGenerationIdentity, globalItemCount: Int): TimelineLocalLayout {
        require(expectedRevision >= 0L)
        require(globalItemCount > 0)
        if (values.size > TIMELINE_LOCAL_MEDIA_LIMIT) {
            return TimelineLocalLayout(false, false, emptyList(), emptyMap())
        } else {
            var valid = true
            var windowGenerationIdentity: TimelineGenerationIdentity? = null
            var previousOrdinal: Int? = null
            val localSlots = ArrayList<TimelineLocalSlot>(values.size * 2)
            val localMediaSlots = HashMap<MediaKey, Int>(values.size)
            values.forEachIndexed { pageIndex, value ->
                val item = value.item
                val priorGenerationIdentity = windowGenerationIdentity
                if (priorGenerationIdentity == null) {
                    windowGenerationIdentity = value.generationIdentity
                } else if (priorGenerationIdentity != value.generationIdentity) {
                    valid = false
                }
                if (
                    item.presentationRevision != expectedRevision ||
                    item.globalOrdinal !in 0 until globalItemCount ||
                    previousOrdinal?.let { item.globalOrdinal != it + 1 } == true
                ) {
                    valid = false
                }
                previousOrdinal = item.globalOrdinal
                if (item.startsEpochDay) {
                    localSlots += TimelineLocalSlot.Header(
                        epochDay = item.epochDay,
                        globalOrdinal = item.globalOrdinal,
                        presentationRevision = item.presentationRevision,
                    )
                }
                if (localMediaSlots.put(item.media.key, localSlots.size) != null) valid = false
                localSlots += TimelineLocalSlot.Media(
                    pageIndex = pageIndex,
                    generationIdentity = value.generationIdentity,
                    item = item,
                )
            }
            val generationMatches = valid &&
                values.isNotEmpty() &&
                windowGenerationIdentity == expectedGenerationIdentity
            return if (valid) TimelineLocalLayout(true, generationMatches, localSlots, localMediaSlots)
                else TimelineLocalLayout(false, false, emptyList(), emptyMap())
        }
    }
    }

    fun aligned(navigation: TimelineNavigation?): TimelineLocalLayout {
        val first = (slots.firstOrNull() as? TimelineLocalSlot.Media)?.item ?: return this
        if (navigation == null) return this
        val day = navigation.indexOf(first.epochDay)
        if (day < 0) return this
        val leading = (first.globalOrdinal - navigation.ordinal(day)) % navigation.columns
        if (leading <= 0) return this
        return TimelineLocalLayout(revisionMatches, generationMatches,
            listOf(TimelineLocalSlot.LeadingCells(leading)) + slots,
            mediaSlotsByKey.mapValues { it.value + 1 })
    }

    fun forGeneration(identity: TimelineGenerationIdentity): TimelineLocalLayout {
        val first = slots.firstOrNull { it is TimelineLocalSlot.Media } as? TimelineLocalSlot.Media
        val matches = revisionMatches && first?.generationIdentity == identity
        return if (matches == generationMatches) this else TimelineLocalLayout(revisionMatches, matches, slots, mediaSlotsByKey)
    }

    fun mediaSlot(key: MediaKey): Int? = mediaSlotsByKey[key]

    fun mediaSlot(globalOrdinal: Int): Int? {
        var low = 0
        var high = slots.size
        while (low < high) {
            val mid = (low + high) ushr 1
            val ordinal = when (val slot = slots[mid]) {
                is TimelineLocalSlot.Media -> slot.item.globalOrdinal
                is TimelineLocalSlot.Header -> slot.globalOrdinal
                is TimelineLocalSlot.LeadingCells -> -1
            }
            if (ordinal <= globalOrdinal) low = mid + 1 else high = mid
        }
        return (low - 1).takeIf { mediaAtSlot(it)?.globalOrdinal == globalOrdinal }
    }

    fun mediaAtSlot(slotIndex: Int): TimelinePageItem? =
        (slots.getOrNull(slotIndex) as? TimelineLocalSlot.Media)?.item

    fun prefetchCandidates(
        visibleSlotIndices: Set<Int>,
        direction: PreviewViewportDirection,
        limit: Int,
    ): List<TimelinePageItem> {
        require(limit in 0..PREVIEW_VIEWPORT_MAX_CANDIDATES)
        if (visibleSlotIndices.isEmpty() || limit == 0) return emptyList()
        val indices = when (direction) {
            PreviewViewportDirection.FORWARD ->
                ((visibleSlotIndices.max() + 1) until slots.size).asSequence()
            PreviewViewportDirection.BACKWARD ->
                (visibleSlotIndices.min() - 1 downTo 0).asSequence()
        }
        return indices.mapNotNull(::mediaAtSlot).take(limit).toList()
    }
}

internal const val TIMELINE_LOCAL_MEDIA_LIMIT = 420

internal fun timelineTileSaveableKey(key: MediaKey): String =
    "${key.volumeName.length}:${key.volumeName}:${key.kind.canonicalDiscriminator}:${key.mediaStoreId}"

internal fun resolveTimelineOrdinalProgress(
    globalOrdinal: Int,
    itemCount: Int,
): TimelineFractionMillionths {
    require(itemCount > 0)
    require(globalOrdinal in 0 until itemCount)
    if (itemCount == 1) return TimelineFractionMillionths(0)
    val millionths = (
        globalOrdinal.toLong() * TimelineFractionMillionths.MAX_VALUE /
            (itemCount - 1).toLong()
        ).toInt()
    return TimelineFractionMillionths(millionths)
}
