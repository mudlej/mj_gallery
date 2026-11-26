package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.edit.AnimatedEditEngine
import com.mudlej.mjgallery.media.edit.AnimatedEditSession
import com.mudlej.mjgallery.media.edit.AnimatedFailure
import com.mudlej.mjgallery.media.edit.AnimatedFrame
import com.mudlej.mjgallery.media.edit.AnimatedSource
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.GIF_MIME_TYPE
import com.mudlej.mjgallery.media.edit.ListedFrames
import com.mudlej.mjgallery.media.edit.PreviewPlayback
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.edit.session.EditSessionStore
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

internal fun gifTile(id: Long = 9) = tile(id, GIF_MIME_TYPE)

internal val GIF_DELAYS = longArrayOf(100, 50, 0, 200, 100, 100)

internal fun gifFrames(delays: LongArray = GIF_DELAYS) = checkNotNull(ListedFrames.fromDelays(delays))

internal fun gifStaged() = StagedEdit(File("staged.gif"), GIF_MIME_TYPE, "gif", 40, 30, 777, "f00", EditMetadataPolicy.KEEP)

internal class FakeAnimatedSession(override val frames: ListedFrames) : AnimatedEditSession {
    override val source = AnimatedSource(40, 30, frames.count.toInt(), frames.durationMs, GIF_MIME_TYPE)
    override val playback = MutableStateFlow(PreviewPlayback(ready = true))
    override val frame = MutableStateFlow<AnimatedFrame?>(null)
    val ranges = mutableListOf<Pair<Long, Long>>()
    val seeks = mutableListOf<Long>()
    val thumbnailRequests = mutableListOf<List<Long>>()
    var pauses = 0
    var closed = false

    override fun setRange(startMs: Long, endMs: Long) { ranges += startMs to endMs }

    override fun seekTo(positionMs: Long) {
        seeks += positionMs
        playback.value = playback.value.copy(positionMs = positionMs)
    }

    override fun play() { playback.value = playback.value.copy(playing = true) }

    override fun pause() {
        pauses++
        playback.value = playback.value.copy(playing = false)
    }

    override suspend fun thumbnails(timesUs: List<Long>, heightPx: Int): List<Bitmap> {
        thumbnailRequests += timesUs
        return List(timesUs.size) { placeholder(Bitmap::class.java) }
    }

    override fun close() { closed = true }
}

internal class FakeAnimatedEngine : AnimatedEditEngine {
    var frames = gifFrames()
    var openFailure: AnimatedFailure? = null
    val sessions = mutableListOf<FakeAnimatedSession>()
    val events = mutableListOf<String>()
    var warningsResult: Either<EditError, Set<EditWarning>> = emptySet<EditWarning>().right()
    val warningRequests = mutableListOf<IntRange>()
    var exportResult: Either<EditError, StagedEdit> = gifStaged().right()
    var exportGate: CompletableDeferred<Unit>? = null
    val exports = mutableListOf<Pair<IntRange, EditMetadataPolicy>>()
    val discarded = mutableListOf<StagedEdit>()

    override fun supports(mimeType: String) = mimeType.equals(GIF_MIME_TYPE, ignoreCase = true)

    override suspend fun probe(item: EditSubject): Either<AnimatedFailure, AnimatedSource> =
        openFailure?.left() ?: FakeAnimatedSession(frames).source.right()

    val subjects = mutableListOf<EditSubject>()

    override suspend fun open(item: EditSubject): Either<AnimatedFailure, AnimatedEditSession> {
        subjects += item
        events += "open"
        openFailure?.let { return it.left() }
        return FakeAnimatedSession(frames).also { sessions += it }.right()
    }

    override suspend fun warnings(item: EditSubject, kept: IntRange): Either<EditError, Set<EditWarning>> {
        events += "warnings"
        warningRequests += kept
        return warningsResult
    }

    override suspend fun export(item: EditSubject, kept: IntRange, metadata: EditMetadataPolicy): Either<EditError, StagedEdit> {
        subjects += item
        events += "export"
        exports += kept to metadata
        exportGate?.await()
        return exportResult.map { it.copy(metadata = metadata) }
    }

    override suspend fun discard(staged: StagedEdit) { discarded += staged }
}

internal fun Models.animated(engine: FakeAnimatedEngine, coordinator: FakeCoordinator, saved: SavedStateHandle = SavedStateHandle(),
    mutations: FakeMutations = FakeMutations(), sessions: EditSessionStore = sessions()) =
    create(AnimatedEditorViewModel::class.java) { AnimatedEditorViewModel(saved, engine, coordinator, mutations, sessions) }
