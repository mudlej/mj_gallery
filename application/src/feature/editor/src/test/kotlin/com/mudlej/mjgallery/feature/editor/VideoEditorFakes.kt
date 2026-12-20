package com.mudlej.mjgallery.feature.editor

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.lifecycle.SavedStateHandle
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import com.mudlej.mjgallery.domain.media.EditMetadataPolicy
import com.mudlej.mjgallery.domain.media.MediaKind
import com.mudlej.mjgallery.domain.media.EditSubject
import com.mudlej.mjgallery.domain.media.MediaTile
import com.mudlej.mjgallery.media.edit.EditError
import com.mudlej.mjgallery.media.edit.EditRecipe
import com.mudlej.mjgallery.media.edit.EditWarning
import com.mudlej.mjgallery.media.edit.FrameDate
import com.mudlej.mjgallery.media.edit.StagedEdit
import com.mudlej.mjgallery.media.edit.StagedFrame
import com.mudlej.mjgallery.media.edit.VideoEditEngine
import com.mudlej.mjgallery.media.edit.VideoEditSession
import com.mudlej.mjgallery.media.edit.PreviewPlayback
import com.mudlej.mjgallery.media.edit.VideoSavePlan
import com.mudlej.mjgallery.media.edit.VideoSource
import com.mudlej.mjgallery.media.edit.ToneColor
import com.mudlej.mjgallery.media.edit.VideoRange
import com.mudlej.mjgallery.media.edit.VideoSpeed
import com.mudlej.mjgallery.media.edit.session.EditSessionStore
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow

internal fun videoTile(id: Long = 8, mime: String = "video/mp4") = tile(id, mime, MediaKind.VIDEO)

internal fun videoSource(
    durationMs: Long = 10_000,
    frameDurationMs: Double = 1000.0 / 30,
    hasAudio: Boolean = true,
    mime: String = "video/mp4",
    warnings: Set<EditWarning> = emptySet(),
    width: Int = 1920,
    height: Int = 1080,
) = VideoSource(width, height, durationMs, frameDurationMs, hasAudio, mime, warnings)

internal fun videoStaged() = StagedEdit(File("staged.mp4"), "video/mp4", "mp4", 1920, 1080, 4096, "def", EditMetadataPolicy.KEEP)

internal class FakeVideoSession(override val source: VideoSource, private val events: MutableList<String>) : VideoEditSession {
    override val playback = MutableStateFlow(PreviewPlayback(ready = true))
    val ranges = mutableListOf<Pair<Long, Long>>()
    val seeks = mutableListOf<Long>()
    val audio = mutableListOf<Pair<Boolean, Int>>()
    val thumbnailRequests = mutableListOf<Pair<Int, Int>>()
    var pauses = 0
    var livePosition: Long? = null
    var closed = false
    var thumbnailsFailure: Throwable? = null
    var shownFrame: Long? = 4_566_667

    val parts = mutableListOf<List<VideoRange>>()

    override fun setParts(parts: List<VideoRange>) {
        this.parts += parts
        ranges += parts.first().startMs to parts.last().endMs
    }

    override fun seekTo(positionMs: Long) {
        seeks += positionMs
        playback.value = playback.value.copy(positionMs = positionMs)
    }

    override fun play() { playback.value = playback.value.copy(playing = true) }

    override fun pause() {
        pauses++
        playback.value = playback.value.copy(playing = false, positionMs = livePosition ?: playback.value.positionMs)
    }

    override fun setAudio(muted: Boolean, volume: Int) { audio += muted to volume }

    val speeds = mutableListOf<VideoSpeed>()

    override fun setSpeed(speed: VideoSpeed) { speeds += speed }

    val tones = mutableListOf<ToneColor>()

    override fun setTone(tone: ToneColor) { tones += tone }

    override suspend fun shownFrameUs(): Long? = shownFrame

    override suspend fun suspendForExport() { events += "suspend" }

    override fun resumeAfterExport() { events += "resume" }

    override suspend fun thumbnails(timesUs: List<Long>, heightPx: Int): List<Bitmap> {
        thumbnailRequests += timesUs.size to heightPx
        thumbnailsFailure?.let { throw it }
        return List(timesUs.size) { placeholder(Bitmap::class.java) }
    }

    @Composable
    override fun Frame(modifier: Modifier) = Unit

    override fun close() { closed = true }
}

internal class FakeVideoEngine : VideoEditEngine {
    var source = videoSource()
    var openFailure: EditError? = null
    val events = mutableListOf<String>()
    val sessions = mutableListOf<FakeVideoSession>()
    var warningsResult: Either<EditError, Set<EditWarning>> = emptySet<EditWarning>().right()
    var outputMimeType = "video/mp4"
    var checkResult: EditError? = null
    var warningsGate: CompletableDeferred<Unit>? = null
    val warningRequests = mutableListOf<EditRecipe>()
    var exportResult: Either<EditError, StagedEdit> = videoStaged().right()
    var exportGate: CompletableDeferred<Unit>? = null
    var exportIgnoresCancel = false
    var exportCancelledOutside = false
    var progressBeforeGate: List<Int?> = emptyList()
    var progressAfterGate: List<Int?> = emptyList()
    val exports = mutableListOf<EditRecipe>()
    val policies = mutableListOf<EditMetadataPolicy>()
    val discarded = mutableListOf<StagedEdit>()

    override fun supports(mimeType: String) = mimeType.lowercase().startsWith("video/")

    override suspend fun check(item: EditSubject): EditError? = checkResult

    val subjects = mutableListOf<EditSubject>()

    override suspend fun open(item: EditSubject): Either<EditError, VideoEditSession> {
        subjects += item
        openFailure?.let { return it.left() }
        return FakeVideoSession(source, events).also { sessions += it }.right()
    }

    override suspend fun planSave(item: EditSubject, recipe: EditRecipe): Either<EditError, VideoSavePlan> {
        events += "warnings"
        warningRequests += recipe
        warningsGate?.await()
        return warningsResult.map { VideoSavePlan(it, outputMimeType, "video/avc", "audio/mp4a-latm") }
    }

    override suspend fun export(item: EditSubject, recipe: EditRecipe, metadata: EditMetadataPolicy,
        onProgress: (Int?) -> Unit): Either<EditError, StagedEdit> {
        subjects += item
        events += "export"
        exports += recipe
        policies += metadata
        progressBeforeGate.forEach(onProgress)
        exportGate?.let { gate ->
            if (exportIgnoresCancel) kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) { gate.await() }
            else gate.await()
        }
        progressAfterGate.forEach(onProgress)
        if (exportCancelledOutside) throw kotlin.coroutines.cancellation.CancellationException("notification Cancel")
        return exportResult.map { it.copy(metadata = metadata) }
    }

    var frameResult: Either<EditError, StagedFrame> = StagedFrame(
        StagedEdit(File("frame.jpg"), "image/jpeg", "jpg", 1920, 1080, 2048, "abc", EditMetadataPolicy.KEEP),
        "VID_8_0m04s566.jpg", FrameDate(1_600_000_004_566L, 1_600_003_604_566L, 3_600_000L), hdr = false, located = true).right()
    var frameGate: CompletableDeferred<Unit>? = null
    val frames = mutableListOf<Pair<EditRecipe, Long>>()

    override suspend fun exportFrame(subject: EditSubject, recipe: EditRecipe, frameUs: Long): Either<EditError, StagedFrame> {
        subjects += subject
        frames += recipe to frameUs
        frameGate?.await()
        return frameResult
    }

    override suspend fun discard(staged: StagedEdit) { discarded += staged }
}

internal fun Models.video(engine: FakeVideoEngine, coordinator: FakeCoordinator, saved: SavedStateHandle = SavedStateHandle(),
    mutations: FakeMutations = FakeMutations(), sessions: EditSessionStore = sessions()) =
    create(VideoEditorViewModel::class.java) { VideoEditorViewModel(saved, engine, coordinator, mutations, sessions) }
