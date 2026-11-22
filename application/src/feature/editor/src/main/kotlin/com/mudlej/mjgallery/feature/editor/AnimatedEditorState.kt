package com.mudlej.mjgallery.feature.editor

import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.media.edit.AnimatedFailure
import com.mudlej.mjgallery.media.edit.AnimatedSource
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.ListedFrames

internal const val ANIMATED_MINIMUM_STEPS = 2

sealed interface AnimatedLoad {
    data object Loading : AnimatedLoad
    data class Failed(val failure: AnimatedFailure) : AnimatedLoad
    data object Ready : AnimatedLoad
}

data class AnimatedEditorState(
    val item: EditSubject? = null,
    val load: AnimatedLoad = AnimatedLoad.Loading,
    val source: AnimatedSource? = null,
    val frames: ListedFrames? = null,
    val trim: TrimSpan? = null,
    val canUndo: Boolean = false,
    val canRedo: Boolean = false,
    val commit: EditorCommitStage = EditorCommitStage.None,
    val warnings: Set<EditWarning> = emptySet(),
    val preparingSave: Boolean = false,
    val confirmingDiscard: Boolean = false,
    val message: EditorMessage? = null,
    val exit: EditorExit? = null,
    val replaceLocation: ReplaceLocation = ReplaceLocation.NONE,
    val metadata: EditMetadataPolicy = EditMetadataPolicy.KEEP,
    val replace: ReplaceOffer = ReplaceOffer.Checking,
) {
    val kept: IntRange? get() {
        val frames = frames ?: return null
        val trim = trim ?: return null
        val range = frames.keptFrames(trim.startMs, trim.endMs)
        return range.first.toInt()..range.last.toInt()
    }

    val changed: Boolean get() {
        val frames = frames ?: return false
        val kept = kept ?: return false
        return kept.first != 0 || kept.last.toLong() != frames.count - 1
    }

    val busy: Boolean get() = preparingSave || commit.busy

    val canSave: Boolean get() = changed && load == AnimatedLoad.Ready && commit == EditorCommitStage.None && !preparingSave
}

internal fun ListedFrames.wholeSpan() = TrimSpan(0, durationMs)

internal fun ListedFrames.accepts(span: TrimSpan): Boolean =
    span.startMs >= 0 && span.endMs <= durationMs && span.startMs < span.endMs &&
        span.endMs >= stepEnd(span.startMs, ANIMATED_MINIMUM_STEPS)

internal fun List<TrimSpan>.toLongs(): LongArray = flatMap { listOf(it.startMs, it.endMs) }.toLongArray()

internal fun LongArray.toSpans(frames: ListedFrames): List<TrimSpan>? {
    if (size % 2 != 0) return null
    return (0 until size / 2).map { index ->
        TrimSpan(this[2 * index], this[2 * index + 1]).takeIf(frames::accepts) ?: return null
    }
}
