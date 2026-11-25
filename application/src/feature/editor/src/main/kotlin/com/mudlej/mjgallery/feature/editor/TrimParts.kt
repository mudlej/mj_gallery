package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.FrameTimeline
import com.mudlej.mjgallery.media.edit.VIDEO_MAX_PARTS

internal object TrimParts {
    fun splitPoint(parts: List<TrimSpan>, positionMs: Long, timeline: FrameTimeline, minimumMs: Long,
        cap: Int = VIDEO_MAX_PARTS): Long? {
        if (parts.size >= cap) return null
        val at = timeline.startOf(timeline.firstAtOrAfter(positionMs))
        val part = parts.firstOrNull { at > it.startMs && at < it.endMs } ?: return null
        if (at - part.startMs < minimumMs || part.endMs - at < minimumMs) return null
        return at
    }

    fun split(parts: List<TrimSpan>, at: Long): Pair<List<TrimSpan>, Int>? {
        val index = parts.indexOfFirst { at > it.startMs && at < it.endMs }.takeIf { it >= 0 } ?: return null
        val part = parts[index]
        return parts.subList(0, index) + TrimSpan(part.startMs, at) + TrimSpan(at, part.endMs) + parts.subList(index + 1, parts.size) to
            index
    }

    fun remove(parts: List<TrimSpan>, index: Int): Pair<List<TrimSpan>, Int>? {
        if (parts.size <= 1 || index !in parts.indices) return null
        return parts.filterIndexed { at, _ -> at != index } to index.coerceAtMost(parts.size - 2)
    }

    fun replace(parts: List<TrimSpan>, index: Int, span: TrimSpan): List<TrimSpan> =
        parts.mapIndexed { at, part -> if (at == index) span else part }

    fun limits(parts: List<TrimSpan>, index: Int, durationMs: Long): TrimSpan =
        TrimSpan(parts.getOrNull(index - 1)?.endMs ?: 0L, parts.getOrNull(index + 1)?.startMs ?: durationMs)

    fun partAt(parts: List<TrimSpan>, ms: Long): Int? =
        parts.indexOfFirst { ms >= it.startMs && ms < it.endMs }.takeIf { it >= 0 }
            ?: parts.indexOfLast { ms == it.endMs }.takeIf { it >= 0 && parts.getOrNull(it + 1)?.startMs != ms }

    fun chosenAfter(before: List<TrimSpan>, after: List<TrimSpan>, chosen: Int): Int {
        if (after.isEmpty()) return 0
        val changed = after.indices.firstOrNull { it >= before.size || after[it] != before[it] }
        return (changed ?: chosen).coerceIn(0, after.lastIndex)
    }

    fun removed(parts: List<TrimSpan>, durationMs: Long): List<TrimSpan> = buildList {
        var at = 0L
        for (part in parts) {
            if (part.startMs > at) add(TrimSpan(at, part.startMs))
            at = maxOf(at, part.endMs)
        }
        if (at < durationMs) add(TrimSpan(at, durationMs))
    }

    fun lengthMs(parts: List<TrimSpan>): Long = parts.sumOf { it.lengthMs }
}
