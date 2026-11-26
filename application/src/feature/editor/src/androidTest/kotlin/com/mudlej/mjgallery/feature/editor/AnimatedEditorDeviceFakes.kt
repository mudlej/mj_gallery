package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import arrow.core.Either
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaKey
import com.mudlej.mjgallery.domain.media.MediaKind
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
import java.util.Collections
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow

internal fun deviceGifTile() = MediaTile(MediaKey.create("external_primary", MediaKind.IMAGE, 9).getOrNull()!!,
    "anim.gif", GIF_MIME_TYPE, 160, 120, 0, 10, 10, 3, 4096)

internal fun deviceGifFrames() = checkNotNull(ListedFrames.fromDelays(longArrayOf(100, 50, 0, 200, 100, 100)))

internal class DeviceAnimatedSession(override val frames: ListedFrames) : AnimatedEditSession {
    override val source = AnimatedSource(160, 120, frames.count.toInt(), frames.durationMs, GIF_MIME_TYPE)
    override val playback = MutableStateFlow(PreviewPlayback(ready = true))
    override val frame = MutableStateFlow<AnimatedFrame?>(AnimatedFrame(Bitmap.createBitmap(160, 120, Bitmap.Config.ARGB_8888).apply {
        eraseColor(android.graphics.Color.rgb(200, 60, 60))
    }, 0))
    val seeks: MutableList<Long> = Collections.synchronizedList(mutableListOf())

    override fun setRange(startMs: Long, endMs: Long) = Unit

    override fun seekTo(positionMs: Long) {
        seeks += positionMs
        playback.value = playback.value.copy(positionMs = positionMs)
    }

    override fun play() { playback.value = playback.value.copy(playing = true) }

    override fun pause() { playback.value = playback.value.copy(playing = false) }

    override suspend fun thumbnails(timesUs: List<Long>, heightPx: Int): List<Bitmap> = List(timesUs.size) { index ->
        Bitmap.createBitmap(heightPx * 4 / 3, heightPx, Bitmap.Config.ARGB_8888).apply {
            eraseColor(if (index % 2 == 0) android.graphics.Color.rgb(40, 90, 160) else android.graphics.Color.rgb(160, 90, 40))
        }
    }

    override fun close() = Unit
}

internal class DeviceAnimatedEngine(private val warnings: Set<EditWarning> = emptySet(), private val failure: AnimatedFailure? = null) :
    AnimatedEditEngine {
    lateinit var session: DeviceAnimatedSession

    override fun supports(mimeType: String) = mimeType == GIF_MIME_TYPE

    override suspend fun probe(item: EditSubject): Either<AnimatedFailure, AnimatedSource> =
        failure?.let { Either.Left(it) } ?: DeviceAnimatedSession(deviceGifFrames()).source.right()

    override suspend fun open(item: EditSubject): Either<AnimatedFailure, AnimatedEditSession> =
        failure?.let { Either.Left(it) } ?: DeviceAnimatedSession(deviceGifFrames()).also { session = it }.right()

    override suspend fun warnings(item: EditSubject, kept: IntRange): Either<EditError, Set<EditWarning>> = warnings.right()

    override suspend fun export(item: EditSubject, kept: IntRange, metadata: EditMetadataPolicy): Either<EditError, StagedEdit> =
        awaitCancellation()

    override suspend fun discard(staged: StagedEdit) = Unit
}
