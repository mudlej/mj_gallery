package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.media.edit.FrameTimeline
import com.mudlej.mjgallery.media.edit.TrimPreview

interface PartActions {
    fun split()
    fun removePart()
    fun previousPart()
    fun nextPart()
    fun choosePartAt(ms: Long)
    fun canSplitAt(positionMs: Long): Boolean
}

internal class PartsControl(
    private val preview: () -> TrimPreview?,
    private val frames: () -> FrameTimeline?,
    private val minimumMs: () -> Long,
    private val parts: () -> List<TrimSpan>?,
    private val chosen: () -> Int,
    private val locked: () -> Boolean,
    private val apply: (List<TrimSpan>, Int) -> Unit,
    private val choose: (Int) -> Unit,
    private val commit: () -> Unit,
) : PartActions {
    override fun canSplitAt(positionMs: Long): Boolean {
        val timeline = frames() ?: return false
        val current = parts() ?: return false
        return !locked() && TrimParts.splitPoint(current, positionMs, timeline, minimumMs()) != null
    }

    override fun split() {
        val current = preview() ?: return
        val timeline = frames() ?: return
        val now = parts() ?: return
        if (locked()) return
        current.pause()
        val at = TrimParts.splitPoint(now, current.playback.value.positionMs, timeline, minimumMs()) ?: return
        val (split, index) = TrimParts.split(now, at) ?: return
        apply(split, index)
        commit()
    }

    override fun removePart() {
        val now = parts() ?: return
        if (locked()) return
        val (left, next) = TrimParts.remove(now, chosen()) ?: return
        apply(left, next)
        commit()
    }

    override fun previousPart() = step(-1)

    override fun nextPart() = step(1)

    override fun choosePartAt(ms: Long) {
        val now = parts() ?: return
        if (locked()) return
        TrimParts.partAt(now, ms)?.let(choose)
    }

    private fun step(by: Int) {
        val now = parts() ?: return
        val timeline = frames() ?: return
        if (locked()) return
        val target = (chosen() + by).takeIf { it in now.indices } ?: return
        choose(target)
        preview()?.seekTo(timeline.startPreview(now[target].startMs))
    }
}
